package it.michele.diapason.audio.edit

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import it.michele.diapason.audio.decodeAudio
import it.michele.diapason.audio.recorder.FlacEncoder
import it.michele.diapason.library.TrimRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Cuts audio files for good: writes only the kept parts, one after the other.
 *
 * Without loss where the format allows it: MP3 and AAC (M4A) frames are copied as they are,
 * WAV bytes are copied, FLAC is decoded and encoded again exactly. Other formats (OGG, Opus…)
 * are decoded and saved as FLAC.
 */
object AudioCutter {
    private const val TAG = "AudioCutter"

    /**
     * Writes the [kept] parts of [source] to [targetBase] plus the right extension (".mp3",
     * ".m4a", ".flac"…) and returns that file. Throws [IOException] when the file cannot be read.
     */
    suspend fun cut(source: File, kept: List<TrimRange>, targetBase: File): File = withContext(Dispatchers.IO) {
        require(kept.isNotEmpty()) { "Nothing to keep" }
        val context = currentCoroutineContext()
        val active = { context.isActive }
        val ext = source.extension.lowercase()
        fun attempt(extension: String, cutter: (File) -> Boolean): File? {
            val target = File(targetBase.path + "." + extension)
            return try {
                if (cutter(target)) target else null.also { target.delete() }
            } catch (e: CancellationException) {
                target.delete()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot cut ${source.name} as $extension, decoding it instead", e)
                target.delete()
                null
            }
        }
        val done = when (ext) {
            "mp3" -> attempt("mp3") { Mp3Cutter.cut(source, kept, it, active) }
            "wav", "wave" -> attempt("wav") { WavCutter.cut(source, kept, it, active) }
            "flac" -> attempt("flac") { FlacCutter.cut(source, kept, it, active) }
            "m4a", "mp4", "aac", "3gp", "m4b" -> attempt("m4a") { muxCut(source, kept, it) }
            else -> null
        }
        done ?: decodeCut(source, kept, File(targetBase.path + ".flac"), lossless = ext in setOf("flac", "wav", "wave", "aif", "aiff", "ape", "wv"))
    }

    /** AAC: the compressed frames (about 21 ms each) are moved to a new M4A file as they are. */
    private fun muxCut(source: File, kept: List<TrimRange>, target: File): Boolean {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return false
            val format = extractor.getTrackFormat(track)
            if (format.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_AUDIO_AAC) return false
            extractor.selectTrack(track)
            val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var written = 0
            try {
                val out = muxer.addTrack(format)
                muxer.start()
                val capacity = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
                val buffer = ByteBuffer.allocateDirect(maxOf(capacity, 64 * 1024))
                val info = MediaCodec.BufferInfo()
                // Start (in the new file) of each kept part.
                val offsets = kept.runningFold(0L) { acc, k -> acc + (k.endMs - k.startMs) }
                var part = 0
                while (part < kept.size) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val us = extractor.sampleTime
                    val ms = us / 1000
                    while (part < kept.size && ms >= kept[part].endMs) part++
                    if (part < kept.size && ms >= kept[part].startMs) {
                        val newUs = us - kept[part].startMs * 1000 + offsets[part] * 1000
                        val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        info.set(0, size, newUs, flags)
                        muxer.writeSampleData(out, buffer, info)
                        written++
                    }
                    extractor.advance()
                }
                if (written > 0) muxer.stop()
            } finally {
                muxer.release()
            }
            return written > 0
        } finally {
            extractor.release()
        }
    }

    /** Any format the phone can decode: the kept sound saved as FLAC (16-bit, or 24 for lossless sources). */
    private suspend fun decodeCut(source: File, kept: List<TrimRange>, target: File, lossless: Boolean): File {
        var encoder: FlacEncoder? = null
        var ranges: List<Pair<Long, Long>> = emptyList()
        var position = 0L
        var slice = FloatArray(0)
        try {
            decodeAudio(source) { samples, frames, channels, rate ->
                val enc = encoder ?: FlacEncoder(target, rate, channels.coerceAtMost(8), if (lossless) 24 else 16).also {
                    encoder = it
                    ranges = kept.map { k -> k.startMs * rate / 1000 to k.endMs * rate / 1000 }
                }
                val usedChannels = channels.coerceAtMost(8)
                val end = position + frames
                for ((from, to) in ranges) {
                    val s = maxOf(from, position)
                    val e = minOf(to, end)
                    if (e <= s) continue
                    val n = (e - s).toInt()
                    if (slice.size < n * usedChannels) slice = FloatArray(n * usedChannels)
                    val first = (s - position).toInt()
                    if (usedChannels == channels) {
                        System.arraycopy(samples, first * channels, slice, 0, n * channels)
                    } else {
                        for (i in 0 until n) for (c in 0 until usedChannels) slice[i * usedChannels + c] = samples[(first + i) * channels + c]
                    }
                    enc.write(slice, n)
                }
                position = end
            }
            encoder?.close() ?: throw IOException("No sound in ${source.name}")
            return target
        } catch (e: Throwable) {
            encoder?.discard()
            target.delete()
            throw e
        }
    }
}
