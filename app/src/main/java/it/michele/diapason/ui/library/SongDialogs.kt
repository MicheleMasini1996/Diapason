package it.michele.diapason.ui.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.nextName
import it.michele.diapason.library.removedParts
import it.michele.diapason.library.versionIndex
import it.michele.diapason.library.versionsOf
import it.michele.diapason.ui.components.ActionSheet
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.CutEditor
import it.michele.diapason.ui.components.CutTarget
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.SheetAction
import it.michele.diapason.ui.components.SplitInfo
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.shareAudioFiles

/** What is open about a song, over its page or over a list: a menu, a choice, a question. */
internal sealed interface SongDialog {
    data object Menu : SongDialog
    data object Versions : SongDialog
    data object EditInfo : SongDialog
    data object Trim : SongDialog
    data object Send : SongDialog
    data object SendToFriend : SongDialog
    data object Delete : SongDialog
    data class DeleteFiles(val files: List<Song>) : SongDialog
    data class SaveLoop(val range: LoopRange) : SongDialog
    data class LoopMenu(val loop: SavedLoop) : SongDialog
    data class RenameLoop(val loop: SavedLoop) : SongDialog
    data class TakeMenu(val take: Take) : SongDialog
    data class RenameTake(val take: Take) : SongDialog
    data class TrimTake(val take: Take) : SongDialog
    data class SendTake(val take: Take) : SongDialog
    data class SendTakeToFriend(val take: Take) : SongDialog
    data class DeleteTake(val take: Take) : SongDialog
}

/**
 * Shows [dialog]; [onFolders] opens the choice of the song's folders, which belongs to the library.
 * [folder] is the one in whose page the song is, if any.
 */
