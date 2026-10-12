package it.michele.diapason.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.ShareChoice
import it.michele.diapason.library.Song
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.shareFile
import it.michele.diapason.ui.voice.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Choose what to send to a friend with this song: which takes, the lyrics and chords, the base,
 * loops and notes. The package then goes through Android's share sheet (WhatsApp, Telegram…).
 */
@Composable
internal fun ShareSongDialog(vm: LibraryViewModel, song: Song, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val library by vm.library.collectAsStateWithLifecycle()
    val savedName by vm.shareName.collectAsStateWithLifecycle()
    val sharing by vm.sharing.collectAsStateWithLifecycle()
    val documents = remember(library, song) { library.documentsFor(song) }
    val takes = remember(song) { song.takes.sortedBy { it.createdAt } }

    var name by remember(savedName) { mutableStateOf(savedName) }
    var chosen by remember(song.id) { mutableStateOf(takes.map { it.id }.toSet()) }
    var withDocuments by remember { mutableStateOf(true) }
    var withBase by remember { mutableStateOf(true) }
    var withStems by remember { mutableStateOf(false) }
    var withLoops by remember { mutableStateOf(true) }

    // File sizes, to say how big the package is.
    val sizes by produceState<Map<String, Long>?>(null, song, documents) {
        value = withContext(Dispatchers.IO) {
            buildMap {
                put("base", vm.repository.songFile(song).length())
                put("stems", vm.repository.stemsFile(song)?.length() ?: 0L)
                put("docs", documents.sumOf { vm.repository.documentFile(it).length() })
                takes.forEach { put(it.id, vm.repository.takeFile(it).length()) }
            }
        }
    }
    val total = sizes?.let { s ->
        chosen.sumOf { s[it] ?: 0L } +
            (if (withDocuments) s["docs"] ?: 0L else 0L) +
            (if (withBase) s["base"] ?: 0L else 0L) +
            (if (withStems) s["stems"] ?: 0L else 0L)
    }
    val hasLoops = song.loops.isNotEmpty() || song.notes.isNotBlank()
    val somethingChosen = chosen.isNotEmpty() || (withDocuments && documents.isNotEmpty()) || withBase || withStems

    AlertDialog(
        onDismissRequest = { if (!sharing) onDismiss() },
        title = { Text(stringResource(R.string.share_title)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.share_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.share_takes), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (takes.isEmpty()) Hint(stringResource(R.string.share_no_takes))
                takes.forEach { take ->
                    val score = scoreLabel(take.score)
                    CheckRow(
                        checked = take.id in chosen,
                        text = listOfNotNull(take.label, score).joinToString(" · "),
                        detail = listOf(formatDay(take.createdAt), formatTime(take.durationMs)).joinToString(" · "),
                    ) { chosen = if (take.id in chosen) chosen - take.id else chosen + take.id }
                }
                Spacer(Modifier.size(8.dp))
                if (documents.isNotEmpty()) {
                    CheckRow(withDocuments, stringResource(R.string.share_documents, documents.size)) { withDocuments = !withDocuments }
                }
                CheckRow(withBase, stringResource(R.string.share_base, formatSize(sizes?.get("base") ?: 0L))) { withBase = !withBase }
                if (vm.repository.stemsFile(song) != null) {
                    CheckRow(withStems, stringResource(R.string.share_stems, formatSize(sizes?.get("stems") ?: 0L))) { withStems = !withStems }
                }
                if (hasLoops) CheckRow(withLoops, stringResource(R.string.share_loops_notes)) { withLoops = !withLoops }
                if (!withBase && chosen.isNotEmpty()) Hint(stringResource(R.string.share_no_base_hint))
                total?.let {
                    Text(
                        stringResource(R.string.share_size, formatSize(it)),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            if (sharing) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.share_preparing))
                }
            } else {
                TextButton(
                    enabled = somethingChosen,
                    onClick = {
                        val choice = ShareChoice(chosen, withDocuments, withBase, withStems, withLoops)
                        vm.shareSong(song, choice, name) { file ->
                            onDismiss()
                            context.shareFile(file, "application/zip", song.title)
                        }
                    },
                ) { Text(stringResource(R.string.share_send)) }
            }
        },
        dismissButton = {
            if (!sharing) TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

/** "Package from Marco: Black and White, 2 takes, 1 document, with the base. Add?" */
@Composable
internal fun IncomingPackageDialog(pack: IncomingPackage, onAdd: () -> Unit, onDismiss: () -> Unit) {
    val m = pack.manifest
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (m.sender.isBlank()) stringResource(R.string.package_title_anonymous) else stringResource(R.string.package_title, m.sender))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                m.song?.let { s ->
                    Text(
                        listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" · "),
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val parts = listOfNotNull(
                        s.takes.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_takes, it, it) },
                        s.documents.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_documents, it, it) },
                        stringResource(R.string.package_with_base).takeIf { s.audio != null },
                        stringResource(R.string.package_with_stems).takeIf { s.stems != null },
                        stringResource(R.string.package_loops_notes).takeIf { s.loops.isNotEmpty() || s.notes.isNotBlank() },
                    )
                    if (parts.isNotEmpty()) Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                }
                if (m.recordings.isNotEmpty()) {
                    m.recordings.forEach { r ->
                        Text(
                            listOf(r.recording.title, r.recording.artist).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "—" },
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(pluralStringResource(R.plurals.package_recordings, m.recordings.size, m.recordings.size), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = { TextButton(onClick = onAdd) { Text(stringResource(R.string.package_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun CheckRow(checked: Boolean, text: String, detail: String? = null, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(10.dp))
        Column {
            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
