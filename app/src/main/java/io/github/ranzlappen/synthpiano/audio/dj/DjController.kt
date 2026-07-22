package io.github.ranzlappen.synthpiano.audio.dj

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.PI

/** Which of the two decks. Index into the native engine is [ordinal]. */
enum class DeckId { A, B }

/** Selectable vinyl pitch-fader ranges (percent). */
enum class PitchRange(val percent: Float) { EIGHT(8f), SIXTEEN(16f), FIFTY(50f) }

/**
 * Observable per-deck state. Plain Compose snapshot-state holder (the app
 * uses no ViewModels). Playback itself runs in the native Oboe DJ engine;
 * this mirrors just enough for the UI at display rate.
 */
class DjDeckUiState {
    var title: String? by mutableStateOf(null)
    var durationMs: Int by mutableIntStateOf(0)
    var positionMs: Int by mutableIntStateOf(0)
    var isPlaying: Boolean by mutableStateOf(false)
    var isPrepared: Boolean by mutableStateOf(false)
    var cueMs: Int by mutableIntStateOf(0)

    /** Pitch deviation in percent within ±[pitchRange]. */
    var pitchPercent: Float by mutableFloatStateOf(0f)
    var pitchRange: PitchRange by mutableStateOf(PitchRange.SIXTEEN)

    /** Per-deck fader, 0..1 (before crossfader + master scaling). */
    var volume: Float by mutableFloatStateOf(1f)

    /** 0..1 while a track is decoding; null when idle. */
    var loadProgress: Float? by mutableStateOf(null)

    /** Last load error, cleared on the next successful load. */
    var error: String? by mutableStateOf(null)

    /** Min/max overview pairs from [TrackDecoder]; null until loaded. */
    var waveform: FloatArray? by mutableStateOf(null)
    var framesPerBucket: Long by mutableStateOf(0L)

    /** Buckets of [waveform] actually covered by the decoded track. */
    var waveformBuckets: Int by mutableIntStateOf(0)

    /** Deck output level 0..1 with display decay; fed by [DjController.refreshPositions]. */
    var peakLevel: Float by mutableFloatStateOf(0f)

    /** True when the track hit the 12-minute cap and was cut short. */
    var truncated: Boolean by mutableStateOf(false)

    var eqLowDb: Float by mutableFloatStateOf(0f)
    var eqMidDb: Float by mutableFloatStateOf(0f)
    var eqHighDb: Float by mutableFloatStateOf(0f)

    /** One-knob DJ filter: -1 = full low-pass, 0 = off, +1 = full high-pass. */
    var filter: Float by mutableFloatStateOf(0f)

    /** Hot-cue points in track ms; null = slot unset. */
    var hotCues: List<Int?> by mutableStateOf(List(DjController.HOT_CUE_SLOTS) { null })

    /** Detected track tempo in BPM at 0% pitch; null when unknown. */
    var bpm: Float? by mutableStateOf(null)

    var loopStartMs: Int by mutableIntStateOf(0)
    var loopEndMs: Int by mutableIntStateOf(0)
    var loopOn: Boolean by mutableStateOf(false)

    internal var sampleRate: Int = 0
    internal var totalFrames: Long = 0
}

/**
 * App-scoped two-deck DJ controller over the native Oboe [DjEngine]
 * (`dj_engine.cpp`). Owned by [io.github.ranzlappen.synthpiano.SynthApp] —
 * NOT by the DJ tab's composition — so switching tabs or rotating never
 * stops playback. Tracks decode via [TrackDecoder] on Dispatchers.IO into
 * native 16-bit PCM; transport/mixing runs on the engine's own audio
 * thread, fully separate from the synth engine.
 *
 * The old jog wheel maps to two behaviors here: while playing, platter
 * drags become momentary rate nudges (decaying in the engine); while
 * paused they scratch — the playhead chases the platter angle audibly.
 */
