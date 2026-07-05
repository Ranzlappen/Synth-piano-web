package io.github.ranzlappen.synthpiano.ui.play

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.ui.theme.KeyBlack
import io.github.ranzlappen.synthpiano.ui.theme.KeyWhite

/**
 * Thin minimap bar rendered above a keyboard panel: a very simplified
 * miniature of the panel's full key range with a translucent viewport
 * rectangle marking the currently visible slice.
 *
 * Gestures:
 * - **Drag** pans the keyboard: minimap deltas map to content deltas by
 *   the minimap→content scale and are fed to
 *   [ScrollState.dispatchRawDelta] (synchronous, clamps to bounds).
 * - **Pinch** zooms the panel via [onZoomChange]. The owner (PerformTab)
 *   writes the zoom into the shared per-panel zoom state and persists it
 *   debounced through prefs.setPianoZoom — exactly the same path the
 *   +/- overlay buttons use, so button and pinch zoom never diverge.
 *
 * Pinch deliberately lives here and NOT on the piano keys themselves:
 * n-finger chords are a core feature of the play surface.
 *
 * @param scrollState the same hoisted [ScrollState] the panel's
 * [PianoKeyboard] scrolls with; viewport geometry derives from its
 * value / viewportSize against the zoomed content width.
 * @param zoom current panel zoom (white-key width multiplier).
 * @param onZoomChange invoked with the new clamped zoom during a pinch.
 */
@Composable
fun KeyboardNavigator(
    scrollState: ScrollState,
    zoom: Float,
    onZoomChange: (Float) -> Unit,
    firstMidi: Int,
    whiteKeyCount: Int,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val whiteMidis = remember(firstMidi, whiteKeyCount) {
        buildWhiteMidis(firstMidi, whiteKeyCount)
    }

    // Full keyboard content width in px at the current zoom — must match
    // PianoKeyboard's PIANO_WHITE_KEY_DP * zoom * whiteKeyCount sizing.
    val contentWidthPx = with(density) {
        (PIANO_WHITE_KEY_DP * zoom.coerceIn(ZOOM_MIN, ZOOM_MAX)).toPx()
    } * whiteKeyCount

    // The pointerInput block lives across recompositions; read the live
    // values through rememberUpdatedState so gestures never act on stale
    // zoom / width.
    val currentZoom by rememberUpdatedState(zoom)
    val currentContentWidth by rememberUpdatedState(contentWidthPx)
    val currentOnZoomChange by rememberUpdatedState(onZoomChange)

    val viewportFill = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val viewportBorder = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    val trackColor = KeyWhite.copy(alpha = 0.28f)

    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(KeyBlack.copy(alpha = 0.35f))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, gestureZoom, _ ->
                    val barW = size.width.toFloat()
                    if (gestureZoom != 1f) {
                        val next = (currentZoom * gestureZoom).coerceIn(ZOOM_MIN, ZOOM_MAX)
                        if (next != currentZoom) {
                            currentOnZoomChange(next)
                            // Best effort: keep the viewport center stable as
                            // the content width changes under it. Clamped by
                            // the (not yet re-laid-out) old maxValue, so a
                            // large zoom-in may still drift slightly.
                            val ratio = next / currentZoom
                            val center = scrollState.value + scrollState.viewportSize / 2f
                            scrollState.dispatchRawDelta(center * (ratio - 1f))
                        }
                    }
                    if (pan.x != 0f && barW > 0f && currentContentWidth > 0f) {
                        // minimap px -> content px by the inverse map scale.
                        scrollState.dispatchRawDelta(pan.x * currentContentWidth / barW)
                    }
                }
            },
    ) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val keyW = w / whiteKeyCount

        // Simplified key pattern: light track, one separator line per
        // white key, short dark blocks for black keys.
        drawRect(color = trackColor, size = Size(w, h))
        val sepColor = KeyBlack.copy(alpha = 0.25f)
        for (i in 1 until whiteKeyCount) {
            drawLine(
                color = sepColor,
                start = Offset(i * keyW, 0f),
                end = Offset(i * keyW, h),
                strokeWidth = 1f,
            )
        }
        val blackW = keyW * BlackKeyGeometry.WIDTH_FRACTION
        val blackH = h * 0.55f
        for (i in 0 until whiteKeyCount - 1) {
            if (whiteMidis[i + 1] - whiteMidis[i] == 2) {
                val pc = (whiteMidis[i] + 1) % 12
                val left = (i + BlackKeyGeometry.leftEdgeFraction(pc)) * keyW
                drawRect(
                    color = KeyBlack.copy(alpha = 0.65f),
                    topLeft = Offset(left, 0f),
                    size = Size(blackW, blackH),
                )
            }
        }

        // Viewport rectangle: derived from scroll offset + viewport width
        // against the zoomed content width, scaled into minimap space.
        if (contentWidthPx > 0f) {
            val scale = w / contentWidthPx
            val vpW = if (scrollState.viewportSize > 0) {
                (scrollState.viewportSize * scale).coerceAtMost(w)
            } else {
                w
            }
            val vpX = (scrollState.value * scale).coerceIn(0f, (w - vpW).coerceAtLeast(0f))
            val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            drawRoundRect(
                color = viewportFill,
                topLeft = Offset(vpX, 0f),
                size = Size(vpW, h),
                cornerRadius = corner,
            )
            drawRoundRect(
                color = viewportBorder,
                topLeft = Offset(vpX, 0f),
                size = Size(vpW, h),
                cornerRadius = corner,
                style = Stroke(width = 1.5.dp.toPx()),
            )
        }
    }
}
