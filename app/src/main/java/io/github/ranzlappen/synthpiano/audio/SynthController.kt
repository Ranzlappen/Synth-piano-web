package io.github.ranzlappen.synthpiano.audio

import io.github.ranzlappen.synthpiano.data.midi.ControlKind
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Origin of a note event. Used by the piano view to color each pressed key
 * with a hue matching its source (touch=primary, MIDI=secondary,
 * score=tertiary, HW keyboard=accent).
 */
enum class NoteSource { TOUCH, MIDI, SCORE, HW_KEYBOARD }

/**
 * Single note-on / note-off event tagged with a monotonic timestamp. Emitted
 * from [SynthController.noteEvents] for non-audio-thread observers
 * (recorder, MIDI thru, etc.).
 */
data class NoteCaptureEvent(
    val midi: Int,
    val velocity: Float,
    val source: NoteSource,
    val on: Boolean,
    val tNanos: Long,
)

/**
 * Continuous-controller event emitted alongside note events. The engine
 * interprets sustain pedal as a latch and expression / aftertouch as
 * gain modulators; the SMF recorder persists each one in the score.
 */
data class ControlCaptureEvent(
    val kind: ControlKind,
    val value: Float,                 // 0..1
    val source: NoteSource,
    val tNanos: Long,
)

/**
 * Application-scoped façade over [NativeSynth]. UI code interacts with
 * StateFlows; the native engine receives plain calls.
 *
 * Held notes are tracked here so we can issue "all notes off" cleanly,
 * coalesce multiple touches on the same key, and surface a held-keys list
 * to the keyboard view for highlighting. A second flow ([heldBySource])
 * carries which input device triggered each currently-held note.
 */
class SynthController(private val engine: NativeSynth) {

    private val _waveform = MutableStateFlow(Waveform.SINE)
    val waveform: StateFlow<Waveform> = _waveform.asStateFlow()

    private val _adsr = MutableStateFlow(Adsr())
    val adsr: StateFlow<Adsr> = _adsr.asStateFlow()

    private val _envelopeShape = MutableStateFlow(EnvelopeShape.fromAdsr(_adsr.value))
    val envelopeShape: StateFlow<EnvelopeShape> = _envelopeShape.asStateFlow()

    private val _masterAmp = MutableStateFlow(0.7f)
    val masterAmp: StateFlow<Float> = _masterAmp.asStateFlow()

    private val _filter = MutableStateFlow(FilterSettings())
    val filter: StateFlow<FilterSettings> = _filter.asStateFlow()

    private val _voiceShaping = MutableStateFlow(VoiceShaping())
    val voiceShaping: StateFlow<VoiceShaping> = _voiceShaping.asStateFlow()

    private val _drive = MutableStateFlow(0f)
    val drive: StateFlow<Float> = _drive.asStateFlow()

    private val _lfo = MutableStateFlow(LfoSettings())
    val lfo: StateFlow<LfoSettings> = _lfo.asStateFlow()

    private val _pitchBendRange = MutableStateFlow(2f)
    val pitchBendRange: StateFlow<Float> = _pitchBendRange.asStateFlow()

    private val _fx = MutableStateFlow(FxSettings())
    val fx: StateFlow<FxSettings> = _fx.asStateFlow()

    private val _polyComp = MutableStateFlow(1f)
    val polyComp: StateFlow<Float> = _polyComp.asStateFlow()

    private val _headroom = MutableStateFlow(1f)
    val headroom: StateFlow<Float> = _headroom.asStateFlow()

    private val _maxPolyphony = MutableStateFlow(NativeSynth.MAX_VOICES)
    val maxPolyphony: StateFlow<Int> = _maxPolyphony.asStateFlow()

    private val _heldNotes = MutableStateFlow<Set<Int>>(emptySet())
    val heldNotes: StateFlow<Set<Int>> = _heldNotes.asStateFlow()

