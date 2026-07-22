package io.github.ranzlappen.synthpiano.ui.components

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.ranzlappen.synthpiano.R
import io.github.ranzlappen.synthpiano.SynthApp
import io.github.ranzlappen.synthpiano.audio.RecordingExporter
import io.github.ranzlappen.synthpiano.audio.WavRecorder
import io.github.ranzlappen.synthpiano.audio.dj.DeckId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lists every WAV recording under [WavRecorder.recordingsDir], with
 * inline play-on-DJ-deck, rename, export, share, and delete actions.
 * Refreshes whenever [refreshTick] changes (callers bump it after a
 * recording stops).
 *
 * "Play on deck" loads the WAV into one of the DJ engine's decks — the
 * app's only in-app playback path, deliberately reusing the native deck
 * pipeline instead of adding a separate player.
 *
 * Each row reads the WAV header to compute duration in mm:ss; if parsing
 * fails the row falls back to the file size in KB.
 */
@Composable
fun RecordingsList(
    recorder: WavRecorder,
    refreshTick: Int,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<RecordingEntry>>(emptyList()) }
    var renameTarget by remember { mutableStateOf<RecordingEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<RecordingEntry?>(null) }

    LaunchedEffect(refreshTick) {
        entries = scanRecordings(ctx)
    }

    val onExport: (RecordingEntry) -> Unit = remember(ctx, recorder) {
        { entry ->
            if (RecordingExporter.isMediaStoreSupported) {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        RecordingExporter.exportWavAndMidi(ctx, entry.path)
                    }
                    val msg = if (result.isSuccess) {
                        ctx.getString(R.string.recording_exported, result.exported.size)
                    } else {
                        ctx.getString(R.string.recording_export_failed)
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            } else {
                // Pre-Q: MediaStore.Downloads doesn't exist. Fall back to the
                // share sheet, which on every Android version offers "Save to
                // Files" as one of the targets.
                recorder.shareFiles(ctx, entry.path.withMidiSidecar())
            }
        }
    }

    val onSendToDeck: (RecordingEntry, DeckId) -> Unit = remember(ctx) {
        { entry, deck ->
            SynthApp.get().dj.load(deck, Uri.fromFile(File(entry.path)), entry.displayName)
            Toast.makeText(
                ctx,
                ctx.getString(R.string.recording_sent_to_deck, deck.name),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    renameTarget?.let { target ->
        RenameRecordingDialog(
            entry = target,
            onDismiss = { renameTarget = null },
            onRenamed = {
                renameTarget = null
                entries = scanRecordings(ctx)
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.recording_delete_title)) },
            text = { Text(stringResource(R.string.recording_delete_confirm, target.displayName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        target.path.withMidiSidecar().forEach { runCatching { File(it).delete() } }
                        entries = entries.filterNot { it.path == target.path }
                        deleteTarget = null
                    },
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (entries.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.recordings_empty),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(items = entries, key = { it.path }) { entry ->
            RecordingRow(
                entry = entry,
                onSendToDeck = { deck -> onSendToDeck(entry, deck) },
                onRename = { renameTarget = entry },
                onShare = { recorder.shareFiles(ctx, entry.path.withMidiSidecar()) },
                onExport = { onExport(entry) },
                onDelete = { deleteTarget = entry },
            )
        }
    }
}

@Composable
private fun RecordingRow(
    entry: RecordingEntry,
    onSendToDeck: (DeckId) -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    var deckMenuOpen by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Icon(
            Icons.Filled.MusicNote,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f).padding(start = 6.dp)) {
            Text(
                entry.displayName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                entry.subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(onClick = { deckMenuOpen = true }) {
                Icon(
                    Icons.Filled.Album,
                    contentDescription = stringResource(R.string.recording_play_on_deck),
                    tint = MaterialTheme.colorScheme.tertiary,
                )
            }
            DropdownMenu(expanded = deckMenuOpen, onDismissRequest = { deckMenuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.recording_deck_a)) },
                    onClick = {
                        deckMenuOpen = false
                        onSendToDeck(DeckId.A)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.recording_deck_b)) },
                    onClick = {
                        deckMenuOpen = false
                        onSendToDeck(DeckId.B)
                    },
                )
            }
        }
        IconButton(onClick = onRename) {
            Icon(
                Icons.Filled.Edit,
                contentDescription = stringResource(R.string.action_rename),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = onExport) {
            Icon(
                Icons.Filled.FileDownload,
                contentDescription = stringResource(R.string.action_export),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = onShare) {
            Icon(
                Icons.Filled.IosShare,
                contentDescription = stringResource(R.string.action_share),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(R.string.action_delete),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun RenameRecordingDialog(
    entry: RecordingEntry,
    onDismiss: () -> Unit,
    onRenamed: () -> Unit,
) {
    val ctx = LocalContext.current
    var name by remember(entry.path) { mutableStateOf(entry.displayName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recording_rename_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.sound_preset_name_label)) },
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (renameRecording(entry.path, name)) {
                        onRenamed()
                    } else {
                        Toast.makeText(
                            ctx,
                            ctx.getString(R.string.recording_rename_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

/** The WAV path plus its `.mid` sidecar, when one exists on disk. */
private fun String.withMidiSidecar(): List<String> {
    val midi = removeSuffix(".wav") + ".mid"
    return listOf(this) + listOfNotNull(File(midi).takeIf { it.exists() }?.absolutePath)
}

/**
 * Rename the WAV and its `.mid` sidecar in place. Rejects blank names,
 * path separators, and collisions with an existing recording.
 */
private fun renameRecording(path: String, newName: String): Boolean {
    val safe = newName.trim()
    if (safe.isEmpty() || safe.contains('/') || safe.contains('\\')) return false
    val src = File(path)
    val dir = src.parentFile ?: return false
    val dst = File(dir, "$safe.wav")
    if (dst.exists() && dst.absolutePath != src.absolutePath) return false
    if (!runCatching { src.renameTo(dst) }.getOrDefault(false)) return false
    val midi = File(path.removeSuffix(".wav") + ".mid")
    if (midi.exists()) {
        runCatching { midi.renameTo(File(dir, "$safe.mid")) }
    }
    return true
}

private data class RecordingEntry(
    val path: String,
    val displayName: String,
    val subtitle: String,
)

private fun scanRecordings(ctx: Context): List<RecordingEntry> {
    val dir = WavRecorder.recordingsDir(ctx)
    if (!dir.exists()) return emptyList()
    val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return emptyList()
    return files
        .sortedByDescending { it.lastModified() }
        .map { file ->
            val durationStr = readWavDuration(file)
            val sizeKb = (file.length() / 1024L).coerceAtLeast(1L)
            val timestampLabel = parseTimestamp(file.name)
                ?: SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(file.lastModified()))
            val subtitle = "$timestampLabel  •  ${durationStr ?: "${sizeKb} KB"}"
            RecordingEntry(
                path = file.absolutePath,
                displayName = file.name.removeSuffix(".wav"),
                subtitle = subtitle,
            )
        }
}

private fun readWavDuration(file: File): String? = runCatching {
    RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 44) return@use null
        // "RIFF" header check
        val header = ByteArray(4)
        raf.read(header)
        if (String(header) != "RIFF") return@use null
        // Sample rate is at byte offset 24; 4-byte little-endian.
        raf.seek(24)
        val srBytes = ByteArray(4).also { raf.read(it) }
        val sampleRate = (srBytes[0].toInt() and 0xFF) or
            ((srBytes[1].toInt() and 0xFF) shl 8) or
            ((srBytes[2].toInt() and 0xFF) shl 16) or
            ((srBytes[3].toInt() and 0xFF) shl 24)
        if (sampleRate <= 0) return@use null
        // Stereo 16-bit PCM = 4 bytes/frame.
        val dataBytes = (raf.length() - 44L).coerceAtLeast(0L)
        val seconds = dataBytes / (4L * sampleRate)
        val m = seconds / 60
        val s = seconds % 60
        "%d:%02d".format(m, s)
    }
}.getOrNull()

private fun parseTimestamp(fileName: String): String? {
    val match = Regex("synth_(\\d{8})_(\\d{6})\\.wav").matchEntire(fileName) ?: return null
    val (date, time) = match.destructured
    val parser = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
    val display = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    val parsed = runCatching { parser.parse(date + time) }.getOrNull() ?: return null
    return display.format(parsed)
}
