package io.github.ranzlappen.synthpiano.audio.dj

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.abs

class BpmEstimatorTest {

    private val sampleRate = 44100

    /** Synthesize [seconds] of a click track at [bpm] and feed it in chunks. */
    private fun feedClickTrack(estimator: BpmEstimator, bpm: Double, seconds: Int) {
        val totalFrames = sampleRate * seconds
        val beatPeriod = (60.0 / bpm * sampleRate)
        val clickLen = sampleRate / 100 // 10 ms bursts
        val chunk = ShortArray(4096)
        var frame = 0L
        while (frame < totalFrames) {
            val n = minOf(chunk.size.toLong(), totalFrames - frame).toInt()
            for (i in 0 until n) {
                val posInBeat = (frame + i) % beatPeriod.toLong()
                chunk[i] = if (posInBeat < clickLen) 12000 else 0
            }
            estimator.feed(chunk, n, 1)
            frame += n
        }
    }

    @Test
    fun detectsSteadyClickTrack() {
        val estimator = BpmEstimator(sampleRate)
        feedClickTrack(estimator, bpm = 128.0, seconds = 30)
        val bpm = estimator.estimate()
        assertNotNull("expected a tempo on a steady click track", bpm)
        assertEquals(128.0f, bpm!!, 1.5f)
    }

    @Test
    fun detectsSlowTempo() {
        val estimator = BpmEstimator(sampleRate)
        feedClickTrack(estimator, bpm = 85.0, seconds = 30)
        val bpm = estimator.estimate()
        assertNotNull(bpm)
        assertEquals(85.0f, bpm!!, 1.5f)
    }

    @Test
    fun silenceYieldsNoTempo() {
        val estimator = BpmEstimator(sampleRate)
        val silence = ShortArray(4096)
        repeat(300) { estimator.feed(silence, silence.size, 1) }
        assertNull(estimator.estimate())
    }

    @Test
    fun tooShortInputYieldsNoTempo() {
        val estimator = BpmEstimator(sampleRate)
        feedClickTrack(estimator, bpm = 120.0, seconds = 3)
        assertNull(estimator.estimate())
    }

    @Test
    fun stereoInputFoldsToMono() {
        val estimator = BpmEstimator(sampleRate)
        val totalFrames = sampleRate * 20
        val beatPeriod = (60.0 / 120.0 * sampleRate)
        val clickLen = sampleRate / 100
        val chunk = ShortArray(4096 * 2)
        var frame = 0L
        while (frame < totalFrames) {
            val n = minOf(4096L, totalFrames - frame).toInt()
            for (i in 0 until n) {
                val posInBeat = (frame + i) % beatPeriod.toLong()
                val s: Short = if (posInBeat < clickLen) 12000 else 0
                chunk[i * 2] = s
                chunk[i * 2 + 1] = s
            }
            estimator.feed(chunk, n, 2)
            frame += n
        }
        val bpm = estimator.estimate()
        assertNotNull(bpm)
        assertEquals(120.0f, bpm!!, 1.5f)
        // Sanity: result is inside the estimator's declared range.
        assert(abs(bpm - 120f) < 2f)
    }
}