    private val _heldBySource = MutableStateFlow<Map<Int, NoteSource>>(emptyMap())
    val heldBySource: StateFlow<Map<Int, NoteSource>> = _heldBySource.asStateFlow()

    private val _started = MutableStateFlow(false)
    val started: StateFlow<Boolean> = _started.asStateFlow()

    private val _noteEvents = MutableSharedFlow<NoteCaptureEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val noteEvents: SharedFlow<NoteCaptureEvent> = _noteEvents.asSharedFlow()

    private val _controlEvents = MutableSharedFlow<ControlCaptureEvent>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val controlEvents: SharedFlow<ControlCaptureEvent> = _controlEvents.asSharedFlow()

    fun start() {
        if (_started.value) return
        if (engine.start()) {
            _started.value = true
            engine.setWaveform(_waveform.value)
            // Push the full envelope shape (covers both canonical ADSR
            // and any non-canonical shape captured from the editor) so a
            // stop/start cycle never silently resets to canonical.
            pushEnvelopeShapeToEngine(_envelopeShape.value)
            engine.setMasterAmp(_masterAmp.value)
            with(_filter.value) { engine.setFilter(cutoffHz, resonance) }
            with(_voiceShaping.value) {
                engine.setVelocitySensitivity(velocitySensitivity)
                engine.setGlideSec(glideSec)
            }
            engine.setPolyCompensation(_polyComp.value)
            engine.setHeadroom(_headroom.value)
            engine.setMaxPolyphony(_maxPolyphony.value)
            engine.setDrive(_drive.value)
            pushLfoToEngine(_lfo.value)
            engine.setPitchBendRange(_pitchBendRange.value)
            pushFxToEngine(_fx.value)
        }
    }

    private fun pushLfoToEngine(lfo: LfoSettings) {
        engine.setLfo(lfo.rateHz, lfo.vibratoSemis, lfo.filterDepth, lfo.tremoloDepth)
    }

    private fun pushFxToEngine(fx: FxSettings) {
        engine.setStereoSpread(fx.stereoSpread)
        with(fx.chorus) { engine.setChorus(rateHz, depth, wet) }
        with(fx.delay) { engine.setDelay(timeSec, feedback, wet, pingPong) }
        with(fx.reverb) { engine.setReverb(size, damp, wet) }
    }

    private fun pushEnvelopeShapeToEngine(shape: EnvelopeShape) {
        if (shape.vertices.isEmpty()) return
        val flat = FloatArray(shape.vertices.size * 3)
        shape.vertices.forEachIndexed { i, v ->
            flat[i * 3 + 0] = v.timeSec
            flat[i * 3 + 1] = v.level
            flat[i * 3 + 2] = v.curve
        }
        engine.setEnvelopeShape(flat, shape.sustainIndex)
    }

    fun stop() {
        if (!_started.value) return
        engine.allNotesOff()
        // Sustain pedal latch is cleared by engine.allNotesOff(); also
        // reset the expression / aftertouch modulators so a restart starts
        // from neutral instead of inheriting the last session's state.
        engine.postSustain(false)
        engine.setExpression(1f)
        engine.setChannelPressure(0f)
        engine.postPitchBend(0f)
        engine.postModWheel(0f)
        engine.stop()
        _heldNotes.value = emptySet()
        _heldBySource.value = emptyMap()
        _started.value = false
    }

    fun destroy() {
        engine.destroy()
        _started.value = false
    }

    fun noteOn(
        midiNote: Int,
        velocity: Float = 0.85f,
        source: NoteSource = NoteSource.TOUCH,
    ) {
        if (midiNote !in 0..127) return
        engine.noteOn(midiNote, velocity)
        _heldNotes.update { it + midiNote }
        _heldBySource.update { it + (midiNote to source) }
        _noteEvents.tryEmit(
            NoteCaptureEvent(midiNote, velocity, source, on = true, tNanos = System.nanoTime()),
        )
    }

