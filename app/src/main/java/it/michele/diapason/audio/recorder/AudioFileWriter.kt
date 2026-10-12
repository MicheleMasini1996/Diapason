package it.michele.diapason.audio.recorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/** File formats the recorder can write. */
enum class RecordingFormat(val extension: String, val mimeType: String, val label: String) {
    /** Lossless, about 10 MB per stereo minute; still playable if the app is killed mid-recording. */
    FLAC("flac", "audio/flac", "FLAC"),

    /** Compressed AAC, about 2 MB per stereo minute. */
    M4A("m4a", "audio/mp4", "M4A"),
}

/** Receives the recorded audio and turns it into a file. Used from one thread. */
interface AudioFileWriter {
    /** Adds [frames] interleaved float samples (−1..1). */
    fun write(samples: FloatArray, frames: Int)

    /** Finishes and closes the file. */
    fun close()

    /** Closes and deletes the file. */
    fun discard()

    companion object {
        fun create(format: RecordingFormat, file: File, sampleRate: Int, channels: Int): AudioFileWriter =
            when (format) {
                RecordingFormat.FLAC -> FlacEncoder(file, sampleRate, channels, bitsPerSample = 24)
                RecordingFormat.M4A -> AacFileWriter(file, sampleRate, channels)
            }
    }
}

/** AAC in an .m4a file, with Android's own encoder. */
class AacFileWriter(private val file: File, private val sampleRate: Int, private val channels: Int) : AudioFileWriter {

    private val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var framesQueued = 0L
    private val info = MediaCodec.BufferInfo()

    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 2) 256_000 else 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    override fun write(samples: FloatArray, frames: Int) {
        var done = 0
        while (done < frames) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) {
                drain(endOfStream = false)
                continue
            }
            val buffer = codec.getInputBuffer(index)!!
            val n = minOf(frames - done, buffer.capacity() / (2 * channels))
            val shorts = buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
            for (i in 0 until n * channels) {
                shorts.put((samples[done * channels + i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
            codec.queueInputBuffer(index, 0, n * channels * 2, framesQueued * 1_000_000L / sampleRate, 0)
            framesQueued += n
            done += n
            drain(endOfStream = false)
        }
    }

    override fun close() {
        var index: Int
        do {
            index = codec.dequeueInputBuffer(10_000)
            if (index < 0) drain(endOfStream = false)
        } while (index < 0)
        codec.queueInputBuffer(index, 0, 0, framesQueued * 1_000_000L / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(endOfStream = true)
        release()
    }

    override fun discard() {
        runCatching { release() }
        file.delete()
    }

    private fun drain(endOfStream: Boolean) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)!!
                    val isConfig = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!isConfig && info.size > 0 && track >= 0) muxer.writeSampleData(track, buffer, info)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> if (!endOfStream) return
            }
        }
    }

    private fun release() {
        runCatching { codec.stop() }
        codec.release()
        if (track >= 0) runCatching { muxer.stop() }
        muxer.release()
    }
}