@Composable
internal fun SongDialogs(
    vm: LibraryViewModel,
    song: Song,
    durationMs: Long,
    dialog: SongDialog?,
    onFolders: () -> Unit,
    folder: Folder? = null,
    setDialog: (SongDialog?) -> Unit,
) {
    val context = LocalContext.current
    val library by vm.library.collectAsStateWithLifecycle()
    val cutting by vm.cutting.collectAsStateWithLifecycle()
    val close = { setDialog(null) }
    when (dialog) {
        null -> Unit
        SongDialog.Menu -> SongMenuSheet(
            library = library,
            song = song,
            onFolders = onFolders,
            onRemove = folder?.let { { vm.removeFromFolder(it.id, song) } },
            setDialog = setDialog,
        )
        SongDialog.Versions -> VersionsSheet(library, song, onPick = vm::showSong, onDismiss = close)
        SongDialog.EditInfo -> DetailsDialog(
            heading = stringResource(R.string.song_edit_title),
            initialTitle = song.title,
            initialArtist = song.artist,
            initialDate = song.date.takeIf { it > 0 } ?: song.addedAt,
            suggestions = { vm.titleSuggestions(it, exceptId = song.id) },
            onDismiss = close,
            onSave = { title, artist, date -> vm.editSongInfo(song, title.ifBlank { song.title }, artist, date); close() },
        )
        SongDialog.Trim -> {
            // The cut page plays the file on its own: the song stops meanwhile.
            LaunchedEffect(Unit) {
                vm.engine.pause()
                vm.takes.stopPlayback()
            }
            CutEditor(
                target = CutTarget(
                    name = song.title,
                    file = vm.repository.songFile(song),
                    waveformCache = vm.cutWaveformCache(song),
                    durationMs = durationMs,
                    removed = song.removedParts(durationMs),
                    suggestion = song.trimSuggestion,
                    split = SplitInfo(
                        songs = true,
                        defaultTitle = song.title,
                        deleteNote = song.takes.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.cut_delete_takes, it, it) },
                    ),
                    forGoodNote = if (song.takes.any { it.withBase }) stringResource(R.string.cut_note_takes) else null,
                ),
                busy = cutting,
                onDismiss = close,
                onSave = { removed, total -> vm.setSongCut(song, removed, total); close() },
                onCutForGood = { removed, total -> vm.cutSongForGood(song, removed, total, close) },
                onSplit = { removed, splits, titles, deleteOriginal, total ->
                    vm.splitSong(song, removed, splits, titles, deleteOriginal, total, close)
                },
            )
        }
        SongDialog.Send -> SendSheet(
            vm = vm,
            name = song.title,
            files = listOf(
                SendFiles(stringResource(R.string.send_file), stringResource(R.string.send_file_hint)) {
                    vm.prepareSongsToSend(listOf(song)) { context.shareAudioFiles(it, song.title) }
                },
            ),
            friendHint = stringResource(R.string.send_friend_hint),
            onFriend = { setDialog(SongDialog.SendToFriend) },
            onDismiss = close,
        )
        SongDialog.SendToFriend -> ShareSongDialog(vm, song, onDismiss = close)
        SongDialog.Delete -> {
            val versions = library.versionsOf(song)
            if (versions.size == 1) {
                DeleteQuestion(library, versions, onDismiss = close) { close(); vm.deleteSongs(versions) }
            } else {
                ActionSheet(
                    title = stringResource(R.string.song_delete_what),
                    subtitle = library.groupTitle(versions),
                    actions = listOf(
                        SheetAction(Icons.Outlined.MusicNote, stringResource(R.string.song_delete_version), hint = versionLabel(library, song), deletes = true) {
                            setDialog(SongDialog.DeleteFiles(listOf(song)))
                        },
                        SheetAction(
                            Icons.Outlined.Delete,
                            stringResource(R.string.song_delete_all),
                            hint = pluralStringResource(R.plurals.library_versions, versions.size, versions.size),
                            deletes = true,
                        ) { setDialog(SongDialog.DeleteFiles(versions)) },
                    ),
                    onDismiss = close,
                )
            }
        }
        is SongDialog.DeleteFiles -> DeleteQuestion(library, dialog.files, onDismiss = close) { close(); vm.deleteSongs(dialog.files) }
        is SongDialog.SaveLoop -> TextInputDialog(
            title = stringResource(R.string.song_save_loop),
            label = stringResource(R.string.song_loop_name_hint),
            initial = nextName(song.loops.map { it.name }) { stringResource(R.string.song_loop_default_name, it) },
            onDismiss = close,
            onConfirm = { name, _ -> vm.saveLoop(song, name, dialog.range); close() },
        )
        is SongDialog.LoopMenu -> ActionSheet(
            title = dialog.loop.name,
            subtitle = loopTimes(dialog.loop),
            actions = listOf(
                SheetAction(Icons.Outlined.Edit, stringResource(R.string.song_rename)) { setDialog(SongDialog.RenameLoop(dialog.loop)) },
                SheetAction(Icons.Outlined.Delete, stringResource(R.string.song_delete), deletes = true) { vm.deleteLoop(song, dialog.loop) },
            ),
            onDismiss = close,
        )
        is SongDialog.RenameLoop -> TextInputDialog(
            title = stringResource(R.string.song_rename_loop_title),
            label = stringResource(R.string.song_field_name),
            initial = dialog.loop.name,
            onDismiss = close,
            onConfirm = { name, _ -> vm.renameLoop(song, dialog.loop, name); close() },
        )
        is SongDialog.TakeMenu -> TakeMenuSheet(vm, song, dialog.take, setDialog)
        is SongDialog.RenameTake -> TextInputDialog(
            title = stringResource(R.string.song_rename_take_title),
            label = stringResource(R.string.song_field_name),
            initial = dialog.take.name,
            onDismiss = close,
            onConfirm = { name, _ -> vm.renameTake(song, dialog.take.id, name); close() },
        )
        is SongDialog.TrimTake -> {
            val take = song.takes.firstOrNull { it.id == dialog.take.id } ?: dialog.take
            LaunchedEffect(Unit) {
                vm.engine.pause()
                vm.takes.stopPlayback()
            }
            CutEditor(
                target = CutTarget(
                    name = "${take.label} · ${song.title}",
                    file = vm.repository.takeFile(take),
                    waveformCache = vm.cutWaveformCache(take),
                    durationMs = take.durationMs,
                    removed = take.removedParts(),
                    suggestion = take.trimSuggestion,
                    forGoodNote = if (take.withBase) stringResource(R.string.cut_note_take_over_base) else null,
                ),
                busy = cutting,
                onDismiss = close,
                onSave = { removed, total -> vm.setTakeCut(song, take, removed, total); close() },
                onCutForGood = { removed, total -> vm.cutTakeForGood(song, take, removed, total, close) },
            )
        }
        is SongDialog.SendTake -> SendSheet(
            vm = vm,
            name = dialog.take.label,
            files = listOf(
                SendFiles(stringResource(R.string.send_file), stringResource(R.string.send_file_hint)) {
                    vm.prepareTakeToSend(song, dialog.take) { context.shareAudioFiles(it, "${song.title} - ${dialog.take.label}") }
                },
            ),
            friendHint = stringResource(R.string.send_take_friend_hint),
            onFriend = { setDialog(SongDialog.SendTakeToFriend(dialog.take)) },
            onDismiss = close,
        )
        is SongDialog.SendTakeToFriend -> ShareSongDialog(vm, song, onlyTake = dialog.take.id, onDismiss = close)
        is SongDialog.DeleteTake -> ConfirmDialog(
            title = stringResource(R.string.song_delete_take_title),
            message = stringResource(R.string.song_delete_take_message, dialog.take.label),
            onDismiss = close,
            onConfirm = { vm.deleteTake(song, dialog.take.id); close() },
        )
    }
}

