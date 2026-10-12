package it.michele.diapason

import it.michele.diapason.audio.mic.PitchStabilizer
import it.michele.diapason.ui.tuner.InTuneLatch
import it.michele.diapason.ui.tuner.Instrument
import it.michele.diapason.ui.tuner.Intonation
import it.michele.diapason.ui.tuner.intonationOf
import it.michele.diapason.ui.tuner.tunerTargets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchStabilizerTest {

    private val hop = 21_000_000L // ~47 readings per second

    @Test
    fun aSingleOctaveGlitchIsIgnored() {
        val s = PitchStabilizer()
        var t = 0L
        repeat(5) { s.push(69.02, t); t += hop }
        val afterGlitch = s.push(81.0, t) // one reading an octave up
        assertEquals(69, afterGlitch.note)
        assertEquals(2.0, afterGlitch.cents, 0.5)
    }

    @Test
    fun noteChangesOnlyAfterConfirmation() {
        val s = PitchStabilizer(medianSize = 1, confirmReadings = 2)
        var t = 0L
        assertFalse(s.push(60.0, t).hasNote) // even the first note needs confirming
        t += hop
        assertEquals(60, s.push(60.0, t).note)
        t += hop
        assertEquals(60, s.push(62.0, t).note) // first disagreeing reading: not yet
        t += hop
        assertEquals(62, s.push(62.0, t).note) // confirmed
    }

    @Test
    fun pitchBetweenTwoNotesDoesNotFlicker() {
        val s = PitchStabilizer(medianSize = 1, confirmReadings = 1)
        var t = 0L
        s.push(60.0, t)
        // Hovering just past the half-way point stays on the current note (hysteresis).
        for (m in listOf(60.52, 60.48, 60.55, 60.45)) {
            t += hop
            assertEquals(60, s.push(m, t).note)
        }
        t += hop
        assertEquals(61, s.push(60.75, t).note)
    }

    @Test
    fun lastNoteIsHeldThenReleased() {
        val s = PitchStabilizer(holdNanos = 500_000_000L)
        s.push(64.0, 0)
        s.push(64.0, hop)
        val holding = s.push(Double.NaN, 200_000_000L)
        assertEquals(64, holding.note)
        assertFalse(holding.isSounding)
        assertTrue(holding.alpha in 0.1f..0.9f)
        assertFalse(s.push(Double.NaN, 600_000_000L).hasNote)
    }

    @Test
    fun guitarModePicksTheNearestString() {
        val s = PitchStabilizer(medianSize = 1, confirmReadings = 1)
        s.targets = tunerTargets(Instrument.GUITAR, locked = null)
        val p = s.push(44.6, 0) // between E2 (40) and A2 (45), close to A2
        assertEquals(45, p.note)
        assertEquals(-40.0, p.cents, 0.01)
        // A locked string is always the target, even far away.
        s.targets = tunerTargets(Instrument.GUITAR, locked = 0)
        assertEquals(40, s.push(44.6, hop).note)
    }

    @Test
    fun intonationBands() {
        assertEquals(Intonation.IN_TUNE, intonationOf(2.9, 3))
        assertEquals(Intonation.CLOSE, intonationOf(-10.0, 3))
        assertEquals(Intonation.FAR, intonationOf(20.0, 3))
        assertEquals(Intonation.CLOSE, intonationOf(25.0, 15))
    }

    @Test
    fun inTuneTickFiresOnceAfterDwell() {
        val latch = InTuneLatch(dwellNanos = 300_000_000L)
        assertFalse(latch.update(69, 1.0, 3, 0))
        assertTrue(latch.update(69, 1.0, 3, 310_000_000L))
        assertFalse(latch.update(69, 1.0, 3, 400_000_000L))
        // Small wobble at the edge does not re-arm; a clear miss does.
        assertFalse(latch.update(69, 4.0, 3, 450_000_000L))
        assertFalse(latch.update(69, 1.0, 3, 800_000_000L))
        latch.update(69, 10.0, 3, 900_000_000L)
        latch.update(69, 0.0, 3, 1_000_000_000L)
        assertTrue(latch.update(69, 0.0, 3, 1_400_000_000L))
    }
}
