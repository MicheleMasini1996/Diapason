package it.michele.diapason

import it.michele.diapason.audio.mic.NoiseGate
import it.michele.diapason.audio.mic.PitchReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseGateTest {

    private val hop = 21_000_000L // ~47 readings per second, like the tuner
    private var t = 0L

    private fun noise(level: Double) = PitchReading(Double.NaN, 0.0, level, t).also { t += hop }
    private fun note(level: Double) = PitchReading(110.0, 0.95, level, t).also { t += hop }

    @Test
    fun aSoftNoteInAQuietRoomPasses() {
        // The raw microphone of a Pixel 11: room at -80 dBFS, a guitar string ringing at -72.
        val gate = NoiseGate()
        repeat(50) { gate.passes(noise(-80.0), 6.0) }
        assertEquals(-80.0, gate.noiseDb, 0.01)
        assertTrue(gate.passes(note(-72.0), 6.0))
        assertFalse(gate.passes(note(-76.0), 6.0))
    }

    @Test
    fun beforeHearingTheRoomOnlyTheClarityDecides() {
        val gate = NoiseGate()
        assertTrue(gate.passes(note(-90.0), 6.0))
        assertTrue(gate.noiseDb.isNaN())
    }

    @Test
    fun aLongHeldNoteIsNotTakenForNoise() {
        val gate = NoiseGate()
        repeat(50) { gate.passes(noise(-80.0), 6.0) }
        // 20 s of one sung note: the room noise stays where it was, the note keeps passing.
        repeat(20 * 47) { assertTrue(gate.passes(note(-60.0), 6.0)) }
        assertEquals(-80.0, gate.noiseDb, 0.01)
    }

    @Test
    fun theSameStringPlayedAgainAndAgainKeepsPassing() {
        val gate = NoiseGate()
        repeat(50) { gate.passes(noise(-80.0), 6.0) }
        // 30 s of tuning, a pluck every 1.5 s: the pick's stroke is loud and has no clear note.
        repeat(20) { pluck ->
            repeat(3) { gate.passes(noise(-60.0), 6.0) }
            repeat(67) { i -> assertTrue("pluck $pluck, reading $i", gate.passes(note(-59.0 - 0.1 * i), 6.0)) }
        }
        assertEquals(-80.0, gate.noiseDb, 0.01)
    }

    @Test
    fun aClearNoteCorrectsARoomLearnedWrong() {
        val gate = NoiseGate()
        // 7 s of strummed chords: loud, with no single clear note, they pass for the room.
        repeat(7 * 47) { gate.passes(noise(-62.0), 6.0) }
        assertFalse(gate.passes(note(-60.0), 6.0))
        // One string right after, with no quiet moment in between: it passes within a second.
        repeat(47) { gate.passes(note(-60.0), 6.0) }
        assertTrue(gate.passes(note(-60.0), 6.0))
    }

    @Test
    fun aLouderRoomRaisesTheGateAfterTheWindow() {
        val gate = NoiseGate()
        repeat(50) { gate.passes(noise(-80.0), 6.0) }
        // A fan starts: after 5 s the old quiet readings have left the window.
        repeat(6 * 47) { gate.passes(noise(-60.0), 6.0) }
        assertEquals(-60.0, gate.noiseDb, 0.01)
        assertFalse(gate.passes(note(-58.0), 6.0))
        assertTrue(gate.passes(note(-53.0), 6.0))
    }

    @Test
    fun aShortQuietMomentLowersTheGateAtOnce() {
        val gate = NoiseGate()
        repeat(200) { gate.passes(noise(-60.0), 6.0) }
        // The fan stops: a second of quiet room is enough.
        repeat(47) { gate.passes(noise(-80.0), 6.0) }
        assertEquals(-80.0, gate.noiseDb, 0.01)
    }

    @Test
    fun resetForgetsTheRoom() {
        val gate = NoiseGate()
        repeat(50) { gate.passes(noise(-50.0), 6.0) }
        gate.reset()
        assertTrue(gate.noiseDb.isNaN())
        assertTrue(gate.passes(note(-70.0), 6.0))
    }
}
