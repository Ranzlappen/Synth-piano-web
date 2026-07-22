package io.github.ranzlappen.synthpiano.audio.dj

/**
 * JNI-free surface of the native DJ engine, so [DjController] logic is
 * testable on the JVM against a fake. Deck indices are 0 (A) and 1 (B).
 */
interface DjNative {
    fun start(): Boolean
    fun stop()
    fun destroy()

    fun beginLoad(deck: Int, sampleRate: Int, channels: Int, totalFrames: Long): Boolean
    fun appendPcm(deck: Int, data: ShortArray, frames: Int): Boolean
    fun finishLoad(deck: Int): Boolean

    fun setPlaying(deck: Int, playing: Boolean)
    fun seekFrames(deck: Int, frames: Double)
    fun setPitchPercent(deck: Int, percent: Float)
    fun setNudge(deck: Int, mult: Float)
    fun setScratching(deck: Int, on: Boolean)
    fun setScratchTarget(deck: Int, frames: Double)
    fun setVolume(deck: Int, volume: Float)
    fun setEq(deck: Int, lowDb: Float, midDb: Float, highDb: Float)
    /** One-knob DJ filter: -1 = full low-pass, 0 = off, +1 = full high-pass. */
    fun setFilter(deck: Int, v: Float)
    fun setLoop(deck: Int, startFrame: Long, endFrame: Long, on: Boolean)
    fun setCrossfader(x: Float)
    fun setMaster(m: Float)

    fun positionFrames(deck: Int): Double
    fun isPlaying(deck: Int): Boolean
    fun deckPeak(deck: Int): Float
    fun masterPeak(): Float
    fun sampleRate(): Int
}

/**
 * Thin JNI wrapper around the native two-deck DJ engine (`dj_engine.cpp`).
 * Mirrors [io.github.ranzlappen.synthpiano.audio.NativeSynth]: heap handle,
 * every method safe from any thread (atomics on the C++ side), loading
 * calls restricted to one thread at a time per deck (Dispatchers.IO in
 * [TrackDecoder]).
 */
class NativeDj : DjNative {

    private var handle: Long = 0L

    init {
        System.loadLibrary("synthpiano")
        handle = nativeCreate()
        require(handle != 0L) { "native DJ engine allocation failed" }
    }

    override fun start(): Boolean = nativeStart(handle)
    override fun stop() = nativeStop(handle)

    override fun destroy() {
        if (handle != 0L) {
            nativeStop(handle)
            nativeDestroy(handle)
            handle = 0L
        }
    }

    override fun beginLoad(deck: Int, sampleRate: Int, channels: Int, totalFrames: Long): Boolean =
        nativeBeginLoad(handle, deck, sampleRate, channels, totalFrames)

    override fun appendPcm(deck: Int, data: ShortArray, frames: Int): Boolean =
        nativeAppendPcm(handle, deck, data, frames)

    override fun finishLoad(deck: Int): Boolean = nativeFinishLoad(handle, deck)

    override fun setPlaying(deck: Int, playing: Boolean) = nativeSetPlaying(handle, deck, playing)
    override fun seekFrames(deck: Int, frames: Double) = nativeSeekFrames(handle, deck, frames)

    override fun setPitchPercent(deck: Int, percent: Float) =
        nativeSetPitchPercent(handle, deck, percent.coerceIn(-50f, 50f))

    override fun setNudge(deck: Int, mult: Float) =
        nativeSetNudge(handle, deck, mult.coerceIn(0.5f, 1.5f))

    override fun setScratching(deck: Int, on: Boolean) = nativeSetScratching(handle, deck, on)

    override fun setScratchTarget(deck: Int, frames: Double) =
        nativeSetScratchTarget(handle, deck, frames)

    override fun setVolume(deck: Int, volume: Float) =
        nativeSetVolume(handle, deck, volume.coerceIn(0f, 1f))

    override fun setEq(deck: Int, lowDb: Float, midDb: Float, highDb: Float) = nativeSetEq(
        handle, deck,
        lowDb.coerceIn(-26f, 6f), midDb.coerceIn(-26f, 6f), highDb.coerceIn(-26f, 6f),
    )

    override fun setFilter(deck: Int, v: Float) =
        nativeSetFilter(handle, deck, v.coerceIn(-1f, 1f))

    override fun setLoop(deck: Int, startFrame: Long, endFrame: Long, on: Boolean) =
        nativeSetLoop(handle, deck, startFrame, endFrame, on)

    override fun setCrossfader(x: Float) = nativeSetCrossfader(handle, x.coerceIn(0f, 1f))
    override fun setMaster(m: Float) = nativeSetMaster(handle, m.coerceIn(0f, 1f))

    override fun positionFrames(deck: Int): Double = nativeGetPositionFrames(handle, deck)
    override fun isPlaying(deck: Int): Boolean = nativeIsPlaying(handle, deck)
    override fun deckPeak(deck: Int): Float = nativeGetDeckPeak(handle, deck)
    override fun masterPeak(): Float = nativeGetMasterPeak(handle)
    override fun sampleRate(): Int = nativeGetSampleRate(handle)

    // --- JNI ---

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeStart(handle: Long): Boolean
    private external fun nativeStop(handle: Long)

    private external fun nativeBeginLoad(
        handle: Long, deck: Int, sampleRate: Int, channels: Int, totalFrames: Long
    ): Boolean
    private external fun nativeAppendPcm(
        handle: Long, deck: Int, data: ShortArray, frames: Int
    ): Boolean
    private external fun nativeFinishLoad(handle: Long, deck: Int): Boolean

    private external fun nativeSetPlaying(handle: Long, deck: Int, playing: Boolean)
    private external fun nativeSeekFrames(handle: Long, deck: Int, frames: Double)
    private external fun nativeSetPitchPercent(handle: Long, deck: Int, percent: Float)
    private external fun nativeSetNudge(handle: Long, deck: Int, mult: Float)
    private external fun nativeSetScratching(handle: Long, deck: Int, on: Boolean)
    private external fun nativeSetScratchTarget(handle: Long, deck: Int, frames: Double)
    private external fun nativeSetVolume(handle: Long, deck: Int, volume: Float)
    private external fun nativeSetEq(
        handle: Long, deck: Int, lowDb: Float, midDb: Float, highDb: Float
    )
    private external fun nativeSetFilter(handle: Long, deck: Int, v: Float)
    private external fun nativeSetLoop(
        handle: Long, deck: Int, startFrame: Long, endFrame: Long, on: Boolean
    )
    private external fun nativeSetCrossfader(handle: Long, x: Float)
    private external fun nativeSetMaster(handle: Long, m: Float)

    private external fun nativeGetPositionFrames(handle: Long, deck: Int): Double
    private external fun nativeIsPlaying(handle: Long, deck: Int): Boolean
    private external fun nativeGetDeckPeak(handle: Long, deck: Int): Float
    private external fun nativeGetMasterPeak(handle: Long): Float
    private external fun nativeGetSampleRate(handle: Long): Int
}
