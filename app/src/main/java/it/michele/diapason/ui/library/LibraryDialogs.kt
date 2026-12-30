package it.michele.diapason.ui.library

import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.versionIndex
import it.michele.diapason.ui.components.ActionSheet
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.MultiChoiceDialog
import it.michele.diapason.ui.components.SendFiles
import it.michele.diapason.ui.components.SendSheet
import it.michele.diapason.ui.components.SheetAction
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.shareAudioFiles
import it.michele.diapason.ui.voice.RecordingDialog
import it.michele.diapason.ui.voice.RecordingDialogs
import it.michele.diapason.ui.voice.RecordingsViewModel

/** What is open over the lists of the library: a menu, a choice, a question. */
internal sealed interface LibraryDialog {
    data object SortAndFilter : LibraryDialog

    /** About one song, the same as on its page; from the page of [folder], if any. */
    data class OfSong(val song: Song, val dialog: SongDialog, val folder: Folder? = null) : LibraryDialog
    data class SongFolders(val song: Song) : LibraryDialog

    /** About a recording of the Voice tab, the same as there. */
    data class OfRecording(val dialog: RecordingDialog) : LibraryDialog

    /** About the songs selected, or all those of a [folder]: the files of all their versions. */
    data class Send(val files: List<Song>, val folder: Folder? = null) : LibraryDialog
    data class SendToFriend(val files: List<Song>, val folder: Folder? = null) : LibraryDialog
    data class PutInFolders(val songIds: List<String>) : LibraryDialog
    data class NewFolderFor(val songIds: List<String>) : LibraryDialog
    data class Delete(val files: List<Song>) : LibraryDialog

    data object NewFolder : LibraryDialog
    data class FolderMenu(val folder: Folder) : LibraryDialog
    data class RenameFolder(val folder: Folder) : LibraryDialog
    data class DeleteFolder(val folder: Folder) : LibraryDialog
    data class AddSongs(val folder: Folder) : LibraryDialog
}

