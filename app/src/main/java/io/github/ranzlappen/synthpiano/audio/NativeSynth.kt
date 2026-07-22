package io.github.ranzlappen.synthpiano.audio

/**
 * Thin JNI wrapper around the native synth engine.
 *
 * Lifecycle: construct exactly once (engine is heap-allocated in C++),
 * call [start] before any note events, call [destroy] on app teardown.
 *
 * All methods are safe to call from any thread; they enqueue into
 * lock-free atomics or SPSC rings on the C++ side.
 */
class NativeSynth {

    companion object {
        /** Mirrors [kMaxVoices] in `synth_engine.h`. */
        const val MAX_VOICES = 16
    }

    private var handle: Long = 0L

    init {
        System.loadLibrary("synthpiano")
        handle = nativeCreate()
        require(handle != 0L) { "native engine allocation failed" }
    }

    fun start(): Boolean = nativeStart(handle)
    fun stop() = nativeStop(handle)

    fun destroy() {
        if (handle != 0L) {
            nativeStop(handle)
            nativeDestroy(handle)
            handle = 0L
        }
    }

    fun noteOn(midiNote: Int, velocity: Float = 1.0f) =
        nativeNoteOn(handle, midiNote, velocity.coerceIn(0f, 1f))

    fun noteOff(midiNote: Int) = nativeNoteOff(handle, midiNote)

    fun allNotesOff() = nativeAllNotesOff(handle)

    /**
     * Sustain pedal latch. While held, incoming note-offs are deferred to
     * their voices' release stage; releasing the pedal triggers the
     * deferred releases. Idempotent.
     */
    fun postSustain(down: Boolean) = nativePostSustain(handle, down)

    /** Expression (CC#11) as a continuous gain multiplier in [0, 1]. */
    fun setExpression(value: Float) =
        nativePostExpression(handle, value.coerceIn(0f, 1f))

    /** Channel aftertouch (status 0xD0) in [0, 1]. */
    fun setChannelPressure(value: Float) =
        nativePostChannelPressure(handle, value.coerceIn(0f, 1f))

    /** Pitch-bend wheel in [-1, 1]; full deflection spans [setPitchBendRange] semitones. */
    fun postPitchBend(value: Float) =
        nativePostPitchBend(handle, value.coerceIn(-1f, 1f))

    /** Mod wheel (CC#1) in [0, 1]; adds LFO vibrato on top of the slider depth. */
    fun postModWheel(value: Float) =
        nativePostModWheel(handle, value.coerceIn(0f, 1f))

    fun setWaveform(w: Waveform) = nativeSetWaveform(handle, w.ordinal)

    fun setAdsr(attackSec: Float, decaySec: Float, sustain: Float, releaseSec: Float) =
        nativeSetAdsr(handle, attackSec, decaySec, sustain, releaseSec)

    fun setMasterAmp(amp: Float) =
        nativeSetMasterAmp(handle, amp.coerceIn(0f, 1f))

    fun setEnvelopeCurve(curve: Float) =
        nativeSetEnvelopeCurve(handle, curve.coerceIn(-1f, 1f))

    /**
     * Push a multi-segment envelope shape down to the engine. Vertices is a
     * flat (timeSec, level, curve) triple per breakpoint; sustainIndex picks
     * the held vertex. The native side validates and clamps before
     * publishing under a SeqLock so the audio thread always sees a coherent
     * snapshot.
     */
    fun setEnvelopeShape(vertices: FloatArray, sustainIndex: Int) =
        nativeSetEnvelopeShape(handle, vertices, sustainIndex)

    fun setFilter(cutoffHz: Float, resonance: Float) =
        nativeSetFilter(handle, cutoffHz.coerceIn(20f, 20000f), resonance.coerceIn(0f, 1f))

    fun setVelocitySensitivity(v: Float) =
        nativeSetVelocitySensitivity(handle, v.coerceIn(0f, 1f))

    /**
     * Engine-wide sine LFO. [rateHz] 0.05..20; [vibratoSemis] pitch depth in
     * semitones 0..1; [filterDepth] 0..1 sweeps the cutoff ±2 octaves;
     * [tremoloDepth] 0..1 dips the gain to (1 - depth). All depths at 0 make
     * the LFO a bit-exact no-op.
     */
    fun setLfo(rateHz: Float, vibratoSemis: Float, filterDepth: Float, tremoloDepth: Float) =
        nativeSetLfo(
            handle,
            rateHz.coerceIn(0.05f, 20f),
            vibratoSemis.coerceIn(0f, 1f),
            filterDepth.coerceIn(0f, 1f),
            tremoloDepth.coerceIn(0f, 1f),
        )

    /** Pitch-bend wheel range in semitones, 1..24. Default 2. */
    fun setPitchBendRange(semis: Float) =
        nativeSetPitchBendRange(handle, semis.coerceIn(1f, 24f))

    fun setGlideSec(s: Float) =
        nativeSetGlideSec(handle, s.coerceIn(0f, 0.5f))

    /** Pre-filter waveshaper depth, 0 (clean) … 1 (heavy tanh saturation). */
    fun setDrive(d: Float) =
        nativeSetDrive(handle, d.coerceIn(0f, 1f))

    /** Note-based stereo spread, 0 (mono) … 1 (low notes left, high notes right). */
    fun setStereoSpread(s: Float) =
        nativeSetStereoSpread(handle, s.coerceIn(0f, 1f))

    /** Master-bus chorus. Wet 0 bypasses. */
    fun setChorus(rateHz: Float, depth: Float, wet: Float) =
        nativeSetChorus(
            handle,
            rateHz.coerceIn(0.05f, 3f),
            depth.coerceIn(0f, 1f),
            wet.coerceIn(0f, 1f),
        )

