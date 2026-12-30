package it.michele.diapason.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import it.michele.diapason.R

/** One line of a [SendSheet] that makes audio files and opens Android's own sheet with them. */
class SendFiles(val label: String, val hint: String, val onSend: () -> Unit)

/**
 * How to send something: as audio [files] any app opens, or to a friend who has Diapason too, with
 * what goes with it. The sheet stays open while the files are being made ([preparing]).
 */
@Composable
fun SendSheet(name: String, files: List<SendFiles>, preparing: Boolean, friendHint: String, onFriend: () -> Unit, onDismiss: () -> Unit) {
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
