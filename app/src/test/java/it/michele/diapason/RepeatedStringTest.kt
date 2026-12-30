package it.michele.diapason

import it.michele.diapason.audio.mic.MicPitchSource
import it.michele.diapason.audio.mic.NoiseGate
import it.michele.diapason.audio.mic.PitchReading
import it.michele.diapason.audio.mic.PitchStabilizer
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.pitch.PitchDetector
import it.michele.diapason.data.AppSettings
import it.michele.diapason.ui.tuner.Instrument
import it.michele.diapason.ui.tuner.TUNER_MIN_CLARITY
import it.michele.diapason.ui.tuner.tunerTargets
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * Someone tuning a guitar: the same string plucked again and again before it has died away, as a
 * phone's raw microphone hears it (room at -80 dBFS, string from -58 down to -66). In version 2.6
 * the needle went off after a few plucks and came back only after a pause (see [NoiseGate]).
 */
class RepeatedStringTest {

    private val rate = 48_000
    private val random = Random(3)

    private fun amplitude(db: Double) = 10.0.pow(db / 20)

    /** Adds one pluck at [at] seconds: the click of the pick, then harmonics that die away. */
    private fun pluck(samples: FloatArray, at: Double, seconds: Double, frequency: Double) {
        val start = (at * rate).toInt()
        val phases = DoubleArray(8) { random.nextDouble() * 2 * PI }
        for (i in 0 until minOf((seconds * rate).toInt(), samples.size - start)) {
            val t = i.toDouble() / rate
            var v = 0.8 * exp(-t / 0.006) * random.nextGaussian()
            for (k in 1..8) v += exp(-t * (0.3 + 0.3 * k)) / k * sin(2 * PI * frequency * k * t + phases[k - 1])
            samples[start + i] += (amplitude(-57.0) * v).toFloat()
        }
    }

    /** Share of the readings from [fromSec] on with the needle on [string], as in TunerViewModel. */
    private fun needleOn(samples: FloatArray, string: Int, fromSec: Double): Double {
        val config = MicPitchSource.Config.TUNER
        val detector = PitchDetector(rate, config.windowSize, config.minFrequency, config.maxFrequency)
        val gate = NoiseGate()
        val stabilizer = PitchStabilizer(medianSize = 5)
        stabilizer.targets = tunerTargets(Instrument.GUITAR, locked = null)
        var on = 0
        var all = 0
        for (start in 0..samples.size - config.windowSize step config.hopSize) {
            val seconds = (start + config.windowSize).toDouble() / rate
            val r = detector.detect(samples.copyOfRange(start, start + config.windowSize))
            val reading = PitchReading(r.frequency, r.clarity, r.levelDb, (seconds * 1e9).toLong())
            val loudEnough = gate.passes(reading, AppSettings().micMarginDb.toDouble())
            val clear = loudEnough && reading.hasClearPitch(TUNER_MIN_CLARITY)
            val pitch = stabilizer.push(if (clear) NoteMath.frequencyToMidi(r.frequency) else Double.NaN, reading.timeNanos)
            if (seconds < fromSec) continue
            all++
            if (pitch.hasNote && pitch.note == string) on++
        }
        return on.toDouble() / all
    }

    @Test
    fun theNeedleStaysOnWhileOneStringIsTuned() {
        for (string in listOf(40, 45)) { // low E and A, the strings with the longest ring
            val samples = FloatArray(20 * rate) { (amplitude(-80.0) * random.nextGaussian()).toFloat() }
            var at = 1.5
            while (at < 19) {
                // From 40 cents flat up to pitch, as the peg turns.
                val cents = -40 * (1 - (at / 13).coerceAtMost(1.0))
                pluck(samples, at, 1.5, NoteMath.midiToFrequency(string + cents / 100))
                at += 1.5
            }
            val on = needleOn(samples, string, fromSec = 1.8)
            assertTrue("string $string: needle on for ${(on * 100).toInt()}% of the time", on > 0.95)
        }
    }
}
