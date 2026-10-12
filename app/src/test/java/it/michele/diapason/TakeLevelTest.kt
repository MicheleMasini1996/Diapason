package it.michele.diapason

import it.michele.diapason.audio.player.TakeLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** How much louder a take is played over the song. */
class TakeLevelTest {

    private val rate = 48_000

    private fun tone(seconds: Double, amplitude: Float) =
        FloatArray((seconds * rate).toInt()) { amplitude * sin(2 * PI * 220 * it / rate).toFloat() }

    @Test
    fun quietSingingIsBroughtUpToTheTarget() {
        // Amplitude 0.02: about -37 dB of singing, peaks at -34 dB.
        val level = TakeLevel.measure(tone(5.0, 0.02f), rate)
        assertEquals(-37.0, level.singingDb, 0.1)
        assertEquals(TakeLevel.TARGET_DB - level.singingDb, level.gainDb, 0.01)
    }

    @Test
    fun loudTakesAreLeftAlone() {
        assertEquals(0.0, TakeLevel.measure(tone(5.0, 0.5f), rate).gainDb, 0.0)
        assertEquals(0.0, TakeLevel.measure(FloatArray(rate), rate).gainDb, 0.0) // silence
    }

    @Test
    fun peaksLimitTheGainButARareBumpDoesNot() {
        // Loud claps in many windows: the gain stops before they pass the peak limit.
        val claps = tone(5.0, 0.02f).also { s -> for (i in s.indices step rate / 4) s[i] = 0.5f }
        assertEquals(TakeLevel.PEAK_DB - claps.let { TakeLevel.measure(it, rate).peakDb }, TakeLevel.measure(claps, rate).gainDb, 0.01)
        // One bump in 400 windows is ignored, and softened rather than clipped.
        val bump = tone(20.0, 0.02f).also { it[rate] = 0.5f }
        val level = TakeLevel.measure(bump, rate)
        assertEquals(TakeLevel.TARGET_DB - level.singingDb, level.gainDb, 0.01)
        assertTrue(abs(TakeLevel.limit(0.5f * level.gain)) <= 1f)
        assertTrue(TakeLevel.limit(0.9f) in 0.8f..0.9f) // above the knee: bent down a little
        assertEquals(0.3f, TakeLevel.limit(0.3f), 0f)
    }
}
