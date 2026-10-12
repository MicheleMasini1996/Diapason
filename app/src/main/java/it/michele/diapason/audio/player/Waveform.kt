package it.michele.diapason.audio.player

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Builds the small "picture" of a song (peak level per slice) shown above the player controls.
 * Results are cached on disk, so each song is decoded only once.
 */
object Waveform {
    const val BUCKETS = 1000
    private const val TAG = "Waveform"

    suspend fun load(audio: File, cache: File): FloatArray? = withContext(Dispatchers.Default) {
        readCache(cache)?.let { return@withContext it }
        val peaks = decode(audio) ?: return@withContext null
        try {
            DataOutputStream(cache.outputStream().buffered()).use { out ->
                out.writeInt(peaks.size)
                peaks.forEach { out.writeFloat(it) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot cache waveform", e)
        }
        peaks
    }

    private fun readCache(cache: File): FloatArray? = try {
        if (!cache.exists()) null else DataInputStream(cache.inputStream().buffered()).use { input ->
            FloatArray(input.readInt()) { input.readFloat() }
        }
    } catch (e: Exception) {
        null
    }

    /** Decodes with Android's decoders; returns null for formats they do not support. */
    private suspend fun decode(file: File): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            if (!format.containsKey(MediaFormat.KEY_DURATION)) return null
            val durationUs = format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: return null
            extractor.selectTrack(track)

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            val peaks = FloatArray(BUCKETS)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var channels = format.getIntegerOr(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var rate = format.getIntegerOr(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var isFloat = false

            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = codec.outputFormat
                        channels = out.getIntegerOr(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        rate = out.getIntegerOr(MediaFormat.KEY_SAMPLE_RATE, rate)
                        isFloat = out.getIntegerOr(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) ==
                            AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outIndex)!!.order(ByteOrder.nativeOrder())
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        accumulate(buffer, isFloat, channels, rate, info.presentationTimeUs, durationUs, peaks)
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
            return normalise(peaks)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.i(TAG, "No waveform for ${file.name}: ${e.message}")
            return null
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            codec?.release()
            extractor.release()
        }
    }

    private fun accumulate(
        buffer: java.nio.ByteBuffer,
        isFloat: Boolean,
        channels: Int,
        rate: Int,
        startUs: Long,
        durationUs: Long,
        peaks: FloatArray,
    ) {
        val usPerFrame = 1_000_000.0 / rate
        if (isFloat) {
            val samples = buffer.asFloatBuffer()
            val frames = samples.remaining() / channels
            for (f in 0 until frames) {
                val bucket = bucketOf(startUs + f * usPerFrame, durationUs)
                var m = peaks[bucket]
                for (c in 0 until channels) m = max(m, abs(samples.get(f * channels + c)))
                peaks[bucket] = m
            }
        } else {
            val samples = buffer.asShortBuffer()
            val frames = samples.remaining() / channels
            for (f in 0 until frames) {
                val bucket = bucketOf(startUs + f * usPerFrame, durationUs)
                var m = peaks[bucket]
                for (c in 0 until channels) m = max(m, abs(samples.get(f * channels + c) / 32768f))
                peaks[bucket] = m
            }
        }
    }

    private fun bucketOf(timeUs: Double, durationUs: Long): Int =
        (timeUs / durationUs * BUCKETS).toInt().coerceIn(0, BUCKETS - 1)

    /** Scales to 0..1 and lifts quiet parts a little (square root), so soft passages stay visible. */
    private fun normalise(peaks: FloatArray): FloatArray {
        val top = peaks.maxOrNull()?.takeIf { it > 0f } ?: return peaks
        return FloatArray(peaks.size) { sqrt(peaks[it] / top) }
    }

    private fun MediaFormat.getIntegerOr(key: String, default: Int) =
        if (containsKey(key)) getInteger(key) else default
}
