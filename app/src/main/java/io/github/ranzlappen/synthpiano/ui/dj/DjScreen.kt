package io.github.ranzlappen.synthpiano.ui.dj

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R
import io.github.ranzlappen.synthpiano.audio.dj.DeckId
import io.github.ranzlappen.synthpiano.audio.dj.DjController
import io.github.ranzlappen.synthpiano.data.PreferencesRepository
import io.github.ranzlappen.synthpiano.ui.components.GlassCard
import io.github.ranzlappen.synthpiano.ui.components.InfoSlider
import io.github.ranzlappen.synthpiano.ui.score.tryTakePersistablePermission
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val MAX_RECENT = 10
private val recentJsonFormat = Json { ignoreUnknownKeys = true; isLenient = true }
private val recentSerializer = ListSerializer(DjTrack.serializer())

/**
 * The DJ tab: a two-deck turntable set backed by the app-scoped
 * [DjController] and its native Oboe engine (`dj_engine.cpp`) — fully
 * separate from the synth engine. Because the controller lives on
 * [io.github.ranzlappen.synthpiano.SynthApp], playback keeps running when
 * the user switches tabs or the device rotates; this screen only renders
 * state and forwards gestures. Decks pause on app background via
 * MainActivity's lifecycle hook, not here.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DjScreen(
    dj: DjController,
    prefs: PreferencesRepository,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    val recentJson by prefs.djRecentJson.collectAsState(initial = null)
    val recent = remember(recentJson) { decodeRecent(recentJson) }

    var sheetOpen by remember { mutableStateOf(false) }
    var pendingDeck by remember { mutableStateOf(DeckId.A) }

    val openLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // Persist read access so the URI survives in recent history.
        tryTakePersistablePermission(ctx, uri)
        dj.load(pendingDeck, uri)
        val st = dj.state(pendingDeck)
        scope.launch {
            persistRecent(prefs, recent, DjTrack(uri.toString(), st.title ?: "Track", st.durationMs))
        }
    }

    // Mirror native playhead state at display rate while the tab is
    // visible — two atomic JNI reads per deck per frame.
    LaunchedEffect(Unit) {
        while (true) {
            withFrameNanos { }
            dj.refreshPositions()
        }
    }

    Row(
        modifier = modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Deck(
            state = dj.deckA,
            onPlayPause = { dj.playPause(DeckId.A) },
            onCue = { dj.cue(DeckId.A) },
            onJogStart = { dj.jogStart(DeckId.A) },
            onJog = { delta, dt -> dj.jog(DeckId.A, delta, dt) },
            onJogEnd = { dj.jogEnd(DeckId.A) },
            onSeek = { dj.seekMs(DeckId.A, it) },
            onPitch = { dj.setPitchPercent(DeckId.A, it) },
            onVolume = { dj.setVolume(DeckId.A, it) },
            onLoad = { pendingDeck = DeckId.A; openLauncher.launch(arrayOf("audio/*")) },
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )

        DjCenterColumn(
            crossfader = dj.crossfader,
            onCrossfader = { dj.crossfader = it },
            master = dj.master,
            onMaster = { dj.master = it },
            onOpenLibrary = { sheetOpen = true },
            modifier = Modifier.width(200.dp).fillMaxHeight(),
        )

        Deck(
            state = dj.deckB,
            onPlayPause = { dj.playPause(DeckId.B) },
            onCue = { dj.cue(DeckId.B) },
            onJogStart = { dj.jogStart(DeckId.B) },
            onJog = { delta, dt -> dj.jog(DeckId.B, delta, dt) },
            onJogEnd = { dj.jogEnd(DeckId.B) },
            onSeek = { dj.seekMs(DeckId.B, it) },
            onPitch = { dj.setPitchPercent(DeckId.B, it) },
            onVolume = { dj.setVolume(DeckId.B, it) },
            onLoad = { pendingDeck = DeckId.B; openLauncher.launch(arrayOf("audio/*")) },
            modifier = Modifier.weight(1f).fillMaxHeight(),
        )
    }

    if (sheetOpen) {
        ModalBottomSheet(onDismissRequest = { sheetOpen = false }) {
            AudioLibraryBrowser(
                recent = recent,
                onPickFile = { deck ->
                    pendingDeck = deck
                    sheetOpen = false
                    openLauncher.launch(arrayOf("audio/*"))
                },
                onSelect = { track, deck ->
                    sheetOpen = false
                    dj.load(deck, Uri.parse(track.uri), track.title)
                    scope.launch { persistRecent(prefs, recent, track) }
                },
            )
        }
    }
}

@Composable
private fun DjCenterColumn(
    crossfader: Float,
    onCrossfader: (Float) -> Unit,
    master: Float,
    onMaster: (Float) -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Button(onClick = onOpenLibrary, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.LibraryMusic, contentDescription = null)
                Text(
                    stringResource(R.string.dj_library),
                    modifier = Modifier.padding(start = 8.dp),
                )
            }

            InfoSlider(
                label = stringResource(R.string.dj_master),
                value = master,
                range = 0f..1f,
                onChange = onMaster,
                valueFormatter = { "${(it * 100).toInt()}%" },
                labelWidth = 56.dp,
            )

            Crossfader(value = crossfader, onValueChange = onCrossfader)
        }
    }
}

private fun decodeRecent(raw: String?): List<DjTrack> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching { recentJsonFormat.decodeFromString(recentSerializer, raw) }
        .getOrDefault(emptyList())
}

private suspend fun persistRecent(
    prefs: PreferencesRepository,
    current: List<DjTrack>,
    track: DjTrack,
) {
    val updated = (listOf(track) + current.filterNot { it.uri == track.uri }).take(MAX_RECENT)
    prefs.setDjRecentJson(recentJsonFormat.encodeToString(recentSerializer, updated))
}
