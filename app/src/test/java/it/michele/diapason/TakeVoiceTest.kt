package it.michele.diapason

import it.michele.diapason.audio.player.TakeVoice
import org.junit.Assert.assertEquals
import org.junit.Test

/** A take recorded at 48 kHz, mixed into a 44.1 kHz song, lined up by song frame. */
class TakeVoiceTest {

    // A ramp: sample i has value i, so the expected value at any position is the position itself.
    private val ramp = ShortArray(20_000) { it.toShort() }

    @Test
    fun ratesAreBridgedByInterpolation() {
        val voice = TakeVoice("t", ramp, takeRate = 48_000, songRate = 44_100, startFrame = 1_000)
        assertEquals(0f, voice.sampleAt(999), 0f) // before the take
        assertEquals(0f, voice.sampleAt(1_000), 0.01f)
        // 441 song frames later = 10 ms = 480 take samples.
        assertEquals(480f, voice.sampleAt(1_441), 0.01f)
        assertEquals(4_800f, voice.sampleAt(5_410), 0.01f)
    }

    @Test
    fun onlyTheKeptPartIsHeard() {
        val voice = TakeVoice("t", ramp, takeRate = 48_000, songRate = 48_000, startFrame = 0, from = 4_800, to = 9_600)
        assertEquals(0f, voice.sampleAt(4_799), 0f)
        assertEquals(4_800f, voice.sampleAt(4_800), 0f)
        assertEquals(9_000f, voice.sampleAt(9_000), 0f)
        assertEquals(0f, voice.sampleAt(9_600), 0f)
    }
}
