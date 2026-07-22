package io.github.ranzlappen.synthpiano.ui.dj

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R
import io.github.ranzlappen.synthpiano.audio.dj.DjDeckUiState
import io.github.ranzlappen.synthpiano.ui.components.GlassCard

/**
 * One turntable deck: track info, waveform overview (tap/drag to seek),
 * jog wheel flanked by the pitch fader and volume fader + VU, 3-band EQ,
 * loop row, and transport (CUE + play/pause + VINYL/pitch-range chips).
 * Stateless — all state lives in [state] (a [DjDeckUiState]) and mutations
 * route through the callbacks, which [DjScreen] wires to the app-scoped
 * [io.github.ranzlappen.synthpiano.audio.dj.DjController].
 */
@Composable
fun Deck(
    state: DjDeckUiState,
    onPlayPause: () -> Unit,
    onCue: () -> Unit,
    onJogStart: () -> Unit,
    onJog: (deltaRadians: Float, dtSeconds: Float) -> Unit,
    onJogEnd: () -> Unit,
    onSeek: (ms: Int) -> Unit,
    onPitch: (Float) -> Unit,
    onVolume: (Float) -> Unit,
    onEq: (lowDb: Float, midDb: Float, highDb: Float) -> Unit,
    onFilter: (Float) -> Unit,
    onHotCue: (slot: Int) -> Unit,
    onClearHotCue: (slot: Int) -> Unit,
    onLoopIn: () -> Unit,
    onLoopOut: () -> Unit,
    onLoopExit: () -> Unit,
    onCyclePitchRange: () -> Unit,
    onLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TrackInfoBar(
                    title = state.error?.let { stringResource(R.string.dj_load_failed, it) }
                        ?: state.title,
                    durationMs = state.durationMs,
                    bpm = state.bpm,
                    pitchPercent = state.pitchPercent,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onLoad) {
                    Icon(
                        Icons.Filled.FolderOpen,
                        contentDescription = stringResource(R.string.dj_load),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            state.loadProgress?.let { progress ->
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            WaveformStrip(
                waveform = state.waveform,
                waveformBuckets = state.waveformBuckets,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                cueMs = state.cueMs,
                loopStartMs = state.loopStartMs,
                loopEndMs = state.loopEndMs,
                loopOn = state.loopOn,
                enabled = state.isPrepared,
                onSeek = onSeek,
                modifier = Modifier.fillMaxWidth().height(40.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    formatTime(state.positionMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "-" + formatTime((state.durationMs - state.positionMs).coerceAtLeast(0)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VerticalFader(
                    value = state.pitchPercent,
                    valueRange = -state.pitchRange.percent..state.pitchRange.percent,
                    onValueChange = onPitch,
                    label = stringResource(R.string.dj_pitch),
                    valueText = formatPitch(state.pitchPercent),
                    modifier = Modifier.fillMaxHeight(),
                    detentAt = 0f,
                    accent = pitchColor(state.pitchPercent),
                )

                Column(
                    modifier = Modifier.weight(1f).fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    JogWheel(
                        positionMs = state.positionMs,
                        isPlaying = state.isPlaying,
                        onJogStart = onJogStart,
                        onJog = onJog,
                        onJogEnd = onJogEnd,
                        modifier = Modifier.weight(1f).padding(2.dp),
                    )

                    EqKnobs(
                        lowDb = state.eqLowDb,
                        midDb = state.eqMidDb,
                        highDb = state.eqHighDb,
                        filter = state.filter,
                        onEq = onEq,
                        onFilter = onFilter,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    HotCueRow(
                        hotCues = state.hotCues,
                        enabled = state.isPrepared,
                        onHotCue = onHotCue,
                        onClearHotCue = onClearHotCue,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    LoopControls(
                        loopOn = state.loopOn,
                        enabled = state.isPrepared,
                        onLoopIn = onLoopIn,
                        onLoopOut = onLoopOut,
                        onLoopExit = onLoopExit,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // Transport: CUE + play/pause share the row via weight so
                    // they always fit the (narrow) deck column without clipping.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CueButton(
                            onCue = onCue,
                            enabled = state.isPrepared,
                            modifier = Modifier.weight(1f).height(56.dp),
                        )
                        FilledIconButton(
                            onClick = onPlayPause,
                            enabled = state.isPrepared,
                            shape = CircleShape,
                            // Always render in bright primary so the control is
                            // unmistakable — even disabled (no track loaded) it
                            // stays at 0.6 alpha rather than vanishing into the
                            // dark deck card.
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                disabledContainerColor =
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                                disabledContentColor =
                                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f),
                            ),
                            modifier = Modifier.weight(1f).height(56.dp),
                        ) {
                            Icon(
                                if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = stringResource(
                                    if (state.isPlaying) R.string.dj_pause else R.string.dj_play,
                                ),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            // Mode badge: this deck is a vinyl-style transport
                            // (pitch fader changes speed AND pitch; no keylock).
                            Text(
                                stringResource(R.string.dj_vinyl),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable(onClick = onCyclePitchRange)
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    "±${state.pitchRange.percent.toInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxHeight(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    VerticalFader(
                        value = state.volume,
                        valueRange = 0f..1f,
                        onValueChange = onVolume,
                        label = stringResource(R.string.dj_volume),
                        valueText = "${(state.volume * 100).toInt()}%",
                        modifier = Modifier.weight(1f),
                    )
                    VuBar(
                        level = state.peakLevel,
                        modifier = Modifier.width(8.dp).height(48.dp),
                    )
                }
            }
        }
    }
}

/**
 * Cue control (standard CDJ-style, single tap): while paused it sets the cue
 * point at the current position; while playing it jumps back to the cue point
 * and pauses. The play/pause + jog wheel make the result visible either way.
 */
@Composable
private fun CueButton(onCue: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    val alpha = if (enabled) 1f else 0.5f
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.tertiary.copy(alpha = if (enabled) 0.25f else 0.12f))
            .clickable(enabled = enabled, onClick = onCue),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.dj_cue),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.tertiary.copy(alpha = alpha),
            textAlign = TextAlign.Center,
        )
    }
}

private fun formatPitch(percent: Float): String {
    val sign = if (percent >= 0f) "+" else ""
    return "$sign%.1f%%".format(percent)
}

/** Highlight the pitch fader when it deviates from the 0% center detent. */
@Composable
private fun pitchColor(percent: Float): Color =
    if (kotlin.math.abs(percent) < 0.1f) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.tertiary
    }