/**
 * The menu of a song, the same on its page, in the list and in a folder, where there is also
 * [onRemove]: what is about all of the song, not about one of the parts of its page.
 */
@Composable
private fun SongMenuSheet(library: Library, song: Song, onFolders: () -> Unit, onRemove: (() -> Unit)?, setDialog: (SongDialog?) -> Unit) {
    val versions = library.versionsOf(song)
    val folders = library.folders.filter { library.versionIndex(it, song) >= 0 }
    ActionSheet(
        title = library.titleOf(song),
        // With several versions, which one is about to be changed, cut or sent.
        subtitle = listOf(song.artist, if (versions.size > 1) versionLabel(library, song) else "").filter { it.isNotBlank() }.joinToString(" · "),
        actions = listOfNotNull(
            SheetAction(Icons.Outlined.Edit, stringResource(R.string.song_edit_info)) { setDialog(SongDialog.EditInfo) },
            SheetAction(
                Icons.Outlined.Folder,
                stringResource(R.string.library_folders_menu),
                hint = if (folders.isEmpty()) stringResource(R.string.song_in_no_folder) else folders.joinToString { it.name },
                onClick = onFolders,
            ),
            onRemove?.let { SheetAction(Icons.Outlined.FolderOff, stringResource(R.string.song_remove_from_folder), onClick = it) },
            SheetAction(Icons.Outlined.ContentCut, stringResource(R.string.song_cut_or_split)) { setDialog(SongDialog.Trim) },
            SheetAction(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.send_menu)) { setDialog(SongDialog.Send) },
            SheetAction(Icons.Outlined.Delete, stringResource(R.string.song_delete_menu), deletes = true) { setDialog(SongDialog.Delete) },
        ),
        onDismiss = { setDialog(null) },
    )
}

/** The versions of a song, the open one ticked: a tap changes version. */
@Composable
private fun VersionsSheet(library: Library, song: Song, onPick: (Song) -> Unit, onDismiss: () -> Unit) {
    val versions = library.versionsOf(song)
    val title = library.groupTitle(versions)
    ActionSheet(
        title = stringResource(R.string.song_versions_of, title),
        subtitle = stringResource(R.string.song_versions_hint),
        actions = versions.map { version ->
            SheetAction(
                Icons.Outlined.MusicNote,
                versionLabel(library, version),
                hint = versionContents(library, version, title),
                ticked = version.id == song.id,
            ) { if (version.id != song.id) onPick(version) }
        },
        onDismiss = onDismiss,
    )
}

/** What is in a version: "4:12 · 3 loops · 2 takes · voice separated", and its own title if it says more. */
@Composable
private fun versionContents(library: Library, version: Song, title: String): String = listOfNotNull(
    version.durationMs.takeIf { it > 0 }?.let(::formatTime),
    version.loops.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.song_loops_count, it, it) },
    version.takes.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_takes, it, it) },
    stringResource(R.string.library_badge_stems).takeIf { version.stemsFileName != null },
    version.title.takeIf { library.partOf(version) == null && it != title },
).joinToString(" · ")

