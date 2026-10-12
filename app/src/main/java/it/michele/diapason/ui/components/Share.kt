package it.michele.diapason.ui.components

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Opens Android's share sheet for an audio file. The file is first copied under a readable name
 * ("Prova coro.flac" instead of an internal id), which is what the recipient sees.
 */
suspend fun Context.shareAudioFile(file: File, title: String) {
    val shareDir = File(cacheDir, "shared")
    val safeName = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "Registrazione" }
    val copy = withContext(Dispatchers.IO) {
        shareDir.mkdirs()
        shareDir.listFiles()?.forEach { it.delete() } // only the latest share is kept
        File(shareDir, "$safeName.${file.extension}").also { file.copyTo(it, overwrite = true) }
    }
    val uri = FileProvider.getUriForFile(this, "$packageName.files", copy)
    val mime = when (file.extension.lowercase()) {
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        else -> "audio/*"
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TITLE, title)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, "Condividi \"$title\""))
}
