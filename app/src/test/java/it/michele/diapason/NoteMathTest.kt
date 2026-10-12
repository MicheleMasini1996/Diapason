package it.michele.diapason

import it.michele.diapason.audio.pitch.Accidentals
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.pitch.NoteNaming
import it.michele.diapason.audio.pitch.OctaveNumbering
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteMathTest {

    @Test
    fun referenceAIsMidi69() {
        assertEquals(69.0, NoteMath.frequencyToMidi(440.0), 1e-9)
        assertEquals(69.0, NoteMath.frequencyToMidi(442.0, a4 = 442.0), 1e-9)
        assertEquals(261.6256, NoteMath.midiToFrequency(60.0), 1e-3)
    }

    @Test
    fun centsAreSigned() {
        val midi = NoteMath.frequencyToMidi(445.0)
        assertEquals(69, NoteMath.nearestMidi(midi))
        assertEquals(19.56, NoteMath.centsOff(midi, 69), 0.01)
    }

    @Test
    fun namesFollowTheSettings() {
        assertEquals("La4", NoteMath.label(69, NoteFormat()).toString())
        assertEquals("Do4", NoteMath.label(60, NoteFormat()).toString())
        assertEquals("Do3", NoteMath.label(60, NoteFormat(octaves = OctaveNumbering.FRANCO_BELGIAN)).toString())
        assertEquals("C♯4", NoteMath.label(61, NoteFormat(naming = NoteNaming.LETTERS)).toString())
        assertEquals("Mi♭4", NoteMath.label(63, NoteFormat(accidentals = Accidentals.FLATS)).toString())
        assertEquals("Si-1", NoteMath.label(11, NoteFormat()).let { "${it.name}${it.octave}" })
    }
}