    /** Master-bus stereo delay. Wet 0 bypasses; feedback capped below runaway. */
    fun setDelay(timeSec: Float, feedback: Float, wet: Float, pingPong: Boolean) =
        nativeSetDelay(
            handle,
            timeSec.coerceIn(0.05f, 1.0f),
            feedback.coerceIn(0f, 0.9f),
            wet.coerceIn(0f, 1f),
            pingPong,
        )

    /** Master-bus Freeverb. Wet 0 bypasses. */
    fun setReverb(size: Float, damp: Float, wet: Float) =
        nativeSetReverb(
            handle,
            size.coerceIn(0f, 1f),
            damp.coerceIn(0f, 1f),
            wet.coerceIn(0f, 1f),
        )

    fun setPolyCompensation(v: Float) =
        nativeSetPolyCompensation(handle, v.coerceIn(0f, 1f))

    /**
     * Pre-limiter input gain. 1.0 = neutral, <1 = cleaner peaks, >1 = warmer
     * tanh saturation. Range chosen to keep the output limiter graceful.
     */
    fun setHeadroom(v: Float) =
        nativeSetHeadroom(handle, v.coerceIn(0.5f, 1.5f))

    /**
     * Active-voice cap. Voice indices >= [n] are never allocated, so reducing
     * polyphony immediately bounds CPU and reduces stacking-induced clipping.
     */
    fun setMaxPolyphony(n: Int) =
        nativeSetMaxPolyphony(handle, n.coerceIn(1, MAX_VOICES))

    /** Diagnostic: total NoteEvents dropped because the SPSC ring was full. */
    fun eventDropCount(): Int = nativeGetEventDropCount(handle)

    fun sampleRate(): Int = nativeGetSampleRate(handle)

    /** Returns peak magnitude since last call, in [0, 1]. */
    fun masterPeak(): Float = nativeGetMasterPeak(handle)

    fun setRecordingEnabled(on: Boolean) = nativeSetRecordingEnabled(handle, on)

    /**
     * Drains stereo float frames out of the audio thread's recording ring.
     *
     * @param out interleaved L,R,L,R... buffer (size must be even).
     * @param maxFrames cap on stereo frames to drain; 0 means "as many as fit".
     * @return frames actually written (≤ maxFrames, ≤ out.size/2).
     */
    fun drainRecording(out: FloatArray, maxFrames: Int = 0): Int =
        nativeDrainRecording(handle, out, maxFrames)

    fun setScopeEnabled(on: Boolean) = nativeSetScopeEnabled(handle, on)

    /**
     * Drains mono master-mix samples from the oscilloscope tap into [out].
     * @return frames written (≤ maxFrames, ≤ out.size).
     */
    fun drainScope(out: FloatArray, maxFrames: Int = 0): Int =
        nativeDrainScope(handle, out, maxFrames)

    // --- JNI ---

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeStart(handle: Long): Boolean
    private external fun nativeStop(handle: Long)

    private external fun nativeNoteOn(handle: Long, midiNote: Int, velocity: Float)
    private external fun nativeNoteOff(handle: Long, midiNote: Int)
    private external fun nativeAllNotesOff(handle: Long)
    private external fun nativePostSustain(handle: Long, down: Boolean)
    private external fun nativePostExpression(handle: Long, value: Float)
    private external fun nativePostChannelPressure(handle: Long, value: Float)
    private external fun nativePostPitchBend(handle: Long, value: Float)
    private external fun nativePostModWheel(handle: Long, value: Float)

    private external fun nativeSetWaveform(handle: Long, type: Int)
    private external fun nativeSetAdsr(
        handle: Long, attack: Float, decay: Float, sustain: Float, release: Float
    )
    private external fun nativeSetMasterAmp(handle: Long, amp: Float)

    private external fun nativeSetEnvelopeCurve(handle: Long, curve: Float)
    private external fun nativeSetEnvelopeShape(handle: Long, vertices: FloatArray, sustainIndex: Int)
    private external fun nativeSetFilter(handle: Long, cutoffHz: Float, resonance: Float)
    private external fun nativeSetVelocitySensitivity(handle: Long, v: Float)
    private external fun nativeSetGlideSec(handle: Long, s: Float)
    private external fun nativeSetLfo(
        handle: Long, rateHz: Float, vibratoSemis: Float, filterDepth: Float, tremoloDepth: Float
    )
    private external fun nativeSetPitchBendRange(handle: Long, semis: Float)
    private external fun nativeSetDrive(handle: Long, d: Float)
    private external fun nativeSetStereoSpread(handle: Long, s: Float)
    private external fun nativeSetChorus(handle: Long, rateHz: Float, depth: Float, wet: Float)
    private external fun nativeSetDelay(
        handle: Long, timeSec: Float, feedback: Float, wet: Float, pingPong: Boolean
    )
    private external fun nativeSetReverb(handle: Long, size: Float, damp: Float, wet: Float)
    private external fun nativeSetPolyCompensation(handle: Long, v: Float)
    private external fun nativeSetHeadroom(handle: Long, v: Float)
    private external fun nativeSetMaxPolyphony(handle: Long, n: Int)
    private external fun nativeGetEventDropCount(handle: Long): Int

    private external fun nativeGetSampleRate(handle: Long): Int
    private external fun nativeGetMasterPeak(handle: Long): Float

    private external fun nativeSetRecordingEnabled(handle: Long, on: Boolean)
    private external fun nativeDrainRecording(handle: Long, out: FloatArray, maxFrames: Int): Int

    private external fun nativeSetScopeEnabled(handle: Long, on: Boolean)
    private external fun nativeDrainScope(handle: Long, out: FloatArray, maxFrames: Int): Int
}