    fun noteOff(midiNote: Int) {
        if (midiNote !in 0..127) return
        engine.noteOff(midiNote)
        _heldNotes.update { it - midiNote }
        _heldBySource.update { it - midiNote }
        _noteEvents.tryEmit(
            NoteCaptureEvent(midiNote, 0f, NoteSource.TOUCH, on = false, tNanos = System.nanoTime()),
        )
    }

    fun allNotesOff() {
        engine.allNotesOff()
        // Engine's AllNotesOff handler clears its own sustain latch; mirror
        // that here so the next noteOff isn't unexpectedly deferred.
        engine.postSustain(false)
        engine.setExpression(1f)
        engine.setChannelPressure(0f)
        engine.postPitchBend(0f)
        engine.postModWheel(0f)
        _heldNotes.value = emptySet()
        _heldBySource.value = emptyMap()
    }

    /**
     * Sustain pedal latch. Forwarded to the engine and emitted on
     * [controlEvents] so the SMF recorder can persist it. While the pedal
     * is held, the engine defers releases for any voice whose noteOff
     * arrives.
     */
    fun setSustainPedal(down: Boolean, source: NoteSource = NoteSource.TOUCH) {
        engine.postSustain(down)
        _controlEvents.tryEmit(
            ControlCaptureEvent(
                kind = ControlKind.SUSTAIN,
                value = if (down) 1f else 0f,
                source = source,
                tNanos = System.nanoTime(),
            ),
        )
    }

    /** Expression (CC#11) gain modulator in [0, 1]. */
    fun setExpression(value: Float, source: NoteSource = NoteSource.TOUCH) {
        val safe = value.coerceIn(0f, 1f)
        engine.setExpression(safe)
        _controlEvents.tryEmit(
            ControlCaptureEvent(ControlKind.EXPRESSION, safe, source, System.nanoTime()),
        )
    }

    /**
     * Pitch-bend wheel in [-1, 1] (14-bit MIDI value re-centered on 0).
     * Routed through the engine's event ring; full deflection spans
     * [pitchBendRange] semitones. Captured on [controlEvents] with the
     * value re-mapped to [0, 1] (0.5 = center) so the SMF recorder can
     * persist bends into the score.
     */
    fun setPitchBend(value: Float, source: NoteSource = NoteSource.TOUCH) {
        val safe = value.coerceIn(-1f, 1f)
        engine.postPitchBend(safe)
        _controlEvents.tryEmit(
            ControlCaptureEvent(ControlKind.PITCH_BEND, (safe + 1f) * 0.5f, source, System.nanoTime()),
        )
    }

    /**
     * Mod wheel (CC#1) in [0, 1]. Adds LFO vibrato on top of the
     * slider-configured depth; captured for the SMF recorder.
     */
    fun setModWheel(value: Float, source: NoteSource = NoteSource.TOUCH) {
        val safe = value.coerceIn(0f, 1f)
        engine.postModWheel(safe)
        _controlEvents.tryEmit(
            ControlCaptureEvent(ControlKind.MOD_WHEEL, safe, source, System.nanoTime()),
        )
    }

    /** Channel aftertouch (status 0xD0) in [0, 1]. */
    fun setChannelPressure(value: Float, source: NoteSource = NoteSource.TOUCH) {
        val safe = value.coerceIn(0f, 1f)
        engine.setChannelPressure(safe)
        _controlEvents.tryEmit(
            ControlCaptureEvent(ControlKind.CHANNEL_PRESSURE, safe, source, System.nanoTime()),
        )
    }

    fun setWaveform(w: Waveform) {
        _waveform.value = w
        engine.setWaveform(w)
    }

