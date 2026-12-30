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
import androidx.compose.runtime.rememberCoroutineScope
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
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.Folder
import it.michele.diapason.library.LibraryChoice
import it.michele.diapason.library.VersionChoice
import it.michele.diapason.library.day
import androidx.compose.material3.RadioButton
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.ShareChoice
import it.michele.diapason.library.SharePackages
import it.michele.diapason.library.Song
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.components.shareFile
import it.michele.diapason.ui.voice.formatSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Choose what to send to a friend with this song: which takes, the lyrics and chords, the base,
 * loops and notes. The package then goes through Android's share sheet (WhatsApp, Telegram…).
 */
@Composable
internal fun ShareSongDialog(
    vm: LibraryViewModel,
    song: Song,
    onDismiss: () -> Unit,
    /** The take the user asked to send: the only one ticked at first. */
    onlyTake: String? = null,
) {
    val context = LocalContext.current
    val library by vm.library.collectAsStateWithLifecycle()
    val savedName by vm.shareName.collectAsStateWithLifecycle()
    val sharing by vm.sharing.collectAsStateWithLifecycle()
    val documents = remember(library, song) { library.documentsFor(song) }
    val takes = remember(song) { song.takes.sortedBy { it.createdAt } }

    var name by remember(savedName) { mutableStateOf(savedName) }
    var chosen by remember(song.id) { mutableStateOf(if (onlyTake != null) setOf(onlyTake) else takes.map { it.id }.toSet()) }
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
    val hasLoops = song.loops.isNotEmpty() || library.notesOwner(song).notes.isNotBlank()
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
                            vm.clearSelection()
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
                if (m.songs.isNotEmpty()) {
                    val docs = m.songs.sumOf { it.documents.size }
                    val takes = m.songs.sumOf { it.takes.size }
                    val parts = listOfNotNull(
                        pluralStringResource(R.plurals.package_songs, m.songs.size, m.songs.size),
                        m.folders.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_folders, it, it) },
                        docs.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_documents, it, it) },
                        takes.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_takes, it, it) },
                    )
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                    m.folders.forEach { f ->
                        Text("📁 " + f.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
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

/** Bytes per song (audio and documents, takes, separated stems) and of all the recordings. */
private class LibrarySizes(val song: Map<String, Long>, val takes: Map<String, Long>, val stems: Map<String, Long>, val recordings: Long)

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
private fun RadioRow(selected: Boolean, text: String, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(10.dp))
        Text(text)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Settings, "Share the library": one package with the chosen folders and their songs and
 * documents (and, if wanted, the takes and the recordings), for a friend who also has Diapason.
 */
@Composable
fun ShareLibraryDialog(onDismiss: () -> Unit) = LibraryPackageDialog(onDismiss = onDismiss)

/** Several songs picked together ([songIds]), for a friend who also has Diapason. */
@Composable
internal fun ShareSongsDialog(songIds: Set<String>, onSent: () -> Unit, onDismiss: () -> Unit) = LibraryPackageDialog(songIds, onSent = onSent, onDismiss = onDismiss)

/** A folder with its songs in order, for a friend who also has Diapason. */
@Composable
internal fun ShareFolderDialog(folder: Folder, onDismiss: () -> Unit) = LibraryPackageDialog(folder = folder, onDismiss = onDismiss)

/** What to put in a package with many songs: those picked ([only]), those of a [folder], or the whole library, folder by folder. */
@Composable
private fun LibraryPackageDialog(only: Set<String>? = null, folder: Folder? = null, onSent: () -> Unit = {}, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { LibraryRepository.get(context) }
    val packages = remember { SharePackages(context, repository) }
    val settingsRepo = remember { SettingsRepository.get(context) }
    val settings by rememberAppSettings()
    val library by repository.library.collectAsStateWithLifecycle()

    var name by remember(settings.shareName) { mutableStateOf(settings.shareName) }
    var folderIds by remember { mutableStateOf(library.folders.map { it.id }.toSet()) }
    var unfiled by remember { mutableStateOf(true) }
    var withTakes by remember { mutableStateOf(true) }
    var withRecordings by remember { mutableStateOf(true) }
    var withStems by remember { mutableStateOf(false) }
    var versions by remember { mutableStateOf(VersionChoice.ALL) }
    var leftOut by remember { mutableStateOf<Set<String>>(emptySet()) }
    var building by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    val whole = only == null && folder == null
    val choice = if (whole) {
        LibraryChoice(folderIds, unfiled, withTakes, withRecordings, withStems, versions, leftOut)
    } else {
        LibraryChoice(setOfNotNull(folder?.id), unfiled = false, withTakes, recordings = false, withStems, versions, leftOut, only)
    }
    // Songs with more than one version among those that could be sent: the user may choose.
    val withVersions = remember(library, folderIds, unfiled, only) {
        choice.candidates(library).groupBy { library.groupOf(it) }.values.filter { it.size > 1 }.map { g -> g.sortedByDescending { it.day } }
    }
    val songs = remember(library, choice) { choice.songs(library) }
    val count = remember(library, songs) { library.groupsOf(songs).size }
    // A song is in a folder when one of its versions is (the folder shows them all).
    val filed = remember(library) { library.folders.flatMap { it.songIds }.mapNotNull { library.song(it) }.mapTo(HashSet()) { library.groupOf(it) } }
    val hasUnfiled = library.songs.any { library.groupOf(it) !in filed }

    // File sizes, to say how big the package is.
    val sizes by produceState<LibrarySizes?>(null, library) {
        value = withContext(Dispatchers.IO) {
            LibrarySizes(
                song = library.songs.associate { s -> s.id to repository.songFile(s).length() + s.documents.sumOf { repository.documentFile(it).length() } },
                takes = library.songs.associate { s -> s.id to s.takes.sumOf { repository.takeFile(it).length() } },
                stems = library.songs.associate { s -> s.id to (repository.stemsFile(s)?.length() ?: 0L) },
                recordings = library.recordings.sumOf { repository.recordingFile(it).length() },
            )
        }
    }
    val takesSize = sizes?.let { sz -> songs.sumOf { sz.takes[it.id] ?: 0L } } ?: 0L
    val stemsSize = sizes?.let { sz -> songs.sumOf { sz.stems[it.id] ?: 0L } } ?: 0L
    val total = sizes?.let { sz ->
        songs.sumOf { sz.song[it.id] ?: 0L } +
            (if (withTakes) takesSize else 0L) +
            (if (withStems) stemsSize else 0L) +
            (if (choice.recordings) sz.recordings else 0L)
    }
    val what = when {
        whole -> stringResource(R.string.share_library_name_plain)
        folder != null -> folder.name
        count == 1 -> library.titleOf(songs.first())
        else -> pluralStringResource(R.plurals.library_song_count, count, count)
    }
    val fileTitle = listOf(what, name.trim()).filter { it.isNotEmpty() }.joinToString(" · ")

    AlertDialog(
        onDismissRequest = { if (!building) onDismiss() },
        title = { Text(if (whole) stringResource(R.string.share_library) else stringResource(R.string.send_title, what)) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(if (whole) R.string.share_library_desc else R.string.share_part_desc), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.size(4.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.share_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (whole && library.folders.isNotEmpty()) {
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.share_library_folders), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    library.folders.forEach { folder ->
                        CheckRow(
                            checked = folder.id in folderIds,
                            text = folder.name,
                            detail = pluralStringResource(R.plurals.package_songs, folder.songIds.size, folder.songIds.size),
                        ) { folderIds = if (folder.id in folderIds) folderIds - folder.id else folderIds + folder.id }
                    }
                }
                if (whole && hasUnfiled) CheckRow(unfiled, stringResource(R.string.share_library_unfiled)) { unfiled = !unfiled }
                if (withVersions.isNotEmpty()) {
                    Spacer(Modifier.size(8.dp))
                    Text(stringResource(R.string.share_versions_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    RadioRow(versions == VersionChoice.ALL, stringResource(R.string.share_versions_all)) { versions = VersionChoice.ALL }
                    RadioRow(versions == VersionChoice.NEWEST, stringResource(R.string.share_versions_newest)) { versions = VersionChoice.NEWEST }
                    RadioRow(versions == VersionChoice.CHOSEN, stringResource(R.string.share_versions_choose)) { versions = VersionChoice.CHOSEN }
                    if (versions == VersionChoice.CHOSEN) {
                        withVersions.forEach { group ->
                            Text(
                                library.groupTitle(group),
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = 12.dp, top = 6.dp),
                            )
                            group.forEach { song ->
                                CheckRow(
                                    checked = song.id !in leftOut,
                                    text = versionLabel(library, song),
                                    // Length and size: two versions of the same day still differ.
                                    detail = listOfNotNull(
                                        song.durationMs.takeIf { it > 0 }?.let { formatTime(it) },
                                        sizes?.song?.get(song.id)?.let { formatSize(it) },
                                    ).joinToString(" · "),
                                ) { leftOut = if (song.id in leftOut) leftOut - song.id else leftOut + song.id }
                            }
                        }
                    }
                }
                Spacer(Modifier.size(8.dp))
                if (songs.any { it.takes.isNotEmpty() }) {
                    CheckRow(withTakes, stringResource(R.string.share_library_takes, formatSize(takesSize))) { withTakes = !withTakes }
                }
                if (whole && library.recordings.isNotEmpty()) {
                    CheckRow(withRecordings, stringResource(R.string.share_library_recordings, formatSize(sizes?.recordings ?: 0L))) { withRecordings = !withRecordings }
                }
                if (stemsSize > 0) CheckRow(withStems, stringResource(R.string.share_library_stems, formatSize(stemsSize))) { withStems = !withStems }
                val folders = library.folders.count { it.id in choice.folderIds }
                Text(
                    listOfNotNull(
                        pluralStringResource(R.plurals.library_song_count, count, count),
                        // Each version is a file of its own.
                        songs.size.takeIf { it > count }?.let { stringResource(R.string.share_audio_chooser_many, it) },
                        folders.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_folders, it, it) },
                    ).joinToString(" · "),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 8.dp),
                )
                total?.let { Text(stringResource(R.string.share_size, formatSize(it)), style = MaterialTheme.typography.bodySmall) }
                if (failed) Text(stringResource(R.string.share_failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (building) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.share_preparing))
                }
            } else {
                TextButton(
                    enabled = songs.isNotEmpty() || (choice.recordings && library.recordings.isNotEmpty()),
                    onClick = {
                        building = true
                        failed = false
                        scope.launch {
                            settingsRepo.update { it.copy(shareName = name.trim()) }
                            val file = runCatching { packages.exportLibrary(choice, name, fileTitle) }.getOrNull()
                            building = false
                            if (file == null) {
                                failed = true
                            } else {
                                onDismiss()
                                context.shareFile(file, "application/zip", fileTitle)
                                onSent()
                            }
                        }
                    },
                ) { Text(stringResource(R.string.share_send)) }
            }
        },
        dismissButton = {
            if (!building) TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}
