package it.michele.diapason.separation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class SeparatorMathTest {

    private fun naiveDft(re: DoubleArray, im: DoubleArray): Pair<DoubleArray, DoubleArray> {
        val n = re.size
        val outRe = DoubleArray(n)
        val outIm = DoubleArray(n)
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (j in 0 until n) {
                val a = -2 * PI * ((k.toLong() * j) % n) / n
                sr += re[j] * cos(a) - im[j] * sin(a)
                si += re[j] * sin(a) + im[j] * cos(a)
            }
            outRe[k] = sr
            outIm[k] = si
        }
        return outRe to outIm
    }

    private fun checkFft(size: Int) {
        val random = Random(size.toLong())
        val re = DoubleArray(size) { random.nextGaussian() }
        val im = DoubleArray(size) { random.nextGaussian() }
        val (eRe, eIm) = naiveDft(re, im)
        val fRe = FloatArray(size) { re[it].toFloat() }
        val fIm = FloatArray(size) { im[it].toFloat() }
        FactorFft(size).forward(fRe, fIm)
        var err = 0.0
        var mag = 0.0
        for (k in 0 until size) {
            err += (fRe[k] - eRe[k]).let { it * it } + (fIm[k] - eIm[k]).let { it * it }
            mag += eRe[k] * eRe[k] + eIm[k] * eIm[k]
        }
        assertTrue("size $size relative error ${err / mag}", err / mag < 1e-10)
    }

    @Test
    fun fftMatchesTheDefinition() {
        checkFft(240) // 15 × 16
        checkFft(512) // pure power of two
        checkFft(7680) // the model's size
    }

    @Test
    fun stftThenInverseGivesTheSameSound() {
        val c = MdxConfig()
        val stft = MdxStft(c)
        // Below the model's highest bin (~17.6 kHz), the round trip must be transparent.
        val left = FloatArray(c.chunk) { (0.3 * sin(2 * PI * 440 * it / 44_100) + 0.1 * sin(2 * PI * 5_000 * it / 44_100)).toFloat() }
        val right = FloatArray(c.chunk) { (0.2 * cos(2 * PI * 1_234 * it / 44_100)).toFloat() }
        val spec = FloatArray(c.tensorSize)
        stft.forward(left, right, spec)
        val l2 = FloatArray(c.chunk)
        val r2 = FloatArray(c.chunk)
        stft.inverse(spec, l2, r2)
        // The chunk edges (reflect padding, band limit) are only context: the separator discards them.
        for (i in c.trim until c.chunk - c.trim) {
            assertEquals(left[i], l2[i], 2e-4f)
            assertEquals(right[i], r2[i], 2e-4f)
        }
    }

    @Test
    fun voicePlusBaseIsTheMixAcrossChunks() {
        val c = MdxConfig()
        val frames = c.generated * 2 + 12_345 // three chunks, the last one partial
        // Smooth fade-in and fade-out: an abrupt start or end contains frequencies above the model's range.
        fun fade(i: Int) = minOf(1.0, i / 4_000.0, (frames - i) / 4_000.0).let { it * it }
        val left = FloatArray(frames) { (0.3 * fade(it) * sin(2 * PI * 330 * it / 44_100)).toFloat() }
        val right = FloatArray(frames) { (0.3 * fade(it) * sin(2 * PI * 220 * it / 44_100)).toFloat() }
        // A fake "model" that calls everything voice: the voice must come back as the mix.
        val separator = VocalSeparator(c.copy(compensate = 1f)) { input, output -> input.copyInto(output) }
        val voc = ArrayList<Float>()
        val base = ArrayList<Float>()
        val ok = separator.separate(FloatArraySource(left, right), { vl, _, bl, _, n ->
            for (i in 0 until n) {
                voc.add(vl[i])
                base.add(bl[i])
            }
        })
        assertTrue(ok)
        assertEquals(frames, voc.size)
        for (i in 0 until frames) {
            assertEquals(left[i], voc[i], 3e-4f)
            assertTrue(abs(base[i]) < 3e-4f)
        }
    }
}
