package it.michele.diapason.ui.tuner

/** Allowed range and common values for the reference A (La). */
object ReferencePitch {
    const val MIN = 415.0
    const val MAX = 466.0

    /** Baroque, "Verdi", standard, and the two common orchestra tunings. */
    val PRESETS = listOf(415.0, 432.0, 440.0, 442.0, 443.0)
}