@Composable
private fun TakeMenuSheet(vm: LibraryViewModel, song: Song, take: Take, setDialog: (SongDialog?) -> Unit) {
    ActionSheet(
        title = take.label,
        subtitle = song.title,
        actions = listOfNotNull(
            SheetAction(Icons.Outlined.Edit, stringResource(R.string.song_rename)) { setDialog(SongDialog.RenameTake(take)) },
            // Only a take heard over the song can stand in for one of its singers.
            if (take.withBase) {
                SheetAction(
                    icon = null,
                    stringResource(R.string.take_song_singer),
                    hint = stringResource(R.string.take_song_singer_hint),
                    ticked = take.songSinger,
                ) { vm.setTakeSinger(song, take.id, !take.songSinger) }
            } else {
                null
            },
            SheetAction(Icons.Outlined.ContentCut, stringResource(R.string.cut_menu)) { setDialog(SongDialog.TrimTake(take)) },
            SheetAction(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.send_menu)) { setDialog(SongDialog.SendTake(take)) },
            SheetAction(Icons.Outlined.Delete, stringResource(R.string.song_delete_menu), deletes = true) { setDialog(SongDialog.DeleteTake(take)) },
        ),
        onDismiss = { setDialog(null) },
    )
}

/**
 * Asks before deleting [files], and says what goes away: one or more songs, with all their versions,
 * or one version of a song that has others.
 */
@Composable
internal fun DeleteQuestion(library: Library, files: List<Song>, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val songs = library.groupsOf(files)
    val song = songs.singleOrNull()
    val left = song != null && library.versionsOf(files.first()).size > files.size
    ConfirmDialog(
        title = when {
            left -> stringResource(R.string.song_delete_version_title)
            song != null -> stringResource(R.string.song_delete_title)
            else -> pluralStringResource(R.plurals.library_delete_songs_title, songs.size, songs.size)
        },
        message = when {
            left -> stringResource(R.string.song_delete_version_message, "${library.titleOf(files.first())} · ${versionLabel(library, files.first())}")
            song != null && files.size > 1 -> stringResource(R.string.song_delete_all_message, song.title, files.size)
            song != null -> stringResource(R.string.song_delete_message, song.title)
            files.size > songs.size -> stringResource(R.string.library_delete_songs_versions_msg, files.size)
            else -> stringResource(R.string.library_delete_songs_msg)
        },
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

/** One line of a [SendSheet] that makes audio files and opens Android's own sheet with them. */
internal class SendFiles(val label: String, val hint: String, val onSend: () -> Unit)

/**
 * How to send something: as audio [files] any app opens, or to a friend who has Diapason too, with
 * what goes with it. The sheet stays open while the files are being made.
 */
@Composable
internal fun SendSheet(vm: LibraryViewModel, name: String, files: List<SendFiles>, friendHint: String, onFriend: () -> Unit, onDismiss: () -> Unit) {
    val preparing by vm.preparingAudio.collectAsStateWithLifecycle()
    var sent by remember { mutableIntStateOf(0) }
    // Ready, or it did not work: Android's own sheet or a message takes over.
    var asked by remember { mutableStateOf(false) }
    LaunchedEffect(preparing) {
        if (preparing) asked = true else if (asked) onDismiss()
    }
    ActionSheet(
        title = stringResource(R.string.send_title, name),
        actions = files.mapIndexed { i, choice ->
            val busy = preparing && sent == i
            SheetAction(
                Icons.Outlined.AudioFile,
                choice.label,
                hint = if (busy) stringResource(R.string.share_audio_preparing) else choice.hint,
                busy = busy,
                staysOpen = true,
            ) {
                sent = i
                choice.onSend()
            }
        } + SheetAction(Icons.Outlined.Inventory2, stringResource(R.string.send_friend), hint = friendHint, onClick = onFriend),
        onDismiss = onDismiss,
    )
}
