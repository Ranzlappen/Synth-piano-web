package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.max

/**
 * Track overview: the decoder's min/max buckets drawn as a filled band,
 * colored played/unplayed around the playhead, with cue and loop markers.
 * Tap or drag anywhere to seek — this replaces the old seek slider.
 */
@Composable
fun WaveformStrip(
    waveform: FloatArray?,
    waveformBuckets: Int,
    positionMs: Int,
    durationMs: Int,
    cueMs: Int,
    loopStartMs: Int,
    loopEndMs: Int,
    loopOn: Boolean,
    enabled: Boolean,
    onSeek: (ms: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val played = MaterialTheme.colorScheme.primary
    val unplayed = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.30f)
    val playheadColor = MaterialTheme.colorScheme.onSurface
    val cueColor = MaterialTheme.colorScheme.tertiary
    val loopColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.30f)
    val trough = Color.Black.copy(alpha = 0.35f)

    val onSeekRef = rememberUpdatedState(onSeek)
    val durationRef = rememberUpdatedState(durationMs)
    val enabledRef = rememberUpdatedState(enabled)

    fun seekAt(x: Float, width: Float) {
        if (!enabledRef.value || durationRef.value <= 0 || width <= 0f) return
        val frac = (x / width).coerceIn(0f, 1f)
        onSeekRef.value((frac * durationRef.value).toInt())
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures(onTap = { seekAt(it.x, size.width.toFloat()) })
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { seekAt(it.x, size.width.toFloat()) },
                    onDrag = { change, _ ->
                        change.consume()
                        seekAt(change.position.x, size.width.toFloat())
                    },
                )
            },
    ) {
        val w = size.width
        val h = size.height
        val mid = h / 2f

        drawRoundRect(
            color = trough,
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(6f),
        )

        if (waveform == null || waveformBuckets <= 0 || durationMs <= 0) return@Canvas

        val playFrac = (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val playX = playFrac * w

        // Loop region behind the waveform.
        if (loopOn && loopEndMs > loopStartMs) {
            val x0 = loopStartMs.toFloat() / durationMs * w
            val x1 = loopEndMs.toFloat() / durationMs * w
            drawRect(color = loopColor, topLeft = Offset(x0, 0f), size = Size(x1 - x0, h))
        }

        // One vertical min/max line per pixel column, sampled from buckets.
        val cols = w.toInt().coerceAtLeast(1)
        for (px in 0 until cols) {
            val bucket = (px.toLong() * waveformBuckets / cols).toInt()
            val lo = waveform[bucket * 2].coerceIn(-1f, 0f)
            val hi = waveform[bucket * 2 + 1].coerceIn(0f, 1f)
            val yTop = mid - hi * (mid * 0.92f)
            val yBot = mid - lo * (mid * 0.92f)
            drawLine(
                color = if (px < playX) played else unplayed,
                start = Offset(px.toFloat(), yTop),
                end = Offset(px.toFloat(), max(yBot, yTop + 1f)),
                strokeWidth = 1f,
            )
        }

        // Cue marker.
        if (cueMs in 0..durationMs) {
            val cueX = cueMs.toFloat() / durationMs * w
            drawLine(
                color = cueColor,
                start = Offset(cueX, 0f),
                end = Offset(cueX, h),
                strokeWidth = 2f,
            )
        }

        // Playhead.
        drawLine(
            color = playheadColor,
            start = Offset(playX, 0f),
            end = Offset(playX, h),
            strokeWidth = 2.5f,
        )
    }
}
