package it.michele.diapason.audio.pitch

import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** How note names are written. */
enum class NoteNaming { SOLFEGE, LETTERS }

/** Sharps (Do♯) or flats (Re♭) for the black keys. */
enum class Accidentals { SHARPS, FLATS }

/**
 * Octave numbering.
 * SCIENTIFIC: middle C is Do4 / C4, the A at 440 Hz is La4.
 * FRANCO_BELGIAN: the traditional Italian/French index, middle C is Do3, the A at 440 Hz is La3.
 */
enum class OctaveNumbering { SCIENTIFIC, FRANCO_BELGIAN }

data class NoteFormat(
    val naming: NoteNaming = NoteNaming.SOLFEGE,
    val accidentals: Accidentals = Accidentals.SHARPS,
    val octaves: OctaveNumbering = OctaveNumbering.SCIENTIFIC,
    /** French writes "Ré" where Italian writes "Re" (set from the app language). */
    val frenchSpelling: Boolean = false,
)

/** A note name split in parts, so the UI can draw the octave smaller. */
data class NoteLabel(val name: String, val octave: Int) {
    override fun toString() = "$name$octave"
}

/**
 * Conversions between frequency, MIDI note numbers and note names.
 * MIDI 69 = A4 = the reference frequency (usually 440 Hz). One semitone = 1 MIDI step = 100 cents.
 */
object NoteMath {
    private val SOLFEGE_SHARP = arrayOf("Do", "Do♯", "Re", "Re♯", "Mi", "Fa", "Fa♯", "Sol", "Sol♯", "La", "La♯", "Si")
    private val SOLFEGE_FLAT = arrayOf("Do", "Re♭", "Re", "Mi♭", "Mi", "Fa", "Sol♭", "Sol", "La♭", "La", "Si♭", "Si")
    private val SOLFEGE_SHARP_FR = SOLFEGE_SHARP.map { it.replace("Re", "Ré") }.toTypedArray()
    private val SOLFEGE_FLAT_FR = SOLFEGE_FLAT.map { it.replace("Re", "Ré") }.toTypedArray()
    private val LETTER_SHARP = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
    private val LETTER_FLAT = arrayOf("C", "D♭", "D", "E♭", "E", "F", "G♭", "G", "A♭", "A", "B♭", "B")

    private val LN2 = ln(2.0)

    /** Continuous MIDI number: 69.0 is exactly the reference A, 69.5 is a quarter-tone above. */
    fun frequencyToMidi(frequency: Double, a4: Double = 440.0): Double =
        69.0 + 12.0 * ln(frequency / a4) / LN2

    fun midiToFrequency(midi: Double, a4: Double = 440.0): Double =
        a4 * 2.0.pow((midi - 69.0) / 12.0)

    /** Nearest semitone. */
    fun nearestMidi(midi: Double): Int = midi.roundToInt()

    /** Distance from [targetMidi] in cents (positive = sharp / crescente). */
    fun centsOff(midi: Double, targetMidi: Int): Double = (midi - targetMidi) * 100.0

    fun label(midi: Int, format: NoteFormat): NoteLabel {
        val pitchClass = Math.floorMod(midi, 12)
        val names = when (format.naming) {
            NoteNaming.SOLFEGE -> when {
                format.frenchSpelling && format.accidentals == Accidentals.SHARPS -> SOLFEGE_SHARP_FR
                format.frenchSpelling -> SOLFEGE_FLAT_FR
                format.accidentals == Accidentals.SHARPS -> SOLFEGE_SHARP
                else -> SOLFEGE_FLAT
            }
            NoteNaming.LETTERS -> if (format.accidentals == Accidentals.SHARPS) LETTER_SHARP else LETTER_FLAT
        }
        val scientificOctave = floor(midi / 12.0).toInt() - 1
        val octave = when (format.octaves) {
            OctaveNumbering.SCIENTIFIC -> scientificOctave
            OctaveNumbering.FRANCO_BELGIAN -> scientificOctave - 1
        }
        return NoteLabel(names[pitchClass], octave)
    }

    fun isBlackKey(midi: Int): Boolean = Math.floorMod(midi, 12) in intArrayOf(1, 3, 6, 8, 10)
}