    fun setAdsr(
        attackSec: Float,
        decaySec: Float,
        sustain: Float,
        releaseSec: Float,
        curve: Float = _adsr.value.curve,
    ) {
        val safe = Adsr(
            attackSec = attackSec.coerceIn(0.001f, 5.0f),
            decaySec = decaySec.coerceIn(0.001f, 5.0f),
            sustain = sustain.coerceIn(0f, 1f),
            releaseSec = releaseSec.coerceIn(0.001f, 5.0f),
            curve = curve.coerceIn(-1f, 1f),
        )
        _adsr.value = safe
        _envelopeShape.value = EnvelopeShape.fromAdsr(safe)
        engine.setAdsr(safe.attackSec, safe.decaySec, safe.sustain, safe.releaseSec)
        engine.setEnvelopeCurve(safe.curve)
    }

    /**
     * Set a multi-segment envelope shape. The full shape is pushed to
     * the C++ engine (which interpolates between vertices and holds
     * the sustain pin) and the closest-fit Adsr projection is stored
     * back into [_adsr] so legacy preset / slider code paths see a
     * coherent ADSR view of the same envelope.
     */
    fun setEnvelopeShape(shape: EnvelopeShape) {
        if (shape.vertices.isEmpty()) return
        val safeVertices = shape.vertices
            .take(EnvelopeShape.MAX_VERTICES)
            .map { v ->
                EnvelopeVertex(
                    timeSec = v.timeSec.coerceIn(0f, 5f),
                    level = v.level.coerceIn(0f, 1f),
                    curve = v.curve.coerceIn(-1f, 1f),
                )
            }
        val safeSustain = shape.sustainIndex.coerceIn(0, safeVertices.lastIndex)
        val safe = EnvelopeShape(safeVertices, safeSustain)
        _envelopeShape.value = safe
        _adsr.value = safe.toAdsr()
        pushEnvelopeShapeToEngine(safe)
    }

    fun setMasterAmp(a: Float) {
        val safe = a.coerceIn(0f, 1f)
        _masterAmp.value = safe
        engine.setMasterAmp(safe)
    }

    fun setFilter(cutoffHz: Float, resonance: Float) {
        val safe = FilterSettings(
            cutoffHz = cutoffHz.coerceIn(20f, 20000f),
            resonance = resonance.coerceIn(0f, 1f),
        )
        _filter.value = safe
        engine.setFilter(safe.cutoffHz, safe.resonance)
    }

    fun setVelocitySensitivity(v: Float) {
        val safe = v.coerceIn(0f, 1f)
        _voiceShaping.value = _voiceShaping.value.copy(velocitySensitivity = safe)
        engine.setVelocitySensitivity(safe)
    }

    fun setGlideSec(s: Float) {
        val safe = s.coerceIn(0f, 0.5f)
        _voiceShaping.value = _voiceShaping.value.copy(glideSec = safe)
        engine.setGlideSec(safe)
    }

    fun setPolyCompensation(v: Float) {
        val safe = v.coerceIn(0f, 1f)
        _polyComp.value = safe
        engine.setPolyCompensation(safe)
    }

    fun setHeadroom(v: Float) {
        val safe = v.coerceIn(0.5f, 1.5f)
        _headroom.value = safe
        engine.setHeadroom(safe)
    }

    fun setMaxPolyphony(n: Int) {
        val safe = n.coerceIn(1, NativeSynth.MAX_VOICES)
        _maxPolyphony.value = safe
        engine.setMaxPolyphony(safe)
    }

    fun setDrive(d: Float) {
        val safe = d.coerceIn(0f, 1f)
        _drive.value = safe
        engine.setDrive(safe)
    }

    /** Replace the engine-wide LFO settings (rate + per-target depths). */
    fun setLfo(lfo: LfoSettings) {
        val safe = lfo.sanitized()
        _lfo.value = safe
        pushLfoToEngine(safe)
    }

    /** Pitch-bend wheel range in semitones, 1..24. */
    fun setPitchBendRange(semis: Float) {
        val safe = semis.coerceIn(1f, 24f)
        _pitchBendRange.value = safe
        engine.setPitchBendRange(safe)
    }

