package it.michele.diapason.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.system.Os
import androidx.core.content.FileProvider
import it.michele.diapason.R
import it.michele.diapason.audio.edit.AudioCutter
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.TrimRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * An audio file to send, under the [name] the recipient sees ("Prova coro" instead of an
 * internal id). [removed] parts (a soft cut) are left out, so it sounds as it does in the app.
 */
data class OutgoingAudio(val file: File, val name: String, val removed: List<TrimRange> = emptyList(), val durationMs: Long = 0)

/**
 * Puts [items] in the shared folder under their names, ready for the share sheet. Only the
 * latest share is kept there. Files without cuts are linked, not copied (instant, no space).
 */
suspend fun prepareAudio(context: Context, items: List<OutgoingAudio>): List<File> = withContext(Dispatchers.IO) {
    val shareDir = File(context.cacheDir, "shared")
    shareDir.mkdirs()
    shareDir.listFiles()?.forEach { it.delete() }
    val used = HashSet<String>()
    items.map { item ->
        val base = item.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { context.getString(R.string.common_share_default_name) }
        // Two items with the same name: "Song", "Song (2)"…
        var name = base
        var n = 2
        while (!used.add(name.lowercase())) name = "$base (${n++})"
        val duration = item.durationMs
        val kept = if (item.removed.isEmpty() || duration <= 0) null else Cuts.kept(item.removed, duration)
        if (kept != null && kept.isNotEmpty()) {
            AudioCutter.cut(item.file, kept, File(shareDir, name))
        } else {
            File(shareDir, "$name.${item.file.extension}").also { target ->
                try {
                    Os.link(item.file.path, target.path)
                } catch (e: Exception) {
                    item.file.copyTo(target, overwrite = true)
                }
            }
        }
    }
}

/** Opens Android's share sheet for audio files already in the shared folder (see [prepareAudio]). */
fun Context.shareAudioFiles(files: List<File>, title: String) {
    if (files.isEmpty()) return
    val uris = ArrayList<Uri>(files.map { FileProvider.getUriForFile(this, "$packageName.files", it) })
    val mimes = files.map { mimeOf(it) }.distinct()
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
    }
    send.setType(mimes.singleOrNull() ?: "audio/*")
        .putExtra(Intent.EXTRA_TITLE, title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Every file must be readable by the app chosen, not only the first.
    send.clipData = ClipData.newRawUri(files.first().name, uris[0]).also { clip -> uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) } }
    startActivity(Intent.createChooser(send, getString(R.string.common_share_chooser, title)))
}

/** Opens Android's share sheet for one audio file, sent as [title], without its [removed] parts. */
suspend fun Context.shareAudioFile(file: File, title: String, removed: List<TrimRange> = emptyList(), durationMs: Long = 0) {
    shareAudioFiles(prepareAudio(this, listOf(OutgoingAudio(file, title, removed, durationMs))), title)
}

private fun mimeOf(file: File) = when (file.extension.lowercase()) {
    "flac" -> "audio/flac"
    "m4a" -> "audio/mp4"
    "mp3" -> "audio/mpeg"
    "wav" -> "audio/wav"
    else -> "audio/*"
}

/** Opens Android's share sheet for a file that is already in the shared folder (e.g. a package). */
fun Context.shareFile(file: File, mime: String, title: String) {
    val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, file.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, getString(R.string.common_share_chooser, title)))
}
