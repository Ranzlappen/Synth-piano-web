package io.github.ranzlappen.synthpiano.audio.dj

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackDecoderWaveformTest {

    @Test
    fun foldsMinMaxPerBucketAcrossChunks() {
        val buckets = 4
        val waveform = FloatArray(2 * buckets)
        val framesPerBucket = 10L

        // Chunk 1: frames 0..9 (bucket 0) all +0.5; frames 10..14 (bucket 1) -0.25.
        val chunk1 = ShortArray(15) { i ->
            if (i < 10) (0.5f * 32768).toInt().toShort() else (-0.25f * 32768).toInt().toShort()
        }
        TrackDecoder.foldWaveform(waveform, chunk1, 15, 1, 0L, framesPerBucket)
        // Chunk 2 continues at frame 15: fills bucket 1 with +1.0.
        val chunk2 = ShortArray(5) { 32767 }
        TrackDecoder.foldWaveform(waveform, chunk2, 5, 1, 15L, framesPerBucket)

        assertEquals(0f, waveform[0], 1e-4f)          // bucket 0 min (no negatives)
        assertEquals(0.5f, waveform[1], 1e-3f)        // bucket 0 max
        assertEquals(-0.25f, waveform[2], 1e-3f)      // bucket 1 min
        assertEquals(1.0f, waveform[3], 1e-3f)        // bucket 1 max
        assertEquals(0f, waveform[4], 0f)             // bucket 2 untouched
    }

    @Test
    fun stereoFramesAreMonoFolded() {
        val waveform = FloatArray(2)
        // One frame: L = +1.0, R = -1.0 → mono fold 0.
        val chunk = shortArrayOf(32767, -32768)
        TrackDecoder.foldWaveform(waveform, chunk, 1, 2, 0L, 4L)
        assertEquals(0f, waveform[0], 1e-3f)
        assertEquals(0f, waveform[1], 1e-3f)
    }

    @Test
    fun framesBeyondBucketRangeAreIgnored() {
        val waveform = FloatArray(2)
        val chunk = ShortArray(20) { 32767 }
        // Only bucket 0 exists (framesPerBucket = 10); frames 10+ must not crash.
        TrackDecoder.foldWaveform(waveform, chunk, 20, 1, 0L, 10L)
        assertEquals(1.0f, waveform[1], 1e-3f)
    }
}
