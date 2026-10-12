package it.michele.diapason.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Complex FFT for sizes of the form m × 2^p with a small odd m (the separation model uses
 * 7680 = 15 × 512). Cooley–Tukey split: m FFTs of size 2^p, twiddles, then 2^p small DFTs of
 * size m. Unnormalised in both directions. Not thread-safe (internal scratch buffers).
 */
class FactorFft(val size: Int) {
    private val m: Int
    private val n2: Int

    init {
        var odd = size
        while (odd % 2 == 0) odd /= 2
        m = odd
        n2 = size / odd
        require(m <= 63) { "size must be a small odd number times a power of two" }
    }

    private val radix2 = Radix2Fft(n2)
    private val subRe = FloatArray(size)
    private val subIm = FloatArray(size)
    // W_N^(n1 * k2) and W_m^(n1 * k1)
    private val twRe = FloatArray(size)
    private val twIm = FloatArray(size)
    private val dftRe = FloatArray(m * m)
    private val dftIm = FloatArray(m * m)

    init {
        for (n1 in 0 until m) for (k2 in 0 until n2) {
            val a = -2.0 * PI * n1 * k2 / size
            twRe[n1 * n2 + k2] = cos(a).toFloat()
            twIm[n1 * n2 + k2] = sin(a).toFloat()
        }
        for (n1 in 0 until m) for (k1 in 0 until m) {
            val a = -2.0 * PI * ((n1 * k1) % m) / m
            dftRe[n1 * m + k1] = cos(a).toFloat()
            dftIm[n1 * m + k1] = sin(a).toFloat()
        }
    }

    /** Forward transform in place (e^{−2πi kn/N}). */
    fun forward(re: FloatArray, im: FloatArray) {
        if (m == 1) {
            radix2.transform(re, im, inverse = false)
            return
        }
        // 1. m interleaved subsequences x[m·j + n1], each transformed with the radix-2 FFT.
        for (n1 in 0 until m) {
            val base = n1 * n2
            for (j in 0 until n2) {
                subRe[base + j] = re[m * j + n1]
                subIm[base + j] = im[m * j + n1]
            }
            radix2.transform(subRe, subIm, inverse = false, offset = base)
            // 2. Twiddle factors.
            for (k2 in 0 until n2) {
                val i = base + k2
                val r = subRe[i]
                val q = subIm[i]
                subRe[i] = r * twRe[i] - q * twIm[i]
                subIm[i] = r * twIm[i] + q * twRe[i]
            }
        }
        // 3. Size-m DFTs across the subsequences: X[k2 + n2·k1].
        for (k2 in 0 until n2) {
            for (k1 in 0 until m) {
                var sr = 0f
                var si = 0f
                for (n1 in 0 until m) {
                    val r = subRe[n1 * n2 + k2]
                    val q = subIm[n1 * n2 + k2]
                    val wr = dftRe[n1 * m + k1]
                    val wi = dftIm[n1 * m + k1]
                    sr += r * wr - q * wi
                    si += r * wi + q * wr
                }
                re[k2 + n2 * k1] = sr
                im[k2 + n2 * k1] = si
            }
        }
    }

    /** Inverse transform in place, without the 1/N factor. */
    fun inverse(re: FloatArray, im: FloatArray) {
        for (i in 0 until size) im[i] = -im[i]
        forward(re, im)
        for (i in 0 until size) im[i] = -im[i]
    }
}

/** In-place radix-2 complex FFT on a slice of the arrays. */
internal class Radix2Fft(private val n: Int) {
    private val cosTable = FloatArray(maxOf(1, n / 2))
    private val sinTable = FloatArray(maxOf(1, n / 2))
    private val bitReverse = IntArray(n)

    init {
        require(n > 0 && n and (n - 1) == 0)
        for (i in 0 until n / 2) {
            cosTable[i] = cos(2 * PI * i / n).toFloat()
            sinTable[i] = sin(2 * PI * i / n).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(n)
        for (i in 0 until n) bitReverse[i] = if (bits == 0) 0 else Integer.reverse(i) ushr (32 - bits)
    }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean, offset: Int = 0) {
        for (i in 0 until n) {
            val j = bitReverse[i]
            if (j > i) {
                var t = re[offset + i]; re[offset + i] = re[offset + j]; re[offset + j] = t
                t = im[offset + i]; im[offset + i] = im[offset + j]; im[offset + j] = t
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
                    val a = offset + j
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    k += step
                }
                start += size
            }
            size *= 2
        }
    }
}
