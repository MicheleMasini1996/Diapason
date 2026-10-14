package it.michele.diapason.audio.edit

import android.util.Log
import it.michele.diapason.audio.decodeAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The picture of a recording for the cut editor: the loudest point of every 1/[PER_SECOND] of a
 * second, so a cut can be placed to a tenth of a second when zoomed in, and the exact length.
 */
class DetailedWaveform(val peaks: FloatArray, val durationMs: Long) {

    /** The loudest peak between [fromMs] and [toMs] (0..1). */
    fun peak(fromMs: Double, toMs: Double): Float {
        val a = (fromMs * PER_SECOND / 1000).toInt().coerceIn(0, peaks.size)
        val b = (toMs * PER_SECOND / 1000).toInt().coerceIn(a, peaks.size)
        if (a == b) return if (a < peaks.size) peaks[a] else 0f
        var m = 0f
        for (i in a until b) if (peaks[i] > m) m = peaks[i]
        return m
    }

    companion object {
        const val PER_SECOND = 50
        private const val MAGIC = 0x44575631 // "DWV1"
        private const val TAG = "DetailedWaveform"

        /** Read from [cache], or worked out from [audio] (a few seconds per 10 minutes) and cached. */
        suspend fun load(audio: File, cache: File, expectedMs: Long, onProgress: (Float) -> Unit = {}): DetailedWaveform? =
            withContext(Dispatchers.Default) {
                readCache(cache)?.let { return@withContext it }
                var peaks = FloatArray(maxOf(1024L, expectedMs * PER_SECOND / 1000 + 64).toInt())
                var count = 0
                var position = 0L
                var sampleRate = 0
                var bucket = 0
                var loudest = 0f
                fun store() {
                    if (bucket >= peaks.size) peaks = peaks.copyOf(maxOf(bucket + 1, peaks.size * 2))
                    peaks[bucket] = loudest
                    count = maxOf(count, bucket + 1)
                }
                try {
                    decodeAudio(audio) { samples, frames, channels, rate ->
                        sampleRate = rate
                        for (f in 0 until frames) {
                            val b = ((position + f) * PER_SECOND / rate).toInt()
                            if (b != bucket) {
                                store()
                                bucket = b
                                loudest = 0f
                            }
                            for (c in 0 until channels) {
                                val v = abs(samples[f * channels + c])
                                if (v > loudest) loudest = v
                            }
                        }
                        position += frames
                        if (expectedMs > 0) onProgress((position * 1000f / rate / expectedMs).coerceAtMost(1f))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot read ${audio.name}", e)
                    return@withContext null
                }
                if (sampleRate == 0) return@withContext null
                store()
                // Square root: quiet talk stays visible next to the loud music.
                var top = 0f
                for (i in 0 until count) if (peaks[i] > top) top = peaks[i]
                if (top <= 0f) top = 1f
                val wave = DetailedWaveform(FloatArray(count) { sqrt(peaks[it] / top) }, position * 1000 / sampleRate)
                try {
                    DataOutputStream(cache.outputStream().buffered()).use { out ->
                        out.writeInt(MAGIC)
                        out.writeLong(wave.durationMs)
                        out.writeInt(wave.peaks.size)
                        wave.peaks.forEach { out.writeFloat(it) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot cache the waveform", e)
                }
                wave
            }

        private fun readCache(cache: File): DetailedWaveform? = try {
            if (!cache.exists()) null else DataInputStream(cache.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) return null
                val duration = input.readLong()
                DetailedWaveform(FloatArray(input.readInt()) { input.readFloat() }, duration)
            }
        } catch (e: Exception) {
            null
        }
    }
}
