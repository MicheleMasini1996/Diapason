package it.michele.diapason.ui.voice

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Recording
import it.michele.diapason.library.removedParts
import it.michele.diapason.ui.components.ActionSheet
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.CutEditor
import it.michele.diapason.ui.components.CutTarget
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.SendFiles
import it.michele.diapason.ui.components.SendSheet
import it.michele.diapason.ui.components.SheetAction
import it.michele.diapason.ui.components.SplitInfo
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.shareAudioFiles
import it.michele.diapason.ui.components.shareFile

/** What is open about a recording of the Voice tab, over its page or over a list: its menu, a question. */
internal sealed interface RecordingDialog {
    val recording: Recording

    data class Menu(override val recording: Recording) : RecordingDialog
    data class Details(override val recording: Recording) : RecordingDialog
    data class Cut(override val recording: Recording) : RecordingDialog
    data class Send(override val recording: Recording) : RecordingDialog

    /** The user's name is needed before the first package is sent. */
    data class ShareName(override val recording: Recording) : RecordingDialog
    data class Delete(override val recording: Recording) : RecordingDialog
}

@Composable
internal fun RecordingDialogs(vm: RecordingsViewModel, dialog: RecordingDialog?, setDialog: (RecordingDialog?) -> Unit) {
    if (dialog == null) return
    val context = LocalContext.current
    val library by vm.library.collectAsStateWithLifecycle()
    // As it is now (e.g. after a soft cut saved earlier).
    val recording = library.recordings.firstOrNull { it.id == dialog.recording.id } ?: return
    val title = recording.title.ifBlank { stringResource(R.string.recordings_untitled) }
    val close = { setDialog(null) }
    fun sendToFriend(name: String) = vm.shareRecording(recording, name) { context.shareFile(it, "application/zip", title) }
    when (dialog) {
        is RecordingDialog.Menu -> ActionSheet(
            title = title,
            subtitle = listOf(recording.artist, formatDay(recording.date), formatTime(recording.durationMs)).filter { it.isNotBlank() }.joinToString(" · "),
            actions = listOf(
                SheetAction(Icons.Outlined.Edit, stringResource(R.string.song_edit_info)) { setDialog(RecordingDialog.Details(recording)) },
                SheetAction(
                    Icons.AutoMirrored.Outlined.PlaylistAdd,
                    stringResource(R.string.recordings_add_to_songs),
                    hint = stringResource(R.string.recordings_add_to_songs_hint),
                ) { vm.addToLibrary(recording, title) },
                SheetAction(Icons.Outlined.ContentCut, stringResource(R.string.song_cut_or_split)) { setDialog(RecordingDialog.Cut(recording)) },
                SheetAction(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.send_menu)) { setDialog(RecordingDialog.Send(recording)) },
                SheetAction(Icons.Outlined.Delete, stringResource(R.string.song_delete_menu), deletes = true) { setDialog(RecordingDialog.Delete(recording)) },
            ),
            onDismiss = close,
        )
        is RecordingDialog.Details -> DetailsDialog(
            heading = stringResource(R.string.recordings_details_title),
            initialTitle = recording.title,
            initialArtist = recording.artist,
            initialDate = recording.date,
            suggestions = vm::suggestions,
            onDismiss = close,
            onSave = { newTitle, artist, date -> vm.setDetails(recording, newTitle, artist, date); close() },
        )
        is RecordingDialog.Cut -> {
            val cutting by vm.cutting.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { vm.pause() }
            CutEditor(
                target = CutTarget(
                    name = title,
                    file = vm.recordingFile(recording),
                    waveformCache = vm.cutWaveformCache(recording),
                    durationMs = recording.durationMs,
                    removed = recording.removedParts(),
                    split = SplitInfo(songs = false, defaultTitle = recording.title),
                ),
                busy = cutting,
                onDismiss = close,
                onSave = { removed, total -> vm.setCut(recording, removed, total); close() },
                onCutForGood = { removed, total -> vm.cutForGood(recording, removed, total, close) },
                onSplit = { removed, splits, titles, deleteOriginal, total -> vm.split(recording, removed, splits, titles, deleteOriginal, total, close) },
            )
        }
        is RecordingDialog.Send -> {
            val preparing by vm.preparing.collectAsStateWithLifecycle()
            SendSheet(
                name = title,
                files = listOf(
                    SendFiles(stringResource(R.string.send_file), stringResource(R.string.send_file_hint)) {
                        vm.prepareToSend(recording) { context.shareAudioFiles(it, title) }
                    },
                ),
                preparing = preparing,
                friendHint = stringResource(R.string.send_recording_friend_hint),
                onFriend = { vm.shareName.value.let { name -> if (name.isBlank()) setDialog(RecordingDialog.ShareName(recording)) else sendToFriend(name) } },
                onDismiss = close,
            )
        }
        is RecordingDialog.ShareName -> TextInputDialog(
            title = stringResource(R.string.share_name_title),
            label = stringResource(R.string.share_name_hint),
            confirmText = stringResource(R.string.share_send),
            onDismiss = close,
            onConfirm = { name, _ -> sendToFriend(name); close() },
        )
        is RecordingDialog.Delete -> ConfirmDialog(
            title = stringResource(R.string.recordings_delete_title),
            // With its day: there may be others with the same title.
            message = stringResource(R.string.recordings_delete_message, "$title · ${formatDay(recording.date)}"),
            onDismiss = close,
            onConfirm = { vm.delete(recording); close() },
        )
    }
}
