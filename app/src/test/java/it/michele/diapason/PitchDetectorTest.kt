package it.michele.diapason

import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.pitch.PitchDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class PitchDetectorTest {

    private val rate = 48_000

    private fun cents(found: Double, expected: Double) = abs(1200 * Math.log(found / expected) / Math.log(2.0))

    /** Sum of harmonics with the given amplitudes (index 0 = fundamental). */
    private fun tone(
        frequency: Double,
        size: Int,
        harmonics: DoubleArray = doubleArrayOf(1.0),
        noise: Double = 0.0,
        phase: Double = 0.3,
        vibratoCents: Double = 0.0,
    ): FloatArray {
        val random = Random(42)
        var ph = phase
        return FloatArray(size) { i ->
            val t = i.toDouble() / rate
            val f = frequency * Math.pow(2.0, vibratoCents * sin(2 * PI * 5.5 * t) / 1200)
            ph += 2 * PI * f / rate
            var v = 0.0
            for ((h, amp) in harmonics.withIndex()) v += amp * sin((h + 1) * ph)
            (0.3 * v / harmonics.sum() + noise * random.nextGaussian()).toFloat()
        }
    }

    @Test
    fun pureSinesAreWithinOneCent_tunerWindow() {
        val detector = PitchDetector(rate, 4096)
        val notes = listOf(41.2, 55.0, 82.41, 110.0, 196.0, 261.63, 329.63, 440.0, 659.26, 987.77, 1318.5, 2093.0)
        for (f in notes) {
            val result = detector.detect(tone(f, 4096))
            assertTrue("no pitch for $f", result.hasPitch)
            assertTrue("$f Hz -> ${result.frequency} (${cents(result.frequency, f)} cents)", cents(result.frequency, f) < 1.0)
        }
    }

    @Test
    fun richTonesAreWithinOneCent() {
        val detector = PitchDetector(rate, 4096)
        // Guitar/piano-like spectrum, strong upper harmonics.
        val spectrum = doubleArrayOf(1.0, 0.8, 0.6, 0.5, 0.35, 0.25, 0.2, 0.1)
        for (f in listOf(82.41, 110.0, 146.83, 196.0, 246.94, 329.63, 440.0, 880.0)) {
            val result = detector.detect(tone(f, 4096, spectrum, noise = 0.01))
            assertTrue("$f Hz -> ${result.frequency}", cents(result.frequency, f) < 1.0)
        }
    }

    @Test
    fun weakFundamentalDoesNotJumpAnOctave() {
        // Voice-like: the 2nd and 3rd harmonics are louder than the fundamental.
        val detector = PitchDetector(rate, 2048)
        val spectrum = doubleArrayOf(0.35, 1.0, 0.8, 0.4, 0.3, 0.15)
        for (f in listOf(98.0, 130.81, 196.0, 261.63, 392.0, 523.25)) {
            val result = detector.detect(tone(f, 2048, spectrum, noise = 0.005))
            assertTrue("$f Hz -> ${result.frequency}", cents(result.frequency, f) < 5.0)
        }
    }

    @Test
    fun voiceWithVibratoFindsTheRightNote() {
        val detector = PitchDetector(rate, 2048)
        val spectrum = doubleArrayOf(0.6, 1.0, 0.5, 0.3, 0.2)
        val f = 293.66 // Re4
        val result = detector.detect(tone(f, 2048, spectrum, noise = 0.01, vibratoCents = 30.0))
        val midi = NoteMath.frequencyToMidi(result.frequency)
        assertEquals(62, NoteMath.nearestMidi(midi))
    }

    @Test
    fun noiseHasLowClarity() {
        val detector = PitchDetector(rate, 4096)
        val random = Random(1)
        val noise = FloatArray(4096) { (0.2 * random.nextGaussian()).toFloat() }
        val result = detector.detect(noise)
        assertFalse("noise gave ${result.frequency} Hz, clarity ${result.clarity}", result.hasPitch && result.clarity > 0.8)
    }

    @Test
    fun silenceHasNoPitch() {
        val detector = PitchDetector(rate, 4096)
        assertFalse(detector.detect(FloatArray(4096)).hasPitch)
    }

    @Test
    fun at44100TooWorks() {
        val detector = PitchDetector(44_100, 4096)
        val f = 440.0
        val samples = FloatArray(4096) { i -> (0.3 * sin(2 * PI * f * i / 44_100)).toFloat() }
        val result = detector.detect(samples)
        assertTrue(cents(result.frequency, f) < 0.5)
    }
}
