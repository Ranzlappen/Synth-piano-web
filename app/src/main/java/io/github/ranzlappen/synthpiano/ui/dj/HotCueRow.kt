package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R

/**
 * Hot-cue pads, CDJ semantics: tap an empty pad to store the current
 * position (pad lights up with its timestamp), tap a lit pad to jump
 * there, long-press to clear. State lives on the deck
 * ([io.github.ranzlappen.synthpiano.audio.dj.DjDeckUiState.hotCues]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HotCueRow(
    hotCues: List<Int?>,
    enabled: Boolean,
    onHotCue: (slot: Int) -> Unit,
    onClearHotCue: (slot: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        hotCues.forEachIndexed { slot, cueMs ->
            val set = cueMs != null
            val bg = when {
                !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                set -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val fg = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                set -> MaterialTheme.colorScheme.secondary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val description = stringResource(R.string.dj_hot_cue, slot + 1)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(bg)
                    .combinedClickable(
                        enabled = enabled,
                        onClick = { onHotCue(slot) },
                        onLongClick = { onClearHotCue(slot) },
                    )
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (cueMs != null) formatTime(cueMs) else "${slot + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    color = fg,
                )
            }
        }
    }
}
