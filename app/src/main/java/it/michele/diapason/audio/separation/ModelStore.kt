package it.michele.diapason.audio.separation

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/**
 * The vocal-separation model (Kim_Vocal_2, MDX-Net, from the open-source Ultimate Vocal Remover
 * project). Downloaded once on first use and checked byte for byte with its SHA-256 fingerprint.
 */
class ModelStore(context: Context) {

    private val appContext = context.applicationContext
    val modelFile = File(appContext.filesDir, "models/$FILE_NAME")

    val isReady: Boolean get() = modelFile.length() == SIZE_BYTES

    /** Gets the model; [onProgress] goes from 0 to 1. Throws if the download fails or is corrupt. */
    suspend fun ensure(onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (isReady) return@withContext
        modelFile.parentFile?.mkdirs()
        val part = File(modelFile.path + ".part")

        // A copy placed by hand (adb push to the app's external folder) avoids the download.
        val sideloaded = appContext.getExternalFilesDir(null)?.let { File(it, FILE_NAME) }
        if (sideloaded != null && sideloaded.length() == SIZE_BYTES) {
            sideloaded.copyTo(part, overwrite = true)
        } else {
            download(part, onProgress)
        }
        if (sha256(part) != SHA256) {
            part.delete()
            throw IllegalStateException("Il modello scaricato è danneggiato: riprova.")
        }
        if (!part.renameTo(modelFile)) throw IllegalStateException("Impossibile salvare il modello.")
        onProgress(1f)
    }

    private suspend fun download(target: File, onProgress: (Float) -> Unit) {
        val connection = URL(URL_STRING).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 30_000
        connection.instanceFollowRedirects = true
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Download non riuscito (codice ${connection.responseCode}).")
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var done = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        onProgress(done.toFloat() / SIZE_BYTES)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Model download failed", e)
            target.delete()
            throw if (e is IllegalStateException) e else IllegalStateException("Download non riuscito: controlla la connessione.")
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "ModelStore"
        const val FILE_NAME = "Kim_Vocal_2.onnx"
        const val SIZE_BYTES = 66_759_214L
        private const val SHA256 = "ce74ef3b6a6024ce44211a07be9cf8bc6d87728cc852a68ab34eb8e58cde9c8b"
        private const val URL_STRING =
            "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/Kim_Vocal_2.onnx"
    }
}
