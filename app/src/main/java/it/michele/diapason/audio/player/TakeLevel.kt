package it.michele.diapason.audio.player

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * How much louder a take is played over the song. Takes are recorded raw (no automatic gain), so
 * they are often far quieter than the mastered song. The singing level (the loud part: louder
 * than 90% of the 50 ms windows) is brought to [TARGET_DB], about a lead voice's level in a song,
 * but only as far as the loudest 1% of windows allow before passing [PEAK_DB]; those few are
 * softened by [limit] instead of clipping. Never quieter than recorded, never more than +24 dB.
 */
object TakeLevel {

    const val TARGET_DB = -16.0
    const val PEAK_DB = -3.0
    const val MAX_GAIN_DB = 24.0
    private const val WINDOW_SECONDS = 0.05
    private const val SILENCE_DB = -60.0
    private const val KNEE = 0.8f

    data class Level(val singingDb: Double, val peakDb: Double, val gainDb: Double) {
        val gain: Float get() = 10.0.pow(gainDb / 20).toFloat()
    }

    /** Measures the first [size] mono [samples] at [rate] and the gain they need. */
    fun measure(samples: FloatArray, rate: Int, size: Int = samples.size): Level {
        val window = (rate * WINDOW_SECONDS).toInt().coerceAtLeast(1)
        val count = size / window
        val rms = DoubleArray(count)
        val peaks = DoubleArray(count)
        for (w in 0 until count) {
            var sum = 0.0
            var peak = 0f
            for (i in w * window until (w + 1) * window) {
                val s = samples[i]
                sum += s * s
                if (abs(s) > peak) peak = abs(s)
            }
            rms[w] = sqrt(sum / window)
            peaks[w] = peak.toDouble()
        }
        // Silence (pauses between phrases) does not count towards the singing level.
        val sounding = rms.filter { toDb(it) > SILENCE_DB }.sorted()
        if (sounding.isEmpty()) return Level(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, 0.0)
        peaks.sort()
        val singingDb = toDb(sounding[(sounding.size * 0.9).toInt().coerceAtMost(sounding.size - 1)])
        val peakDb = toDb(peaks[(count * 0.99).toInt().coerceAtMost(count - 1)])
        val gainDb = minOf(TARGET_DB - singingDb, PEAK_DB - peakDb, MAX_GAIN_DB).coerceAtLeast(0.0)
        return Level(singingDb, peakDb, gainDb)
    }

    /** Leaves quieter samples alone and bends the rare loudest ones towards full scale, never past it. */
    fun limit(x: Float): Float {
        val a = abs(x)
        if (a <= KNEE) return x
        val bent = KNEE + (1 - KNEE) * tanh((a - KNEE) / (1 - KNEE))
        return if (x < 0) -bent else bent
    }

    private fun toDb(x: Double) = 20 * log10(x)
}
