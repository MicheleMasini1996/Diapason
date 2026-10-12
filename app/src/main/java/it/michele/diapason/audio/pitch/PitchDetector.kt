package it.michele.diapason.audio.pitch

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One analysis result. [frequency] is NaN when no clear pitch was found. */
data class PitchResult(
    val frequency: Double,
    /** 0..1: how periodic the sound is. A clean note is above 0.9; noise is low. */
    val clarity: Double,
    /** Loudness of the window in dBFS (0 = full scale, -60 = very quiet). */
    val levelDb: Double,
) {
    val hasPitch: Boolean get() = !frequency.isNaN()
}

/**
 * Pitch detector based on the McLeod Pitch Method (MPM).
 *
 * In short: it compares the sound with a delayed copy of itself. When the delay equals one period
 * of the note, the two copies match well (a peak of the "NSDF" curve). The first strong peak
 * gives the period, and frequency = sampleRate / period.
 *
 * Accuracy tricks:
 *  - parabolic interpolation finds the peak between two samples;
 *  - the period is then refined with a later peak (k periods away), which divides the error by k.
 *
 * Not thread-safe: use one instance per audio thread.
 */
class PitchDetector(
    private val sampleRate: Int,
    private val windowSize: Int,
    private val minFrequency: Double = 27.0,
    private val maxFrequency: Double = 4200.0,
) {
    private val fftSize = Integer.highestOneBit(windowSize * 2 - 1) shl 1
    private val fft = Fft(fftSize)
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val nsdf = FloatArray(windowSize)

    /** Peak-picking threshold, as a fraction of the highest peak (0.93 is the value from the MPM paper). */
    var peakThreshold = 0.93

    fun detect(samples: FloatArray): PitchResult {
        require(samples.size >= windowSize)

        var energy = 0.0
        var mean = 0.0
        for (i in 0 until windowSize) mean += samples[i]
        mean /= windowSize
        for (i in 0 until windowSize) {
            val v = samples[i] - mean
            energy += v * v
        }
        val rms = sqrt(energy / windowSize)
        val levelDb = if (rms > 0) 20 * log10(rms) else -120.0
        if (rms < 1e-6) return PitchResult(Double.NaN, 0.0, levelDb)

        computeNsdf(samples, mean.toFloat())

        val maxTau = min(windowSize - 2, (sampleRate / minFrequency).toInt())
        val minTau = max(2, floor(sampleRate / maxFrequency).toInt())

        val tau = pickPeak(minTau, maxTau) ?: return PitchResult(Double.NaN, 0.0, levelDb)
        val (period, clarity) = refine(tau, maxTau)
        return PitchResult(sampleRate / period, clarity, levelDb)
    }

    /** Normalised square difference function, computed with an FFT autocorrelation. */
    private fun computeNsdf(samples: FloatArray, mean: Float) {
        for (i in 0 until fftSize) {
            re[i] = if (i < windowSize) samples[i] - mean else 0f
            im[i] = 0f
        }
        fft.transform(re, im, inverse = false)
        for (i in 0 until fftSize) {
            re[i] = re[i] * re[i] + im[i] * im[i]
            im[i] = 0f
        }
        fft.transform(re, im, inverse = true)
        // re[tau] is now fftSize * autocorrelation(tau).

        val scale = 1.0 / fftSize
        var m = 2.0 * re[0] * scale
        for (tau in 0 until windowSize) {
            if (tau > 0) {
                val a = samples[tau - 1] - mean
                val b = samples[windowSize - tau] - mean
                m -= (a * a + b * b)
            }
            val r = re[tau] * scale
            nsdf[tau] = if (m > 1e-12) (2.0 * r / m).toFloat() else 0f
        }
    }

    /** MPM peak picking: first "key maximum" above threshold × highest maximum. */
    private fun pickPeak(minTau: Int, maxTau: Int): Int? {
        val peaks = ArrayList<Int>(16)
        var tau = 1
        // Skip the main lobe around tau = 0.
        while (tau < maxTau && nsdf[tau] > 0) tau++
        var bestInLobe = -1
        while (tau < maxTau) {
            val v = nsdf[tau]
            if (v > 0) {
                if (bestInLobe < 0 || v > nsdf[bestInLobe]) bestInLobe = tau
            } else if (bestInLobe >= 0) {
                peaks.add(bestInLobe)
                bestInLobe = -1
            }
            tau++
        }
        if (bestInLobe >= 0) peaks.add(bestInLobe)

        val valid = peaks.filter { it >= minTau && it < maxTau && nsdf[it] > 0 }
        if (valid.isEmpty()) return null
        val highest = valid.maxOf { nsdf[it] }
        if (highest < MIN_CLARITY) return null
        val threshold = peakThreshold * highest
        return valid.first { nsdf[it] >= threshold }
    }

    /** Sub-sample period, refined with the farthest reliable multiple of the period. */
    private fun refine(tau: Int, maxTau: Int): Pair<Double, Double> {
        val (p1, clarity) = interpolate(tau)
        var period = p1
        val limit = min(windowSize / 2, maxTau * 4).coerceAtMost(windowSize - 3)
        var k = floor(limit / p1).toInt()
        while (k >= 2) {
            val guess = (p1 * k).toInt()
            var best = -1
            for (t in max(2, guess - 2)..min(windowSize - 3, guess + 3)) {
                if (nsdf[t] > nsdf[t - 1] && nsdf[t] >= nsdf[t + 1] && (best < 0 || nsdf[t] > nsdf[best])) best = t
            }
            if (best > 0 && nsdf[best] > clarity * 0.85) {
                val (pk, _) = interpolate(best)
                val candidate = pk / k
                // Accept only if consistent with the first estimate (guards against wrong peaks).
                if (abs(candidate - p1) < 0.5) {
                    period = candidate
                    break
                }
            }
            k--
        }
        return period to clarity.toDouble().coerceIn(0.0, 1.0)
    }

    private fun interpolate(tau: Int): Pair<Double, Float> {
        if (tau <= 0 || tau >= windowSize - 1) return tau.toDouble() to nsdf[tau]
        val a = nsdf[tau - 1]
        val b = nsdf[tau]
        val c = nsdf[tau + 1]
        val denom = a - 2 * b + c
        if (abs(denom) < 1e-12) return tau.toDouble() to b
        val delta = 0.5 * (a - c) / denom
        val peak = b - 0.25 * (a - c) * delta
        return (tau + delta) to peak.toFloat()
    }

    companion object {
        /** Below this, no peak counts as a note. */
        const val MIN_CLARITY = 0.5f
    }
}

/** Small in-place radix-2 complex FFT with precomputed twiddle factors. */
internal class Fft(private val n: Int) {
    private val cosTable = FloatArray(n / 2)
    private val sinTable = FloatArray(n / 2)
    private val bitReverse = IntArray(n)

    init {
        require(n > 0 && n and (n - 1) == 0) { "FFT size must be a power of two" }
        for (i in 0 until n / 2) {
            cosTable[i] = cos(2 * Math.PI * i / n).toFloat()
            sinTable[i] = sin(2 * Math.PI * i / n).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) bitReverse[i] = Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        for (i in 0 until n) {
            val j = bitReverse[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        val sign = if (inverse) 1f else -1f
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var start = 0
            while (start < n) {
                var k = 0
                for (j in start until start + half) {
                    val wr = cosTable[k]
                    val wi = sign * sinTable[k]
                    val l = j + half
                    val tr = re[l] * wr - im[l] * wi
                    val ti = re[l] * wi + im[l] * wr
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}
