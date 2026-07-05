package io.github.ranzlappen.synthpiano.ui.play

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.audio.NoteSource
import io.github.ranzlappen.synthpiano.audio.SynthController
import io.github.ranzlappen.synthpiano.data.BuiltInLayouts
import io.github.ranzlappen.synthpiano.data.ChordInversion
import io.github.ranzlappen.synthpiano.data.ChordQuality
import io.github.ranzlappen.synthpiano.data.PreferencesRepository
import io.github.ranzlappen.synthpiano.data.PresetRepository
import io.github.ranzlappen.synthpiano.data.applyInversion
import io.github.ranzlappen.synthpiano.data.buildChordIntervals
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The PERFORM tab: the workstation's primary play surface. Every visible
 * container — keyboard panels, the chord-modifier strip — is positioned
 * by the active [io.github.ranzlappen.synthpiano.data.KeyboardLayout],
 * editable from Settings → Keyboard Layout. A collapsible
 * [QuickControlsStrip] above the layout exposes preset / octave / cutoff
 * without a detour to the Sound tab.
 */
@OptIn(FlowPreview::class)
@Composable
fun PerformTab(
    synth: SynthController,
    prefs: PreferencesRepository,
    presets: PresetRepository,
    keyboardScrollStates: SnapshotStateMap<String, ScrollState>,
    modifierScrollStates: SnapshotStateMap<String, ScrollState>,
    keyboardZoomStates: SnapshotStateMap<String, Float>,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    val heldBySource by synth.heldBySource.collectAsState()
    val sticky by prefs.chordModSticky.collectAsState(initial = emptySet())
    val stickyInv by prefs.chordInvSticky.collectAsState(initial = ChordInversion.NONE)
    val keyboardLayout by prefs.keyboardLayout.collectAsState(initial = BuiltInLayouts.DEFAULT)
    val octave by prefs.octave.collectAsState(initial = 0)

    // One ScrollState per keyboard / modifier panel keyed by the panel's
    // stable UUID. Each state is seeded once from DataStore and writes back
    // its own debounced position so panels never share scroll. The maps
    // are hoisted to SynthAppRoot so they survive tab switches in-process;
    // re-entry doesn't have to round-trip DataStore.

    LaunchedEffect(keyboardLayout) {
        val keyboardIds = keyboardLayout.panels.map { it.id }.toSet()
        val modifierIds = keyboardLayout.modifiers.map { it.id }.toSet()
        keyboardScrollStates.keys.retainAll(keyboardIds)
        modifierScrollStates.keys.retainAll(modifierIds)
        keyboardZoomStates.keys.retainAll(keyboardIds)
        for (id in keyboardIds) {
            if (id !in keyboardScrollStates) {
                val seed = prefs.pianoScrollX(id).first().coerceAtLeast(0)
                keyboardScrollStates[id] = ScrollState(seed)
            }
            if (id !in keyboardZoomStates) {
                keyboardZoomStates[id] = prefs.pianoZoomFor(id).first().coerceIn(ZOOM_MIN, ZOOM_MAX)
            }
        }
        for (id in modifierIds) {
            if (id !in modifierScrollStates) {
                val seed = prefs.modifierScrollY(id).first().coerceAtLeast(0)
                modifierScrollStates[id] = ScrollState(seed)
            }
        }
        prefs.pruneScrollKeys(keepKeyboardIds = keyboardIds, keepPadIds = modifierIds)
    }

    // Persist each panel's scroll position independently. Re-launches on
    // layout change because the state map's identity changes when entries
    // are added or removed.
    val keyboardStatesSnapshot = keyboardScrollStates.toMap()
    keyboardStatesSnapshot.forEach { (id, state) ->
        LaunchedEffect(id, state) {
            snapshotFlow { state.value }
                .drop(1)
                .distinctUntilChanged()
                .debounce(200)
                .collect { px -> prefs.setPianoScrollX(id, px) }
        }
    }
    val modifierStatesSnapshot = modifierScrollStates.toMap()
    modifierStatesSnapshot.forEach { (id, state) ->
        LaunchedEffect(id, state) {
            snapshotFlow { state.value }
                .drop(1)
                .distinctUntilChanged()
                .debounce(200)
                .collect { px -> prefs.setModifierScrollY(id, px) }
        }
    }

    // Persist each panel's zoom debounced, mirroring the scroll pattern
    // above. Both the +/- buttons and the navigator's pinch write into
    // keyboardZoomStates; this single collector is the only persistence
    // path, so pinch streams can't spam DataStore.
    keyboardStatesSnapshot.keys.forEach { id ->
        LaunchedEffect(id) {
            snapshotFlow { keyboardZoomStates[id] }
                .drop(1)
                .filterNotNull()
                .distinctUntilChanged()
                .debounce(200)
                .collect { z -> prefs.setPianoZoom(id, z) }
        }
    }

    // Stable per-id lookups passed down to KeyboardLayoutHost/PerformModifierStrip.
    // Reads via `[id]` are reactive to map mutations, so when LaunchedEffect
    // inserts the seeded ScrollState, the children recompose and pick it
    // up. The transient ScrollState(0) fallback is *not* written into the
    // map — that would block the seeded state from being inserted by the
    // `if (id !in keyboardScrollStates)` guard above.
    val pianoScrollFor: (String) -> ScrollState = { id ->
        keyboardScrollStates[id] ?: ScrollState(0)
    }
    val modifierScrollFor: (String) -> ScrollState = { id ->
        modifierScrollStates[id] ?: ScrollState(0)
    }
    val zoomFor: (String) -> Float = { id ->
        keyboardZoomStates[id] ?: 1.0f
    }
    // Single write path for zoom (buttons + navigator pinch); persistence
    // happens in the debounced collector above.
    val onZoomChange: (String, Float) -> Unit = { id, z ->
        val next = z.coerceIn(ZOOM_MIN, ZOOM_MAX)
        if (keyboardZoomStates[id] != next) keyboardZoomStates[id] = next
    }
    val onZoomIn: (String) -> Unit = { id -> onZoomChange(id, zoomFor(id) + 0.1f) }
    val onZoomOut: (String) -> Unit = { id -> onZoomChange(id, zoomFor(id) - 0.1f) }

    // Held (momentary) modifiers live only in memory; releasing the
    // SHIFT button or app exit clears them.
    var held by remember { mutableStateOf<Set<ChordQuality>>(emptySet()) }
    var heldInv by remember { mutableStateOf(ChordInversion.NONE) }

    // Map: touched piano-key MIDI -> notes currently sounding for that key.
    // Snapshots the chord at note-on so that toggling sticky modifiers or
    // the octave shift mid-press doesn't re-voice the live chord; releasing
    // the same key lets us turn off the exact notes we started.
    val activeChordsByRoot = remember { mutableStateMapOf<Int, List<Int>>() }

    val onPianoNoteOn: (Int, Float) -> Unit = { touchedMidi, velocity ->
        // Quick-controls octave shift transposes touch input only; MIDI /
        // score / HW-keyboard notes pass through PerformTab untouched.
        val rootMidi = (touchedMidi + octave * 12).coerceIn(0, 127)
        val effectiveInv = if (heldInv != ChordInversion.NONE) heldInv else stickyInv
        val intervals = applyInversion(buildChordIntervals(sticky union held), effectiveInv)
        val notes = intervals
            .map { (rootMidi + it).coerceIn(0, 127) }
            .distinct()
        activeChordsByRoot[touchedMidi] = notes
        notes.forEach { synth.noteOn(it, velocity, NoteSource.TOUCH) }
    }
    val onPianoNoteOff: (Int) -> Unit = { touchedMidi ->
        (activeChordsByRoot.remove(touchedMidi)
            ?: listOf((touchedMidi + octave * 12).coerceIn(0, 127)))
            .forEach { synth.noteOff(it) }
    }

    Column(modifier = modifier.fillMaxSize()) {
        QuickControlsStrip(
            synth = synth,
            prefs = prefs,
            presets = presets,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
        )
        KeyboardLayoutHost(
            layout = keyboardLayout,
            heldBySource = heldBySource,
            zoomFor = zoomFor,
            onZoomIn = onZoomIn,
            onZoomOut = onZoomOut,
            onZoomChange = onZoomChange,
            onNoteOn = onPianoNoteOn,
            onNoteOff = onPianoNoteOff,
            pianoScrollFor = pianoScrollFor,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            modifierContent = { modPanel ->
                PerformModifierStrip(
                    qualities = modPanel.qualities,
                    inversions = modPanel.inversions,
                    sticky = sticky,
                    stickyInv = stickyInv,
                    held = held,
                    heldInv = heldInv,
                    showLock = modPanel.showLock,
                    showShift = modPanel.showShift,
                    verticalScrollState = modifierScrollFor(modPanel.id),
                    onStickyToggle = { q ->
                        val next = if (q in sticky) sticky - q else sticky + q
                        scope.launch { prefs.setChordModSticky(next) }
                    },
                    onStickyInvToggle = { inv ->
                        val next = if (inv == stickyInv) ChordInversion.NONE else inv
                        scope.launch { prefs.setChordInvSticky(next) }
                    },
                    onShiftPress = { q -> held = held + q },
                    onShiftRelease = { q -> held = held - q },
                    onShiftInvPress = { inv -> heldInv = inv },
                    onShiftInvRelease = { inv -> if (heldInv == inv) heldInv = ChordInversion.NONE },
                )
            },
        )
    }
}
