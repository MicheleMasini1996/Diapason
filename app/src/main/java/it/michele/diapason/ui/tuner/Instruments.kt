package it.michele.diapason.ui.tuner

import androidx.annotation.StringRes
import it.michele.diapason.R

/**
 * Tuner modes. [strings] are MIDI note numbers in the order they appear on the instrument
 * (69 = A4); an empty list means chromatic mode, where any semitone can be the target.
 */
enum class Instrument(@StringRes val label: Int, val strings: List<Int>) {
    CHROMATIC(R.string.tuner_instrument_chromatic, emptyList()),
    GUITAR(R.string.tuner_instrument_guitar, listOf(40, 45, 50, 55, 59, 64)), // E2 A2 D3 G3 B3 E4
    GUITAR_DROP_D(R.string.tuner_instrument_guitar_drop_d, listOf(38, 45, 50, 55, 59, 64)), // D2 A2 D3 G3 B3 E4
    BASS_4(R.string.tuner_instrument_bass_4, listOf(28, 33, 38, 43)), // E1 A1 D2 G2
    BASS_5(R.string.tuner_instrument_bass_5, listOf(23, 28, 33, 38, 43)), // B0 E1 A1 D2 G2
    UKULELE(R.string.tuner_instrument_ukulele, listOf(67, 60, 64, 69)), // G4 C4 E4 A4 (re-entrant)
    VIOLIN(R.string.tuner_instrument_violin, listOf(55, 62, 69, 76)), // G3 D4 A4 E5
    VIOLA(R.string.tuner_instrument_viola, listOf(48, 55, 62, 69)), // C3 G3 D4 A4
    CELLO(R.string.tuner_instrument_cello, listOf(36, 43, 50, 57)), // C2 G2 D3 A3
    MANDOLIN(R.string.tuner_instrument_mandolin, listOf(55, 62, 69, 76)), // G3 D4 A4 E5 (pairs of strings)
    ;

    val isChromatic: Boolean get() = strings.isEmpty()

    companion object {
        /** Instrument saved under [name], or null if unknown (e.g. a renamed entry). */
        fun fromName(name: String?): Instrument? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Notes the tuner may pick from: every semitone (null) in chromatic mode, otherwise the strings,
 * or only the [locked] string when the user fixed one.
 */
fun tunerTargets(instrument: Instrument, locked: Int?): List<Int>? = when {
    instrument.isChromatic -> null
    locked != null -> listOf(instrument.strings[locked])
    else -> instrument.strings
}
