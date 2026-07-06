package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R
import kotlin.math.cos
import kotlin.math.sin

/** DJ EQ gain range in dB: full kill low end, modest boost high end. */
const val EQ_MIN_DB = -26f
const val EQ_MAX_DB = 6f

/**
 * Per-deck 3-band EQ as a row of rotary knobs (LOW / MID / HI). Vertical
 * drag adjusts gain, double-tap resets a band to 0 dB — the standard DJ
 * mixer interaction.
 */
@Composable
fun EqKnobs(
    lowDb: Float,
    midDb: Float,
    highDb: Float,
    onEq: (lowDb: Float, midDb: Float, highDb: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EqKnob(stringResource(R.string.dj_eq_low), lowDb) { onEq(it, midDb, highDb) }
        EqKnob(stringResource(R.string.dj_eq_mid), midDb) { onEq(lowDb, it, highDb) }
        EqKnob(stringResource(R.string.dj_eq_high), highDb) { onEq(lowDb, midDb, it) }
    }
}

@Composable
private fun EqKnob(
    label: String,
    valueDb: Float,
    onChange: (Float) -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    val neutral = MaterialTheme.colorScheme.onSurfaceVariant
    val track = Color.White.copy(alpha = 0.18f)
    val active = if (valueDb == 0f) neutral else accent

    val valueRef = rememberUpdatedState(valueDb)
    val onChangeRef = rememberUpdatedState(onChange)

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Canvas(
            modifier = Modifier
                .size(40.dp)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onChangeRef.value(0f) })
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        // 100 px of vertical travel spans ~half the range.
                        val next = (valueRef.value - drag.y * 0.16f)
                            .coerceIn(EQ_MIN_DB, EQ_MAX_DB)
                        onChangeRef.value(next)
                    }
                },
        ) {
            val r = size.minDimension / 2f
            val c = Offset(size.width / 2f, size.height / 2f)
            // 270° sweep, gap at the bottom (standard knob orientation).
            val startDeg = 135f
            val sweep = 270f
            drawArc(
                color = track,
                startAngle = startDeg,
                sweepAngle = sweep,
                useCenter = false,
                style = Stroke(width = 4f),
            )
            val frac = (valueRef.value - EQ_MIN_DB) / (EQ_MAX_DB - EQ_MIN_DB)
            drawArc(
                color = active,
                startAngle = startDeg,
                sweepAngle = sweep * frac,
                useCenter = false,
                style = Stroke(width = 4f),
            )
            val angleRad = Math.toRadians((startDeg + sweep * frac).toDouble()).toFloat()
            drawLine(
                color = active,
                start = c,
                end = Offset(c.x + r * 0.62f * cos(angleRad), c.y + r * 0.62f * sin(angleRad)),
                strokeWidth = 4f,
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = neutral,
        )
    }
}