@Composable
internal fun LibraryDialogs(vm: LibraryViewModel, recordings: RecordingsViewModel, dialog: LibraryDialog?, setDialog: (LibraryDialog?) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val close = { setDialog(null) }
    when (dialog) {
        null -> Unit
        LibraryDialog.SortAndFilter -> SortAndFilterSheet(vm, onDismiss = close)
        is LibraryDialog.OfSong -> {
            // As it is now: it may have changed since its menu was opened.
            val song = library.song(dialog.song.id) ?: return
            SongDialogs(
                vm = vm,
                song = song,
                durationMs = song.durationMs,
                dialog = dialog.dialog,
                folder = dialog.folder,
                onFolders = { setDialog(LibraryDialog.SongFolders(song)) },
                setDialog = { next -> setDialog(next?.let { dialog.copy(dialog = it) }) },
            )
        }
        is LibraryDialog.OfRecording -> RecordingDialogs(recordings, dialog.dialog) { next -> setDialog(next?.let(LibraryDialog::OfRecording)) }
        is LibraryDialog.SongFolders -> MultiChoiceDialog(
            title = stringResource(R.string.library_song_folders_title, library.titleOf(dialog.song)),
            items = library.folders,
            label = { it.name },
            // A folder holds a song through any of its versions.
            initiallyChecked = library.folders.filter { library.versionIndex(it, dialog.song) >= 0 }.toSet(),
            emptyText = stringResource(R.string.library_no_folders),
            extraAction = stringResource(R.string.library_new_folder_plus) to { setDialog(LibraryDialog.NewFolderFor(listOf(dialog.song.id))) },
            onDismiss = close,
            onConfirm = { chosen -> vm.setSongFolders(dialog.song, chosen.map { it.id }.toSet()); close() },
        )
        is LibraryDialog.Send -> SendSongsSheet(
            vm = vm,
            library = library,
            files = dialog.files,
            folder = dialog.folder,
            onFriend = { setDialog(LibraryDialog.SendToFriend(dialog.files, dialog.folder)) },
            onDismiss = close,
        )
        is LibraryDialog.SendToFriend -> {
            val song = dialog.files.singleOrNull()
            when {
                dialog.folder != null -> ShareFolderDialog(dialog.folder, onDismiss = close)
                song != null -> ShareSongDialog(vm, song, onDismiss = close)
                else -> ShareSongsDialog(dialog.files.map { it.id }.toSet(), onSent = vm::clearSelection, onDismiss = close)
            }
        }
        is LibraryDialog.PutInFolders -> {
            val count = library.groupsOf(dialog.songIds.mapNotNull(library::song)).size
            MultiChoiceDialog(
                title = if (count == 1) stringResource(R.string.library_put_in_folder) else pluralStringResource(R.plurals.library_put_songs_in_folder, count, count),
                items = library.folders,
                label = { it.name },
                initiallyChecked = emptySet(),
                emptyText = stringResource(R.string.library_no_folders),
                extraAction = stringResource(R.string.library_new_folder_plus) to { setDialog(LibraryDialog.NewFolderFor(dialog.songIds)) },
                onDismiss = close,
                onConfirm = { chosen -> vm.addToFolders(dialog.songIds, chosen.map { it.id }.toSet()); close() },
            )
        }
        is LibraryDialog.NewFolderFor -> TextInputDialog(
            title = stringResource(R.string.library_new_folder),
            label = stringResource(R.string.library_name),
            confirmText = stringResource(R.string.library_create),
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolderWith(name, dialog.songIds); close() },
        )
        is LibraryDialog.Delete -> DeleteQuestion(library, dialog.files, onDismiss = close) { vm.deleteSongs(dialog.files); close() }
        LibraryDialog.NewFolder -> TextInputDialog(
            title = stringResource(R.string.library_new_folder),
            label = stringResource(R.string.library_folder_name_hint),
            confirmText = stringResource(R.string.library_create),
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolder(name); close() },
        )
        is LibraryDialog.FolderMenu -> {
            val player by vm.engine.state.collectAsStateWithLifecycle()
            val entries = library.entriesOf(dialog.folder)
            ActionSheet(
                title = dialog.folder.name,
                subtitle = folderInfo(entries, player.songId),
                actions = listOfNotNull(
                    SheetAction(Icons.Outlined.Edit, stringResource(R.string.library_rename_folder)) { setDialog(LibraryDialog.RenameFolder(dialog.folder)) },
                    SheetAction(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.send_menu)) {
                        // In the order of the setlist.
                        setDialog(LibraryDialog.Send(entries.flatMap { it.group.versions }, dialog.folder))
                    }.takeIf { entries.isNotEmpty() },
                    SheetAction(Icons.Outlined.Delete, stringResource(R.string.library_delete_folder), deletes = true) { setDialog(LibraryDialog.DeleteFolder(dialog.folder)) },
                ),
                onDismiss = close,
            )
        }
        is LibraryDialog.RenameFolder -> TextInputDialog(
            title = stringResource(R.string.library_rename_folder),
            label = stringResource(R.string.library_name),
            initial = dialog.folder.name,
            onDismiss = close,
            onConfirm = { name, _ -> vm.renameFolder(dialog.folder.id, name); close() },
        )
        is LibraryDialog.DeleteFolder -> ConfirmDialog(
            title = stringResource(R.string.library_delete_folder_title),
            message = stringResource(R.string.library_delete_folder_msg, dialog.folder.name),
            onDismiss = close,
            onConfirm = { vm.deleteFolder(dialog.folder.id); close() },
        )
        is LibraryDialog.AddSongs -> SongPickerDialog(
            vm = vm,
            library = library,
            folder = dialog.folder,
            onDismiss = close,
            onConfirm = { ids -> vm.addToFolders(ids, setOf(dialog.folder.id)); close() },
        )
    }
}

