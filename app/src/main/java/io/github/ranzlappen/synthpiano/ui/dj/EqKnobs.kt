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
 * Per-deck mixer knobs: 3-band EQ (LOW / MID / HI) plus the one-knob DJ
 * filter (FILT: left = low-pass, right = high-pass, center = off).
 * Vertical drag adjusts, double-tap resets to neutral — the standard DJ
 * mixer interaction.
 */
@Composable
fun EqKnobs(
    lowDb: Float,
    midDb: Float,
    highDb: Float,
    filter: Float,
    onEq: (lowDb: Float, midDb: Float, highDb: Float) -> Unit,
    onFilter: (Float) -> Unit,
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
        RotaryKnob(
            label = stringResource(R.string.dj_filter),
            value = filter,
            min = -1f,
            max = 1f,
            // Match the engine's bypass dead zone so "off" reads as neutral.
            neutral = filter > -0.03f && filter < 0.03f,
            dragScale = 0.012f,
            accent = MaterialTheme.colorScheme.tertiary,
            onChange = onFilter,
        )
    }
}

@Composable
private fun EqKnob(
    label: String,
    valueDb: Float,
    onChange: (Float) -> Unit,
) {
    RotaryKnob(
        label = label,
        value = valueDb,
        min = EQ_MIN_DB,
        max = EQ_MAX_DB,
        neutral = valueDb == 0f,
        dragScale = 0.16f,
        accent = MaterialTheme.colorScheme.primary,
        onChange = onChange,
    )
}

@Composable
private fun RotaryKnob(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    neutral: Boolean,
    dragScale: Float,
    accent: Color,
    onChange: (Float) -> Unit,
) {
    val neutralColor = MaterialTheme.colorScheme.onSurfaceVariant
    val track = Color.White.copy(alpha = 0.18f)
    val active = if (neutral) neutralColor else accent

    val valueRef = rememberUpdatedState(value)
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
                        // dragScale converts px of vertical travel to value.
                        val next = (valueRef.value - drag.y * dragScale)
                            .coerceIn(min, max)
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
            val frac = (valueRef.value - min) / (max - min)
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
            color = neutralColor,
        )
    }
}
