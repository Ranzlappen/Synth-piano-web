package io.github.ranzlappen.synthpiano.ui.play

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R
import io.github.ranzlappen.synthpiano.audio.SynthController
import io.github.ranzlappen.synthpiano.data.BuiltInPresets
import io.github.ranzlappen.synthpiano.data.PreferencesRepository
import io.github.ranzlappen.synthpiano.data.PresetRepository
import io.github.ranzlappen.synthpiano.ui.components.GlassCard
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.launch

/** Octave-shift clamps for the quick-controls -/+ buttons. */
private const val OCTAVE_MIN = -3
private const val OCTAVE_MAX = 3

/** Cutoff macro slider range (log scale). */
private const val CUTOFF_MIN_HZ = 100f
private const val CUTOFF_MAX_HZ = 18000f

/**
 * Compact, collapsible quick-controls strip for the Perform tab so
 * players can switch preset, shift octave, and sweep filter cutoff
 * without leaving to the Sound tab.
 *
 * - Preset dropdown: built-ins + user presets; selection runs
 *   [PresetRepository.apply], which pushes the whole patch into the
 *   engine and persists it (same path as the Sound tab picker).
 * - Octave -/+: reads/writes [PreferencesRepository.octave]; PerformTab
 *   transposes touch note-ons by 12 * octave.
 * - Cutoff macro: log-scale 100 Hz..18 kHz sweep of the low-pass filter,
 *   preserving the current resonance from [SynthController.filter].
 *
 * The chevron collapses the strip to a thin handle so it costs almost no
 * keyboard height when unwanted; the collapsed flag survives
 * configuration changes via rememberSaveable.
 */
@Composable
fun QuickControlsStrip(
    synth: SynthController,
    prefs: PreferencesRepository,
    presets: PresetRepository,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var collapsed by rememberSaveable { mutableStateOf(false) }

    val userPresets by presets.userPresets.collectAsState(initial = emptyList())
    val presetName by prefs.lastPresetName.collectAsState(initial = null)
    val octave by prefs.octave.collectAsState(initial = 0)
    val filter by synth.filter.collectAsState()

    GlassCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
        cornerRadius = 12.dp,
    ) {
        if (collapsed) {
            // Thin handle: just the expand chevron, centered.
            Row(
                modifier = Modifier.fillMaxWidth().height(18.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { collapsed = false },
                    modifier = Modifier.size(18.dp),
                ) {
                    Icon(
                        Icons.Filled.ExpandMore,
                        contentDescription = stringResource(R.string.perform_quick_expand),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().height(40.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Preset dropdown.
                var menuOpen by remember { mutableStateOf(false) }
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .widthIn(max = 160.dp),
                    ) {
                        TextButton(onClick = { menuOpen = true }) {
                            Text(
                                text = presetName ?: stringResource(R.string.perform_quick_preset),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 110.dp),
                            )
                            Icon(
                                Icons.Filled.ArrowDropDown,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        (BuiltInPresets.all + userPresets).forEach { preset ->
                            DropdownMenuItem(
                                text = { Text(preset.name) },
                                onClick = {
                                    menuOpen = false
                                    // apply() pushes everything into the
                                    // engine and persists the selection.
                                    scope.launch { presets.apply(synth, preset) }
                                },
                            )
                        }
                    }
                }

                // Octave shift -/+ with current offset readout.
                IconButton(
                    onClick = {
                        scope.launch { prefs.setOctave((octave - 1).coerceAtLeast(OCTAVE_MIN)) }
                    },
                    enabled = octave > OCTAVE_MIN,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.Remove,
                        contentDescription = stringResource(R.string.perform_quick_octave_down),
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = "OCT " + (if (octave > 0) "+$octave" else "$octave"),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(
                    onClick = {
                        scope.launch { prefs.setOctave((octave + 1).coerceAtMost(OCTAVE_MAX)) }
                    },
                    enabled = octave < OCTAVE_MAX,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.Add,
                        contentDescription = stringResource(R.string.perform_quick_octave_up),
                        modifier = Modifier.size(16.dp),
                    )
                }

                // Filter cutoff macro (log scale 100 Hz .. 18 kHz).
                Text(
                    text = stringResource(R.string.perform_quick_cutoff),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val logRange = ln(CUTOFF_MAX_HZ / CUTOFF_MIN_HZ)
                val t = (ln(filter.cutoffHz.coerceIn(CUTOFF_MIN_HZ, CUTOFF_MAX_HZ) / CUTOFF_MIN_HZ) /
                    logRange).coerceIn(0f, 1f)
                Slider(
                    value = t,
                    onValueChange = { nt ->
                        val hz = CUTOFF_MIN_HZ * exp(nt.coerceIn(0f, 1f) * logRange)
                        synth.setFilter(hz, filter.resonance)
                    },
                    modifier = Modifier.weight(1f),
                )

                // Collapse chevron.
                IconButton(
                    onClick = { collapsed = true },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Filled.ExpandLess,
                        contentDescription = stringResource(R.string.perform_quick_collapse),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}