/** The order of the songs and which ones to show; the list changes behind the sheet at every tap. */
@Composable
private fun SortAndFilterSheet(vm: LibraryViewModel, onDismiss: () -> Unit) {
    val sort by vm.sortOrder.collectAsStateWithLifecycle()
    val filters by vm.filters.collectAsStateWithLifecycle()
    val orders = SortOrder.entries.mapIndexed { i, order ->
        SheetAction(
            when (order) {
                SortOrder.RECENT -> Icons.Outlined.Schedule
                SortOrder.TITLE -> Icons.Outlined.SortByAlpha
                SortOrder.ADDED -> Icons.AutoMirrored.Outlined.PlaylistAdd
            },
            stringResource(order.label),
            ticked = order == sort,
            staysOpen = true,
            heading = if (i == 0) stringResource(R.string.library_sort) else null,
        ) { vm.setSort(order) }
    }
    val contents = SongFilter.entries.mapIndexed { i, filter ->
        SheetAction(
            when (filter) {
                SongFilter.LOOPS -> Icons.Outlined.Repeat
                SongFilter.TAKES -> Icons.Outlined.Mic
                SongFilter.STEMS -> Icons.AutoMirrored.Outlined.CallSplit
            },
            stringResource(filter.label),
            ticked = filter in filters,
            staysOpen = true,
            heading = if (i == 0) stringResource(R.string.library_show_only) else null,
        ) { vm.toggleFilter(filter) }
    }
    ActionSheet(title = stringResource(R.string.library_sort_and_filter), actions = orders + contents, onDismiss = onDismiss)
}

/**
 * How to send the songs selected, or those of a [folder]. Of a song with several versions one may
 * want only the last rehearsal, or all of them: then there is a line for each.
 */
@Composable
private fun SendSongsSheet(vm: LibraryViewModel, library: Library, files: List<Song>, folder: Folder?, onFriend: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preparing by vm.preparingAudio.collectAsStateWithLifecycle()
    val songs = library.groupsOf(files)
    val newest = songs.map { it.versions.first() }

    @Composable
    fun ofFiles(label: String, hint: String, chosen: List<Song>): SendFiles {
        val title = chosen.singleOrNull()?.title ?: stringResource(R.string.share_audio_chooser_many, chosen.size)
        return SendFiles(label, hint) {
            vm.prepareSongsToSend(chosen) {
                context.shareAudioFiles(it, title)
                vm.clearSelection()
            }
        }
    }

    val forApps = stringResource(R.string.send_file_hint)
    SendSheet(
        name = folder?.name ?: songs.singleOrNull()?.title ?: pluralStringResource(R.plurals.library_song_count, songs.size, songs.size),
        preparing = preparing,
        files = if (newest.size == files.size) {
            listOf(ofFiles(stringResource(R.string.send_file), forApps, files))
        } else {
            listOf(
                ofFiles(stringResource(R.string.send_file_newest), forApps, newest),
                ofFiles(stringResource(R.string.send_file_all_versions), stringResource(R.string.share_audio_chooser_many, files.size), files),
            )
        },
        friendHint = stringResource(R.string.send_friend_hint),
        onFriend = onFriend,
        onDismiss = onDismiss,
    )
}

/** Asks which song a PDF opened from another app belongs to. */
@Composable
internal fun AttachDocumentDialog(uri: Uri, songs: List<Song>, onPick: (Song) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val name = remember(uri) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    }
    var query by remember { mutableStateOf("") }
    val shown = songs
        .filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) || it.artist.contains(query.trim(), ignoreCase = true) }
        .sortedBy { it.title.lowercase() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.docs_attach_title, name)) },
        text = {
            if (songs.isEmpty()) {
                Text(stringResource(R.string.docs_attach_none))
            } else {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shown, key = { it.id }) { song ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(song) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (song.artist.isNotBlank()) {
                                    Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