    /** Replace the whole FX-bus state (spread + chorus + delay + reverb). */
    fun setFx(fx: FxSettings) {
        val safe = fx.sanitized()
        _fx.value = safe
        pushFxToEngine(safe)
    }

    fun engine(): NativeSynth = engine

    private inline fun <T> MutableStateFlow<T>.update(transform: (T) -> T) {
        value = transform(value)
    }
}

/** Plain ADSR carrier; seconds are real-time seconds. [curve] in [-1, +1]. */
data class Adsr(
    val attackSec: Float = 0.005f,
    val decaySec: Float = 0.150f,
    val sustain: Float = 0.700f,
    val releaseSec: Float = 0.250f,
    val curve: Float = 0f,
)

/** State-variable low-pass filter settings. */
data class FilterSettings(
    val cutoffHz: Float = 18000f,
    val resonance: Float = 0f,
)

/** Per-voice shaping that isn't part of the envelope or filter. */
data class VoiceShaping(
    val velocitySensitivity: Float = 1f,
    val glideSec: Float = 0f,
)

/**
 * Engine-wide LFO settings. One sine LFO with independent per-target
 * depths; all depths at 0 make it a bit-exact no-op, so pre-LFO presets
 * sound identical.
 */
data class LfoSettings(
    val rateHz: Float = 5f,
    val vibratoSemis: Float = 0f,   // pitch depth in semitones, 0..1
    val filterDepth: Float = 0f,    // 0..1 → ±2 octaves of cutoff sweep
    val tremoloDepth: Float = 0f,   // 0..1 → gain dips to (1 - depth)
) {
    fun sanitized() = LfoSettings(
        rateHz = rateHz.coerceIn(0.05f, 20f),
        vibratoSemis = vibratoSemis.coerceIn(0f, 1f),
        filterDepth = filterDepth.coerceIn(0f, 1f),
        tremoloDepth = tremoloDepth.coerceIn(0f, 1f),
    )
}

/** Master-bus chorus settings. Wet 0 = bypass. */
data class ChorusSettings(
    val rateHz: Float = 0.8f,
    val depth: Float = 0.35f,
    val wet: Float = 0f,
)

/** Master-bus stereo delay settings. Wet 0 = bypass. */
data class DelaySettings(
    val timeSec: Float = 0.3f,
    val feedback: Float = 0.35f,
    val wet: Float = 0f,
    val pingPong: Boolean = true,
)

/** Master-bus Freeverb settings. Wet 0 = bypass. */
data class ReverbSettings(
    val size: Float = 0.5f,
    val damp: Float = 0.5f,
    val wet: Float = 0f,
)

/**
 * Complete FX-bus state. Defaults are a bit-exact passthrough, so patches
 * from before the FX bus existed sound identical.
 */
data class FxSettings(
    val stereoSpread: Float = 0f,
    val chorus: ChorusSettings = ChorusSettings(),
    val delay: DelaySettings = DelaySettings(),
    val reverb: ReverbSettings = ReverbSettings(),
) {
    fun sanitized() = FxSettings(
        stereoSpread = stereoSpread.coerceIn(0f, 1f),
        chorus = ChorusSettings(
            rateHz = chorus.rateHz.coerceIn(0.05f, 3f),
            depth = chorus.depth.coerceIn(0f, 1f),
            wet = chorus.wet.coerceIn(0f, 1f),
        ),
        delay = DelaySettings(
            timeSec = delay.timeSec.coerceIn(0.05f, 1f),
            feedback = delay.feedback.coerceIn(0f, 0.9f),
            wet = delay.wet.coerceIn(0f, 1f),
            pingPong = delay.pingPong,
        ),
        reverb = ReverbSettings(
            size = reverb.size.coerceIn(0f, 1f),
            damp = reverb.damp.coerceIn(0f, 1f),
            wet = reverb.wet.coerceIn(0f, 1f),
        ),
    )
}
