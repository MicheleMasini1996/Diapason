package it.michele.diapason.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import it.michele.diapason.audio.recorder.FlacReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.nio.ByteOrder

/**
 * Reads a whole audio file as blocks of interleaved float samples (−1..1), calling [block] with
 * (samples, frames, channels, sampleRate). FLAC goes through our own reader (some phones'
 * decoders return silence for 4-channel files); other formats through the phone's decoders.
 * Throws [IOException] when the file cannot be read.
 */
suspend fun decodeAudio(file: File, block: (FloatArray, Int, Int, Int) -> Unit) {
    if (file.extension.equals("flac", ignoreCase = true)) {
        try {
            decodeFlac(file, block)
            return
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("AudioDecoding", "Own FLAC reader failed on ${file.name}, trying the phone's decoder", e)
        }
    }
    decodeWithCodec(file.name, { it.setDataSource(file.path) }, block)
}

/**
 * Like [decodeAudio], for a file packed in the app's assets (stored uncompressed in the APK, as
 * Android does for ogg and mp3).
 */
suspend fun decodeAsset(context: Context, path: String, block: (FloatArray, Int, Int, Int) -> Unit) {
    context.assets.openFd(path).use { fd ->
        decodeWithCodec(path, { it.setDataSource(fd.fileDescriptor, fd.startOffset, fd.length) }, block)
    }
}

private suspend fun decodeFlac(file: File, block: (FloatArray, Int, Int, Int) -> Unit) = FlacReader(file).use { flac ->
    val scale = 1f / (1L shl (flac.bitsPerSample - 1))
    var buffer = FloatArray(0)
    while (true) {
        currentCoroutineContext().ensureActive()
        val n = flac.readFrame()
        if (n == 0) break
        val channels = flac.samples.size
        if (buffer.size < n * channels) buffer = FloatArray(n * channels)
        var k = 0
        for (i in 0 until n) for (c in 0 until channels) buffer[k++] = flac.samples[c][i] * scale
        block(buffer, n, channels, flac.sampleRate)
    }
}

private suspend fun decodeWithCodec(
    name: String,
    setSource: (MediaExtractor) -> Unit,
    block: (FloatArray, Int, Int, Int) -> Unit,
) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        setSource(extractor)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("No audio in $name")
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
            configure(format, null, null, 0)
            start()
        }
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var isFloat = false
        var buffer = FloatArray(0)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!inputDone) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = codec.outputFormat
                rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                isFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                continue
            }
            if (o < 0) continue
            val out = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
            val bytes = if (isFloat) 4 else 2
            val samples = info.size / bytes
            if (samples > 0) {
                if (buffer.size < samples) buffer = FloatArray(samples)
                for (k in 0 until samples) {
                    val p = info.offset + k * bytes
                    buffer[k] = if (isFloat) out.getFloat(p) else out.getShort(p) / 32768f
                }
                block(buffer, samples / channels, channels, rate)
            }
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } catch (e: Exception) {
        if (e is CancellationException || e is IOException) throw e
        throw IOException("Cannot decode $name", e)
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}
