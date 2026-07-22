package io.github.ranzlappen.synthpiano.audio.dj

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Records every call so tests can assert on the exact native traffic.
 * Position echoes whatever was last seeked.
 */
private class FakeDjNative : DjNative {
    val calls = mutableListOf<String>()
    private val playing = BooleanArray(2)
    private val position = DoubleArray(2)

    override fun start(): Boolean {
        calls += "start"
        return true
    }
    override fun stop() { calls += "stop" }
    override fun destroy() { calls += "destroy" }
    override fun beginLoad(deck: Int, sampleRate: Int, channels: Int, totalFrames: Long) = true
    override fun appendPcm(deck: Int, data: ShortArray, frames: Int) = true
    override fun finishLoad(deck: Int) = true
    override fun setPlaying(deck: Int, playing: Boolean) {
        this.playing[deck] = playing
        calls += "setPlaying($deck,$playing)"
    }
    override fun seekFrames(deck: Int, frames: Double) {
        position[deck] = frames
        calls += "seekFrames($deck,${frames.toLong()})"
    }
    override fun setPitchPercent(deck: Int, percent: Float) { calls += "pitch($deck,$percent)" }
    override fun setNudge(deck: Int, mult: Float) { calls += "nudge($deck,$mult)" }
    override fun setScratching(deck: Int, on: Boolean) { calls += "scratch($deck,$on)" }
    override fun setScratchTarget(deck: Int, frames: Double) {
        calls += "scratchTarget($deck,${frames.toLong()})"
    }
    override fun setVolume(deck: Int, volume: Float) { calls += "volume($deck,$volume)" }
    override fun setFilter(deck: Int, v: Float) { calls += "filter($deck,$v)" }
    override fun setEq(deck: Int, lowDb: Float, midDb: Float, highDb: Float) {
        calls += "eq($deck,$lowDb,$midDb,$highDb)"
    }
    override fun setLoop(deck: Int, startFrame: Long, endFrame: Long, on: Boolean) {
        calls += "loop($deck,$startFrame,$endFrame,$on)"
    }
    override fun setCrossfader(x: Float) { calls += "xf($x)" }
    override fun setMaster(m: Float) { calls += "master($m)" }
    override fun positionFrames(deck: Int) = position[deck]
    override fun isPlaying(deck: Int) = playing[deck]
    override fun deckPeak(deck: Int) = 0f
    override fun masterPeak() = 0f
    override fun sampleRate() = 48000
}

/**
 * JVM tests for the controller's transport logic against the fake native.
 * The controller is constructed without a Context — the tests only touch
 * paths that never reach it (load() is exercised on-device instead).
 */
@kotlinx.coroutines.ExperimentalCoroutinesApi
class DjControllerLogicTest {

    // DjController builds its scope on Dispatchers.Main.immediate; give the
    // JVM a main dispatcher (none of these tests actually dispatch to it).
    @Before
    fun setMainDispatcher() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun resetMainDispatcher() = Dispatchers.resetMain()

    private fun controller(fake: FakeDjNative): DjController =
        DjController(appContext = null, native = fake)

    private fun prepareDeck(c: DjController, id: DeckId) {
        val s = c.state(id)
        s.isPrepared = true
        s.sampleRate = 48000
        s.totalFrames = 48000L * 60
        s.durationMs = 60_000
    }

    @Test
    fun cdjCueSetsPointWhilePausedAndReturnsWhilePlaying() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.A)
        val state = c.state(DeckId.A)

        // Paused at 5000 ms: cue captures the point.
        state.positionMs = 5000
        c.cue(DeckId.A)
        assertEquals(5000, state.cueMs)
        assertFalse(state.isPlaying)

        // Play on, drift to 9000 ms, cue again: pause + jump back to 5000.
        c.playPause(DeckId.A)
        assertTrue(state.isPlaying)
        state.positionMs = 9000
        c.cue(DeckId.A)
        assertFalse(state.isPlaying)
        assertEquals(5000, state.positionMs)
        assertTrue(fake.calls.contains("setPlaying(0,false)"))
        assertTrue(fake.calls.contains("seekFrames(0,${5 * 48000L})"))
    }

    @Test
    fun pitchClampsToSelectedRangeAndRangeSwitchReclamps() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.B)
        val state = c.state(DeckId.B)

        c.setPitchPercent(DeckId.B, 30f)          // default range ±16
        assertEquals(16f, state.pitchPercent, 0f)
        c.setPitchRange(DeckId.B, PitchRange.FIFTY)
        c.setPitchPercent(DeckId.B, 30f)
        assertEquals(30f, state.pitchPercent, 0f)
        c.setPitchRange(DeckId.B, PitchRange.EIGHT)
        assertEquals(8f, state.pitchPercent, 0f)  // re-clamped on range change
    }

    @Test
    fun loopInOutExitLifecycle() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.A)
        val state = c.state(DeckId.A)

        state.positionMs = 10_000
        c.loopIn(DeckId.A)
        assertFalse(state.loopOn)               // armed only after OUT
        assertEquals(10_000, state.loopStartMs)

        state.positionMs = 12_000
        c.loopOut(DeckId.A)
        assertTrue(state.loopOn)
        assertEquals(12_000, state.loopEndMs)
        assertTrue(fake.calls.contains("loop(0,${10 * 48000L},${12 * 48000L},true)"))

        c.loopExit(DeckId.A)
        assertFalse(state.loopOn)
    }

    @Test
    fun loopOutBeforeInIsRejected() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.A)
        val state = c.state(DeckId.A)
        state.positionMs = 8000
        c.loopIn(DeckId.A)
        state.positionMs = 4000                  // playhead behind the in point
        c.loopOut(DeckId.A)
        assertFalse(state.loopOn)
    }

    @Test
    fun pausedJogScratchesAndPlayingJogNudges() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.A)
        val state = c.state(DeckId.A)

        // Paused: jogStart enters scratch mode; a quarter turn forward
        // advances the target by 450 ms of track (1800 ms per rev).
        c.jogStart(DeckId.A)
        assertTrue(fake.calls.contains("scratch(0,true)"))
        c.jog(DeckId.A, (Math.PI / 2).toFloat(), 0.016f)
        assertTrue(fake.calls.any { it.startsWith("scratchTarget(0,${(0.45 * 48000).toLong()}") })
        c.jogEnd(DeckId.A)
        assertTrue(fake.calls.contains("scratch(0,false)"))

        // Playing: jog becomes a bounded nudge, no scratch mode.
        fake.calls.clear()
        c.playPause(DeckId.A)
        c.jogStart(DeckId.A)
        assertFalse(fake.calls.contains("scratch(0,true)"))
        c.jog(DeckId.A, 0.5f, 0.016f)
        assertTrue(fake.calls.any { it.startsWith("nudge(0,") })
        state.isPlaying = true // still playing
    }

    @Test
    fun pauseAllStopsBothDecksAndScratchModes() {
        val fake = FakeDjNative()
        val c = controller(fake)
        prepareDeck(c, DeckId.A)
        prepareDeck(c, DeckId.B)
        c.playPause(DeckId.A)
        c.playPause(DeckId.B)
        c.pauseAll()
        assertFalse(c.deckA.isPlaying)
        assertFalse(c.deckB.isPlaying)
        assertTrue(fake.calls.contains("setPlaying(0,false)"))
        assertTrue(fake.calls.contains("setPlaying(1,false)"))
    }
}
