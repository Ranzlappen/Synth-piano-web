package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R

/**
 * Manual loop row: IN sets the loop start at the playhead, OUT closes and
 * arms it, EXIT releases. The active loop lights the OUT chip and shades
 * the region on the WaveformStrip.
 */
@Composable
fun LoopControls(
    loopOn: Boolean,
    enabled: Boolean,
    onLoopIn: () -> Unit,
    onLoopOut: () -> Unit,
    onLoopExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LoopChip(
            text = stringResource(R.string.dj_loop_in),
            active = false,
            enabled = enabled,
            onClick = onLoopIn,
            modifier = Modifier.weight(1f),
        )
        LoopChip(
            text = stringResource(R.string.dj_loop_out),
            active = loopOn,
            enabled = enabled,
            onClick = onLoopOut,
            modifier = Modifier.weight(1f),
        )
        LoopChip(
            text = stringResource(R.string.dj_loop_exit),
            active = false,
            enabled = enabled && loopOn,
            onClick = onLoopExit,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun LoopChip(
    text: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val container = when {
        active -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (enabled) 0.8f else 0.4f)
    }
    val content = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f)
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(container)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
        )
    }
}
