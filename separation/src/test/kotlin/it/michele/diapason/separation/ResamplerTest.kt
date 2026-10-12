package it.michele.diapason.separation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerTest {

    /** Amplitude of [freq] in [x] (single-bin DFT). */
    private fun amplitude(x: FloatArray, freq: Double, rate: Int): Double {
        var re = 0.0
        var im = 0.0
        for (i in x.indices) {
            re += x[i] * cos(2 * PI * freq * i / rate)
            im -= x[i] * sin(2 * PI * freq * i / rate)
        }
        return 2 * sqrt(re * re + im * im) / x.size
    }

    private fun convert(input: FloatArray, from: Int, to: Int, block: Int): FloatArray {
        val r = Resampler(from, to, 1)
        val out = ArrayList<Float>()
        var i = 0
        while (i < input.size) {
            val n = minOf(block, input.size - i)
            r.process(input.copyOfRange(i, i + n), n) { buf, count -> for (k in 0 until count) out.add(buf[k]) }
            i += n
        }
        r.flush { buf, count -> for (k in 0 until count) out.add(buf[k]) }
        return out.toFloatArray()
    }

    @Test
    fun keepsPitchLevelAndLength() {
        val from = 48_000
        val to = 44_100
        val input = FloatArray(from * 2) { (0.5 * sin(2 * PI * 1_000 * it / from)).toFloat() }
        val out = convert(input, from, to, block = 4_000)
        assertEquals(input.size.toDouble() * to / from, out.size.toDouble(), 2.0)
        val middle = out.copyOfRange(10_000, 10_000 + to / 2)
        assertEquals(0.5, amplitude(middle, 1_000.0, to), 0.005)
        // Nothing left at a nearby wrong frequency.
        assertTrue(amplitude(middle, 1_088.0, to) < 0.01)
    }

    @Test
    fun removesWhatTheLowerRateCannotHold() {
        // 23 kHz exists at 48 kHz but not at 44.1 kHz: it must be filtered, not folded back.
        val from = 48_000
        val input = FloatArray(from) { (0.5 * sin(2 * PI * 23_000 * it / from)).toFloat() }
        val out = convert(input, from, 44_100, block = 1_000)
        val middle = out.copyOfRange(5_000, 25_000)
        val rms = sqrt(middle.sumOf { (it * it).toDouble() } / middle.size)
        assertTrue("rms $rms", rms < 0.01)
    }

    @Test
    fun blockSizeDoesNotMatter() {
        val input = FloatArray(30_000) { (0.3 * sin(it * 0.01) + 0.2 * cos(it * 0.07)).toFloat() }
        val a = convert(input, 32_000, 44_100, block = 777)
        val b = convert(input, 32_000, 44_100, block = 30_000)
        assertEquals(a.size, b.size)
        for (i in a.indices) assertTrue(abs(a[i] - b[i]) < 1e-6)
    }
}
