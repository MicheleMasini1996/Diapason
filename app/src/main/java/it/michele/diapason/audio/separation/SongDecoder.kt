package it.michele.diapason.audio.separation

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import it.michele.diapason.separation.Resampler
import it.michele.diapason.separation.StereoSource
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/**
 * Decodes a song to raw stereo float at [targetRate] in a temporary file (about 85 MB for four
 * minutes), so the separator can read it piece by piece without holding it all in memory.
 * Mono becomes two equal channels; surround keeps front left/right.
 */
object SongDecoder {

    /** Returns the number of frames written. [onProgress] goes from 0 to 1. */
    suspend fun decodeToFile(song: File, target: File, targetRate: Int, onProgress: (Float) -> Unit): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val out = BufferedOutputStream(target.outputStream(), 1 shl 20)
        try {
            extractor.setDataSource(song.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("Nel file non c'è audio.")
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            codec = try {
                MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                    configure(format, null, null, 0)
                    start()
                }
            } catch (e: Exception) {
                throw IllegalStateException("Questo formato non si può separare: convertilo in mp3, m4a o flac.")
            }

            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var isFloat = false
            var resampler: Resampler? = null
            var frames = 0L
            val bytes = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            val stereo = FloatArray(16 * 1024)

            fun write(data: FloatArray, count: Int) {
                for (i in 0 until count * 2) {
                    if (!bytes.hasRemaining()) {
                        out.write(bytes.array(), 0, bytes.position())
                        bytes.clear()
                    }
                    bytes.putFloat(data[i])
                }
                frames += count
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val n = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(index, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, 10_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    isFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    continue
                }
                if (index < 0) continue
                val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val sampleCount = info.size / (if (isFloat) 4 else 2)
                val frameCount = sampleCount / channels
                var done = 0
                while (done < frameCount) {
                    val n = minOf(frameCount - done, stereo.size / 2)
                    for (i in 0 until n) {
                        val base = (done + i) * channels
                        val l = if (isFloat) buffer.getFloat(info.offset + base * 4) else buffer.getShort(info.offset + base * 2) / 32768f
                        val r = if (channels == 1) l else if (isFloat) buffer.getFloat(info.offset + (base + 1) * 4) else buffer.getShort(info.offset + (base + 1) * 2) / 32768f
                        stereo[i * 2] = l
                        stereo[i * 2 + 1] = r
                    }
                    if (rate == targetRate) {
                        write(stereo, n)
                    } else {
                        val rs = resampler ?: Resampler(rate, targetRate, 2).also { resampler = it }
                        rs.process(stereo, n) { data, count -> write(data, count) }
                    }
                    done += n
                }
                codec.releaseOutputBuffer(index, false)
                if (durationUs > 0) onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            resampler?.flush { data, count -> write(data, count) }
            out.write(bytes.array(), 0, bytes.position())
            return frames
        } finally {
            out.close()
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }
}

/** Reads the decoder's temporary file (stereo float) at any position; outside it is silence. */
class FileStereoSource(file: File, override val frames: Long) : StereoSource, AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private var bytes = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

    override fun read(start: Long, left: FloatArray, right: FloatArray, count: Int) {
        left.fill(0f, 0, count)
        right.fill(0f, 0, count)
        val from = maxOf(start, 0L)
        val to = minOf(start + count, frames)
        if (to <= from) return
        val n = (to - from).toInt()
        if (bytes.capacity() < n * 8) bytes = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
        bytes.clear()
        raf.seek(from * 8)
        raf.readFully(bytes.array(), 0, n * 8)
        val offset = (from - start).toInt()
        for (i in 0 until n) {
            left[offset + i] = bytes.getFloat(i * 8)
            right[offset + i] = bytes.getFloat(i * 8 + 4)
        }
    }

    override fun close() = raf.close()
}
