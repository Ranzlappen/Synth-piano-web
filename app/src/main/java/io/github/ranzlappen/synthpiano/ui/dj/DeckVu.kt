package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color

/**
 * Minimal peak meter bar fed by a pre-decayed level (the controller applies
 * meter ballistics in refreshPositions, so this is a pure renderer).
 * Vertical for the deck strips, horizontal for the master.
 */
@Composable
fun VuBar(
    level: Float,
    modifier: Modifier = Modifier,
    vertical: Boolean = true,
) {
    Canvas(modifier = modifier) {
        val v = level.coerceIn(0f, 1f)
        val radius = CornerRadius(size.minDimension / 2f)
        drawRoundRect(color = Color.Black.copy(alpha = 0.45f), cornerRadius = radius)
        if (v <= 0f) return@Canvas
        val color = when {
            v < 0.7f -> Color(0xFF8AE08A)
            v < 0.9f -> Color(0xFFFFC872)
            else -> Color(0xFFFF7A7A)
        }
        if (vertical) {
            val barH = size.height * v
            drawRoundRect(
                color = color,
                topLeft = Offset(0f, size.height - barH),
                size = Size(size.width, barH),
                cornerRadius = radius,
            )
        } else {
            drawRoundRect(
                color = color,
                size = Size(size.width * v, size.height),
                cornerRadius = radius,
            )
        }
    }
}
