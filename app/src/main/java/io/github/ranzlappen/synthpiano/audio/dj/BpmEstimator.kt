package io.github.ranzlappen.synthpiano.audio.dj

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Streaming tempo estimator fed from the decode loop, so BPM detection
 * costs one extra pass over samples that are already in cache.
 *
 * Method: fold the track into a ~100 Hz RMS energy envelope while
 * decoding, then at the end autocorrelate the half-wave-rectified energy
 * flux (onset strength) over lags corresponding to 70–180 BPM, with
 * harmonic reinforcement so the beat period wins over its half/double.
 * Deliberately compact — a full beat tracker is overkill for a deck
 * readout; this lands within a fraction of a BPM on steady material and
 * returns null (unknown) rather than guessing on beatless audio.
 */
class BpmEstimator(sampleRate: Int) {

    private val hopFrames = max(1, sampleRate / ENVELOPE_HZ)
    private var envelope = FloatArray(4096)
    private var envCount = 0
    private var hopAccum = 0.0
    private var hopFilled = 0

    /** Accumulate one decoded chunk (interleaved 16-bit PCM). */
    fun feed(shorts: ShortArray, frames: Int, channels: Int) {
        for (f in 0 until frames) {
            val base = f * channels
            var s = shorts[base].toFloat()
            if (channels == 2) s = (s + shorts[base + 1]) * 0.5f
            s /= 32768f
            hopAccum += (s * s).toDouble()
            if (++hopFilled >= hopFrames) {
                if (envCount == envelope.size) {
                    envelope = envelope.copyOf(envelope.size * 2)
                }
                envelope[envCount++] = sqrt(hopAccum / hopFilled).toFloat()
                hopAccum = 0.0
                hopFilled = 0
            }
        }
    }

    /** Detected tempo in BPM, or null when no periodicity stands out. */
    fun estimate(): Float? {
        // Need at least ~8 s of envelope for a stable autocorrelation.
        if (envCount < 8 * ENVELOPE_HZ) return null

        // Onset strength: half-wave-rectified energy flux.
        val n = envCount - 1
        val onset = FloatArray(n)
        for (i in 0 until n) {
            onset[i] = max(0f, envelope[i + 1] - envelope[i])
        }
        // Remove the mean so silence between beats doesn't correlate.
        var mean = 0f
        for (v in onset) mean += v
        mean /= n
        for (i in 0 until n) onset[i] -= mean

        val minLag = ENVELOPE_HZ * 60 / MAX_BPM   // 180 BPM
        val maxLag = ENVELOPE_HZ * 60 / MIN_BPM   // 70 BPM
        if (n <= maxLag * 2) return null

        val ac = FloatArray(maxLag * 2 + 1)
        for (lag in minLag..(maxLag * 2).coerceAtMost(n - 1)) {
            var sum = 0f
            for (i in 0 until n - lag) sum += onset[i] * onset[i + lag]
            ac[lag] = sum / (n - lag)
        }

        var bestLag = -1
        var bestScore = 0f
        var scoreSum = 0f
        var scoreCount = 0
        for (lag in minLag..maxLag) {
            // Reinforce with the two-beat harmonic so the true period beats
            // its own half.
            var score = ac[lag]
            if (lag * 2 < ac.size) score += 0.5f * ac[lag * 2]
            scoreSum += abs(score)
            scoreCount++
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }
        if (bestLag < 0 || scoreCount == 0) return null
        // Confidence gate: the peak must clearly rise above the average
        // score, or the material has no usable pulse.
        val avg = scoreSum / scoreCount
        if (avg <= 0f || bestScore < avg * 2.0f) return null

        // Parabolic interpolation around the peak for sub-hop precision.
        var lag = bestLag.toFloat()
        if (bestLag > minLag && bestLag < maxLag) {
            val y0 = ac[bestLag - 1]
            val y1 = ac[bestLag]
            val y2 = ac[bestLag + 1]
            val denom = y0 - 2f * y1 + y2
            if (abs(denom) > 1e-9f) {
                lag += 0.5f * (y0 - y2) / denom
            }
        }
        val bpm = ENVELOPE_HZ * 60f / lag
        return min(max(bpm, MIN_BPM.toFloat()), MAX_BPM.toFloat())
    }

    private companion object {
        const val ENVELOPE_HZ = 100
        const val MIN_BPM = 70
        const val MAX_BPM = 180
    }
}
