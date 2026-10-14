package it.michele.diapason.audio.mic

import android.util.Log
import it.michele.diapason.audio.decodeAudio
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.audio.pitch.PitchResult
import it.michele.diapason.library.TrimRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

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

    /** The notes of the [kept] parts only, one after the other: the track of the cut file. */
    fun cut(kept: List<TrimRange>): PitchTrack {
        fun index(ms: Long) = (ms / 1000.0 / hopSeconds).roundToInt().coerceIn(0, hz.size)
        val parts = kept.map { index(it.startMs) until index(it.endMs) }
        val out = FloatArray(parts.sumOf { it.count() })
        var k = 0
        for (range in parts) for (i in range) out[k++] = hz[i]
        return PitchTrack(hopSeconds, out)
    }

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
            var analyzer: StreamingPitchAnalyzer? = null
            var rate = 0
            val values = ArrayList<Float>()
            var picked = FloatArray(0)
            try {
                decodeAudio(audio) { samples, frames, channels, sampleRate ->
                    val a = analyzer ?: StreamingPitchAnalyzer(sampleRate, hop = hopFor(sampleRate)).also {
                        analyzer = it
                        rate = sampleRate
                    }
                    val used = only?.takeIf { it.last < channels } ?: 0 until channels
                    val n = used.count()
                    if (picked.size < frames * n) picked = FloatArray(frames * n)
                    var k = 0
                    for (f in 0 until frames) for (c in used) picked[k++] = samples[f * channels + c]
                    a.push(picked, frames, n) { r -> values.add(if (StreamingPitchAnalyzer.isVoiced(r)) r.frequency.toFloat() else Float.NaN) }
                }
            } catch (e: IOException) {
                Log.w("PitchTrack", "Cannot analyse ${audio.name}", e)
                return@withContext null
            }
            val a = analyzer ?: return@withContext null
            PitchTrack(a.hop.toDouble() / rate, values.toFloatArray())
        }

        /** ≈ 10.7 ms whatever the sample rate. */
        fun hopFor(sampleRate: Int) = if (sampleRate >= 88_200) 1024 else 512
    }
}