class DjController(
    /** Application context; null only in JVM tests, which never call [load]. */
    private val appContext: Context?,
    private val native: DjNative = NativeDj(),
) {
    val deckA = DjDeckUiState()
    val deckB = DjDeckUiState()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val loadJobs = arrayOfNulls<Job?>(2)
    private var engineStarted = false
    // Scratch bookkeeping (UI thread only).
    private val scratchTargetFrames = DoubleArray(2)

    var crossfader: Float
        get() = _crossfader
        set(value) {
            _crossfader = value.coerceIn(0f, 1f)
            native.setCrossfader(_crossfader)
        }
    private var _crossfader: Float by mutableFloatStateOf(0.5f)

    var master: Float
        get() = _master
        set(value) {
            _master = value.coerceIn(0f, 1f)
            native.setMaster(_master)
        }
    private var _master: Float by mutableFloatStateOf(1f)

    fun state(id: DeckId): DjDeckUiState = if (id == DeckId.A) deckA else deckB

    /** Decode [uri] into [id]'s native buffer, replacing whatever was there. */
    fun load(id: DeckId, uri: Uri, displayName: String? = null) {
        val ctx = appContext ?: return
        ensureStarted()
        val state = state(id)
        loadJobs[id.ordinal]?.cancel()
        state.isPrepared = false
        state.isPlaying = false
        state.positionMs = 0
        state.durationMs = 0
        state.cueMs = 0
        state.loopOn = false
        state.waveform = null
        state.hotCues = List(HOT_CUE_SLOTS) { null }
        state.bpm = null
        state.loadProgress = 0f
        state.title = displayName ?: queryDisplayName(uri) ?: uri.lastPathSegment

        loadJobs[id.ordinal] = scope.launch {
            when (val result = TrackDecoder.decode(ctx, uri, id.ordinal, native) { p ->
                state.loadProgress = p
            }) {
                is DecodeResult.Success -> {
                    state.sampleRate = result.sampleRate
                    state.totalFrames = result.frames
                    state.durationMs = result.durationMs.toInt()
                    state.waveform = result.waveform
                    state.framesPerBucket = result.framesPerBucket
                    state.waveformBuckets =
                        ((result.frames + result.framesPerBucket - 1) / result.framesPerBucket)
                            .toInt()
                            .coerceIn(1, TrackDecoder.OVERVIEW_BUCKETS)
                    state.truncated = result.truncated
                    state.bpm = result.bpm
                    state.error = null
                    state.isPrepared = true
                    state.loadProgress = null
                }
                is DecodeResult.Failure -> {
                    state.error = result.message
                    state.title = null
                    state.loadProgress = null
                }
            }
        }
    }

    fun playPause(id: DeckId) {
        val state = state(id)
        if (!state.isPrepared) return
        val play = !state.isPlaying
        state.isPlaying = play
        native.setPlaying(id.ordinal, play)
    }

    /**
     * Standard CDJ-style cue, single button:
     *  - while paused: set the cue point at the current position;
     *  - while playing: jump back to the cue point and pause there.
     */
    fun cue(id: DeckId) {
        val state = state(id)
        if (!state.isPrepared) return
        if (state.isPlaying) {
            state.isPlaying = false
            native.setPlaying(id.ordinal, false)
            seekMs(id, state.cueMs)
        } else {
            state.cueMs = state.positionMs
        }
    }

    fun seekMs(id: DeckId, ms: Int) {
        val state = state(id)
        if (!state.isPrepared) return
        val clamped = ms.coerceIn(0, state.durationMs)
        native.seekFrames(id.ordinal, msToFrames(state, clamped))
        state.positionMs = clamped
    }

    fun setPitchPercent(id: DeckId, percent: Float) {
        val state = state(id)
        val r = state.pitchRange.percent
        state.pitchPercent = percent.coerceIn(-r, r)
        native.setPitchPercent(id.ordinal, state.pitchPercent)
    }

    fun setPitchRange(id: DeckId, range: PitchRange) {
        val state = state(id)
        state.pitchRange = range
        setPitchPercent(id, state.pitchPercent)  // re-clamp into the new range
    }

    /** Cycle ±8 → ±16 → ±50 (the range chip on each deck). */
    fun cyclePitchRange(id: DeckId) {
        val next = when (state(id).pitchRange) {
            PitchRange.EIGHT -> PitchRange.SIXTEEN
            PitchRange.SIXTEEN -> PitchRange.FIFTY
            PitchRange.FIFTY -> PitchRange.EIGHT
        }
        setPitchRange(id, next)
    }

    fun setVolume(id: DeckId, v: Float) {
        state(id).volume = v.coerceIn(0f, 1f)
        native.setVolume(id.ordinal, state(id).volume)
    }

    fun setEq(id: DeckId, lowDb: Float, midDb: Float, highDb: Float) {
        val state = state(id)
        state.eqLowDb = lowDb
        state.eqMidDb = midDb
        state.eqHighDb = highDb
        native.setEq(id.ordinal, lowDb, midDb, highDb)
    }

    /** One-knob DJ filter: -1 = full low-pass, 0 = off, +1 = full high-pass. */
    fun setFilter(id: DeckId, v: Float) {
        val state = state(id)
        state.filter = v.coerceIn(-1f, 1f)
        native.setFilter(id.ordinal, state.filter)
    }

    /**
     * Hot cue, CDJ semantics: tapping an empty slot stores the current
     * position; tapping a set slot jumps there (keeping play/pause state).
     */
    fun hotCue(id: DeckId, slot: Int) {
        val state = state(id)
        if (!state.isPrepared || slot !in 0 until HOT_CUE_SLOTS) return
        val existing = state.hotCues[slot]
        if (existing == null) {
            state.hotCues = state.hotCues.toMutableList().also { it[slot] = state.positionMs }
        } else {
            seekMs(id, existing)
        }
    }

    /** Long-press: clear a stored hot cue. */
    fun clearHotCue(id: DeckId, slot: Int) {
        val state = state(id)
        if (slot !in 0 until HOT_CUE_SLOTS) return
        state.hotCues = state.hotCues.toMutableList().also { it[slot] = null }
    }

    /** Set the loop-in point at the playhead; the loop arms on [loopOut]. */
    fun loopIn(id: DeckId) {
        val state = state(id)
        if (!state.isPrepared) return
        setLoop(id, state.positionMs, state.loopEndMs, on = false)
    }

    /** Close and arm the loop at the playhead (needs a valid in point before it). */
    fun loopOut(id: DeckId) {
        val state = state(id)
        if (!state.isPrepared || state.positionMs <= state.loopStartMs) return
        setLoop(id, state.loopStartMs, state.positionMs, on = true)
    }

    fun loopExit(id: DeckId) {
        val state = state(id)
        setLoop(id, state.loopStartMs, state.loopEndMs, on = false)
    }

    fun setLoop(id: DeckId, startMs: Int, endMs: Int, on: Boolean) {
        val state = state(id)
        state.loopStartMs = startMs
        state.loopEndMs = endMs
        state.loopOn = on
        native.setLoop(
            id.ordinal,
            msToFrames(state, startMs).toLong(),
            msToFrames(state, endMs).toLong(),
            on,
        )
    }

    // --- Jog wheel ---------------------------------------------------------

    /** Finger down on the platter. Paused decks enter scratch mode. */
    fun jogStart(id: DeckId) {
        val state = state(id)
        if (!state.isPrepared) return
        if (!state.isPlaying) {
            scratchTargetFrames[id.ordinal] = native.positionFrames(id.ordinal)
            native.setScratchTarget(id.ordinal, scratchTargetFrames[id.ordinal])
            native.setScratching(id.ordinal, true)
        }
    }

    /**
     * Platter drag: [deltaRadians] since the last event, [dtSeconds] between
     * the events. Playing → momentary rate nudge scaled by how fast the
     * finger spins relative to 33⅓ rpm; paused → scratch target advances one
     * revolution per 1.8 s of track time.
     */
    fun jog(id: DeckId, deltaRadians: Float, dtSeconds: Float) {
        val state = state(id)
        if (!state.isPrepared) return
        val twoPi = (2 * PI).toFloat()
        if (state.isPlaying) {
            if (dtSeconds <= 0f) return
            val omega = deltaRadians / dtSeconds            // finger rad/s
            val nominal = twoPi / (MS_PER_REVOLUTION / 1000f) // 33⅓ rpm rad/s
            val offset = (omega / nominal * 0.25f).coerceIn(-0.15f, 0.15f)
            native.setNudge(id.ordinal, 1f + offset)
        } else {
            val deltaMs = deltaRadians / twoPi * MS_PER_REVOLUTION
            val deltaFrames = deltaMs / 1000.0 * state.sampleRate
            val max = (state.totalFrames - 1).coerceAtLeast(0).toDouble()
            scratchTargetFrames[id.ordinal] =
                (scratchTargetFrames[id.ordinal] + deltaFrames).coerceIn(0.0, max)
            native.setScratchTarget(id.ordinal, scratchTargetFrames[id.ordinal])
        }
    }

    /** Finger lifted off the platter. */
    fun jogEnd(id: DeckId) {
        native.setScratching(id.ordinal, false)
    }

    // --- Housekeeping -------------------------------------------------------

    /**
     * Pull playhead state out of the engine. Driven from the DJ tab at
     * display rate while visible; two atomic reads per deck, so it's cheap.
     */
    fun refreshPositions() {
        for (id in DeckId.entries) {
            val state = state(id)
            if (!state.isPrepared) continue
            state.positionMs = framesToMs(state, native.positionFrames(id.ordinal))
            // The engine stops itself at end-of-track; mirror that here.
            if (state.isPlaying && !native.isPlaying(id.ordinal)) state.isPlaying = false
            // Meter ballistics: hold new peaks, decay ~8%/frame otherwise.
            state.peakLevel =
                maxOf(native.deckPeak(id.ordinal), state.peakLevel * 0.92f).coerceIn(0f, 1f)
        }
        masterPeakLevel =
            maxOf(native.masterPeak(), masterPeakLevel * 0.92f).coerceIn(0f, 1f)
    }

    /** Master output level 0..1 with display decay; fed by [refreshPositions]. */
    var masterPeakLevel: Float by mutableFloatStateOf(0f)
        private set

    fun deckPeak(id: DeckId): Float = native.deckPeak(id.ordinal)
    fun masterPeak(): Float = native.masterPeak()

    /** Pause both decks (app went to background). */
    fun pauseAll() {
        for (id in DeckId.entries) {
            val state = state(id)
            if (state.isPlaying) {
                state.isPlaying = false
                native.setPlaying(id.ordinal, false)
            }
            native.setScratching(id.ordinal, false)
        }
    }

    /** Full teardown; only on app-finishing destruction. */
    fun shutdown() {
        pauseAll()
        scope.cancel()
        native.destroy()
        engineStarted = false
    }

    private fun ensureStarted() {
        if (!engineStarted) engineStarted = native.start()
    }

    private fun msToFrames(state: DjDeckUiState, ms: Int): Double =
        ms / 1000.0 * state.sampleRate

    private fun framesToMs(state: DjDeckUiState, frames: Double): Int {
        if (state.sampleRate <= 0) return 0
        return (frames * 1000.0 / state.sampleRate).toInt().coerceIn(0, state.durationMs)
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext?.contentResolver?.query(
            uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    companion object {
        /** Track-ms per platter revolution: 33⅓ rpm vinyl (1.8 s/rev). */
        const val MS_PER_REVOLUTION: Float = 1800f

        /** Hot-cue slots per deck. */
        const val HOT_CUE_SLOTS: Int = 3
    }
}
