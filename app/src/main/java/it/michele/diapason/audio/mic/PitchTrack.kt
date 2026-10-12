package it.michele.diapason.audio.mic

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.audio.pitch.PitchResult
import it.michele.diapason.audio.recorder.FlacReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteOrder
import kotlin.coroutines.coroutineContext

/**
 * Detects the pitch of a stream of audio blocks, one result every [hop] samples over a sliding
 * [windowSize] window (≈ 43 ms window, ≈ 11 ms hop at 48 kHz: the settings of the Voice screen).
 * Not thread-safe: one instance per audio thread.
 */
class StreamingPitchAnalyzer(
    sampleRate: Int,
    private val windowSize: Int = 2048,
    val hop: Int = 512,
) {
    private val detector = PitchDetector(sampleRate, windowSize, minFrequency = 60.0, maxFrequency = 1600.0)
    // Ring buffer: samples are written in place; the window is laid out in order only when analysed.
    private val ring = FloatArray(windowSize)
    private val window = FloatArray(windowSize)
    private var writePos = 0
    private var filled = 0
    private var sinceLast = 0

    /** Feeds interleaved samples; [onResult] runs for each completed hop. */
    fun push(samples: FloatArray, frames: Int, channels: Int, onResult: (PitchResult) -> Unit) {
        for (i in 0 until frames) {
            var mono = 0f
            for (c in 0 until channels) mono += samples[i * channels + c]
            ring[writePos] = mono / channels
            writePos = (writePos + 1) % windowSize
            if (filled < windowSize) filled++
            if (filled == windowSize && ++sinceLast >= hop) {
                sinceLast = 0
                // Oldest sample is at writePos.
                System.arraycopy(ring, writePos, window, 0, windowSize - writePos)
                System.arraycopy(ring, 0, window, windowSize - writePos, writePos)
                onResult(detector.detect(window))
            }
        }
    }

    fun reset() {
        writePos = 0
        filled = 0
        sinceLast = 0
    }

    companion object {
        /** A reading counts as a sung note above this clarity and loudness. */
        const val MIN_CLARITY = 0.7
        const val MIN_LEVEL_DB = -60.0

        fun isVoiced(r: PitchResult) = r.hasPitch && r.clarity >= MIN_CLARITY && r.levelDb >= MIN_LEVEL_DB
    }
}

/**
 * The notes of a recording over time: one frequency (Hz, NaN when silent) every [hopSeconds].
 * Saved next to the audio file as "<name>.pitch", so the notes can be shown during playback.
 */
class PitchTrack(val hopSeconds: Double, val hz: FloatArray) {

    val durationSeconds: Double get() = hz.size * hopSeconds

    fun save(file: File) {
        DataOutputStream(file.outputStream().buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeDouble(hopSeconds)
            out.writeInt(hz.size)
            hz.forEach { out.writeFloat(it) }
        }
    }

    companion object {
        private const val MAGIC = 0x44505431 // "DPT1"

        fun fileFor(audio: File) = File(audio.path + ".pitch")

        fun load(file: File): PitchTrack? = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) return null
                val hop = input.readDouble()
                PitchTrack(hop, FloatArray(input.readInt()) { input.readFloat() })
            }
        } catch (e: Exception) {
            null
        }

        /**
         * Analyses an audio file that has no saved track yet (e.g. recorded before this feature).
         * About a few seconds per minute of audio. [only] picks some channels, e.g. the voice
         * (channels 2 and 3) of a separated song; by default all channels are mixed.
         */
        suspend fun analyze(audio: File, only: IntRange? = null): PitchTrack? = withContext(Dispatchers.Default) {
            // FLAC is read by our own decoder: some phones' decoders return no sound for the
            // 4-channel file of a separated song.
            if (audio.extension.equals("flac", ignoreCase = true)) {
                try {
                    return@withContext analyzeFlac(audio, only)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w("PitchTrack", "Own FLAC reader failed on ${audio.name}, trying the phone's decoder", e)
                }
            }
            analyzeWithCodec(audio, only)
        }

        private suspend fun analyzeFlac(audio: File, only: IntRange?): PitchTrack = FlacReader(audio).use { flac ->
            val used = only?.takeIf { it.last < flac.channels } ?: 0 until flac.channels
            val analyzer = StreamingPitchAnalyzer(flac.sampleRate, hop = hopFor(flac.sampleRate))
            val scale = 1f / (1L shl (flac.bitsPerSample - 1))
            val values = ArrayList<Float>()
            var block = FloatArray(0)
            while (true) {
                coroutineContext.ensureActive()
                val n = flac.readFrame()
                if (n == 0) break
                if (block.size < n * used.count()) block = FloatArray(n * used.count())
                var k = 0
                for (i in 0 until n) for (c in used) block[k++] = flac.samples[c][i] * scale
                analyzer.push(block, n, used.count()) { r -> values.add(if (StreamingPitchAnalyzer.isVoiced(r)) r.frequency.toFloat() else Float.NaN) }
            }
            PitchTrack(analyzer.hop.toDouble() / flac.sampleRate, values.toFloatArray())
        }

        private suspend fun analyzeWithCodec(audio: File, only: IntRange?): PitchTrack? {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            try {
                extractor.setDataSource(audio.path)
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: return null
                val format = extractor.getTrackFormat(track)
                extractor.selectTrack(track)
                codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                    configure(format, null, null, 0)
                    start()
                }
                var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var isFloat = false
                var analyzer: StreamingPitchAnalyzer? = null
                val values = ArrayList<Float>()
                val block = FloatArray(4096 * 8)
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                while (true) {
                    coroutineContext.ensureActive()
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
                    val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    val a = analyzer ?: StreamingPitchAnalyzer(rate, hop = hopFor(rate)).also { analyzer = it }
                    val used = only?.takeIf { it.last < channels } ?: 0 until channels
                    val bytes = if (isFloat) 4 else 2
                    val frames = info.size / bytes / channels
                    var done = 0
                    while (done < frames) {
                        val n = minOf(frames - done, block.size / used.count())
                        var k = 0
                        for (f in done until done + n) {
                            for (c in used) {
                                val p = info.offset + (f * channels + c) * bytes
                                block[k++] = if (isFloat) buffer.getFloat(p) else buffer.getShort(p) / 32768f
                            }
                        }
                        a.push(block, n, used.count()) { r -> values.add(if (StreamingPitchAnalyzer.isVoiced(r)) r.frequency.toFloat() else Float.NaN) }
                        done += n
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                val hop = analyzer?.hop ?: hopFor(rate)
                return PitchTrack(hop.toDouble() / rate, values.toFloatArray())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                return null
            } finally {
                runCatching { codec?.stop() }
                codec?.release()
                extractor.release()
            }
        }

        /** ≈ 10.7 ms whatever the sample rate. */
        fun hopFor(sampleRate: Int) = if (sampleRate >= 88_200) 1024 else 512
    }
}
