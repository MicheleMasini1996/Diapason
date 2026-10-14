package it.michele.diapason

import it.michele.diapason.audio.analysis.Tuning
import it.michele.diapason.audio.analysis.TuningAnalyzer
import it.michele.diapason.audio.analysis.TuningReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

class TuningTest {

    private val rate = 22_050

    private fun hz(midi: Double, cents: Double = 0.0) = 440.0 * 2.0.pow((midi - 69 + cents / 100) / 12)

    /** Chords that change every 2 s, [cents] off from A = 440 Hz, with slightly sharp overtones like strings. */
    private fun band(seconds: Double, cents: Double, out: FloatArray = FloatArray((seconds * rate).toInt()), gain: Double = 1.0): FloatArray {
        val chords = listOf(intArrayOf(48, 60, 64, 67), intArrayOf(53, 65, 69, 72), intArrayOf(55, 67, 71, 74), intArrayOf(45, 57, 60, 64))
        for (i in out.indices) {
            val t = i.toDouble() / rate
            val chord = chords[(t / 2).toInt() % chords.size]
            var v = 0.0
            for (note in chord) {
                val f = hz(note.toDouble(), cents)
                for (k in 1..6) v += 0.15 / k * sin(2 * PI * f * k * (1 + 0.0002 * k * k) * t)
            }
            out[i] += (gain * v / chord.size).toFloat()
        }
        return out
    }

    /**
     * A voice singing a melody with vibrato, added to [out]: around [cents] off, and each note a
     * little off in its own way, as real singers are (takes measured: 25-35 cents).
     */
    private fun voice(cents: Double, out: FloatArray, gain: Double = 1.0) {
        val melody = listOf(64, 67, 69, 67, 64, 62, 60, 62)
        val random = Random(5)
        val offsets = DoubleArray(out.size / rate + 1) { cents + 30 * random.nextGaussian() }
        var phase = 0.0
        for (i in out.indices) {
            val t = i.toDouble() / rate
            val inNote = t % 1.0
            val sounding = inNote < 0.85 // a short breath between notes
            val f = hz(melody[t.toInt() % melody.size] + 0.3 * sin(2 * PI * 5.5 * t), offsets[t.toInt()])
            phase += 2 * PI * f / rate
            if (!sounding) continue
            var v = 0.0
            for (k in 1..8) v += 0.3 / k * sin(k * phase)
            out[i] += (gain * v).toFloat()
        }
    }

    private fun measure(samples: FloatArray): Tuning {
        val analyzer = TuningAnalyzer(rate)
        var i = 0
        while (i < samples.size) {
            val n = minOf(4096, samples.size - i)
            analyzer.add(samples.copyOfRange(i, i + n), n, 1)
            i += n
        }
        return analyzer.finish()
    }

    @Test
    fun theTuningOfABandIsFound() {
        for (cents in listOf(-45.0, -19.0, -9.0, 0.0, 12.0, 38.0)) {
            val tuning = measure(band(16.0, cents))
            assertEquals("band at $cents", cents, tuning.cents, 2.0)
            assertTrue("band at $cents is clear (spread ${tuning.spread})", tuning.clear)
            assertTrue("a band has steady notes (${tuning.steadiness})", tuning.instruments)
        }
    }

    @Test
    fun drumsDoNotPullIt() {
        val samples = band(16.0, -19.0, gain = 0.5)
        val random = Random(7)
        val ring = hz(78.0, 33.0) // a drum ringing on one pitch, a third of a semitone sharp
        for (i in samples.indices) {
            val t = i.toDouble() / rate
            val sinceHit = t % 0.5
            samples[i] += (0.8 * exp(-sinceHit * 30) * (random.nextDouble() * 2 - 1) + 0.25 * exp(-sinceHit * 4) * sin(2 * PI * ring * t)).toFloat()
        }
        assertEquals(-19.0, measure(samples).cents, 3.0)
    }

    @Test
    fun noiseHasNoClearTuning() {
        val random = Random(1)
        val noise = FloatArray(10 * rate) { (random.nextGaussian() * 0.2).toFloat() }
        assertFalse(measure(noise).clear)
    }

    @Test
    fun aRehearsalGivesTheBandsTuningNotTheSingers() {
        val samples = band(16.0, -10.0, gain = 1.5)
        voice(25.0, samples, gain = 0.5)
        val tuning = measure(samples)
        assertEquals(-10.0, tuning.cents, 3.0)
        assertTrue("steadiness ${tuning.steadiness}", tuning.instruments)
        assertEquals(TuningReference.Source.RECORDING, TuningReference.ofRecording(tuning, 440.0).source)
    }

    @Test
    fun aVoiceAloneIsNeverTheReference() {
        for (seconds in listOf(16, 60)) {
            val samples = FloatArray(seconds * rate)
            voice(25.0, samples)
            val tuning = measure(samples)
            val reference = TuningReference.ofRecording(tuning, 442.0)
            assertEquals(442.0, reference.a4, 1e-9)
            // Long enough, it is recognised as a voice (its notes are never twice the same).
            if (seconds >= 60) assertEquals(TuningReference.Source.NO_INSTRUMENTS, reference.source)
        }
    }

    @Test
    fun theSettingsAIsUsedWhenTheTuningIsNotClear() {
        val clear = Tuning(cents = -9.0, spread = 4.0, notes = 30, steadiness = 0.6)
        val unclear = Tuning(cents = -16.0, spread = 24.0, notes = 23, steadiness = 0.58)
        val voice = Tuning(cents = -15.0, spread = 20.0, notes = 29, steadiness = 0.09)
        assertEquals(TuningReference.Source.NO_INSTRUMENTS, TuningReference.ofRecording(voice, 440.0).source)
        assertEquals(437.7, TuningReference.ofRecording(clear, 440.0).a4, 0.05)
        assertEquals(TuningReference.Source.UNSURE, TuningReference.ofRecording(unclear, 440.0).source)
        assertEquals(440.0, TuningReference.ofRecording(unclear, 440.0).a4, 1e-9)
        assertEquals(TuningReference.Source.SETTINGS, TuningReference.ofBase(null, 440.0).source)
        // A take sung over a base transposed by 30 cents: that base's A.
        assertEquals(30.0 - 9.0, TuningReference.ofRecording(clear, 440.0).moved(30.0).cents, 1e-6)
    }
}
