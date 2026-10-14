package it.michele.diapason.audio.analysis

import kotlin.math.abs
import kotlin.math.ln

/** One held note: from [start] to [end] seconds, at [midi] (69.0 = A at 440 Hz; fractions are cents/100). */
data class SungNote(val start: Double, val end: Double, val midi: Double) {
    val duration: Double get() = end - start
}

/**
 * Turns a pitch track (one frequency every [hopSeconds], NaN when silent) into held notes.
 * Small wobbles (vibrato) stay inside one note; a note ends on a jump of more than about a
 * semitone or on silence. The pitch of a note is the middle of its steady part, so the slide
 * into it does not count against the singer.
 */
fun sungNotes(hz: FloatArray, hopSeconds: Double, minSeconds: Double = 0.09): List<SungNote> =
    heldNotes(DoubleArray(hz.size) { i -> if (hz[i].isNaN() || hz[i] <= 0f) Double.NaN else 69.0 + 12.0 * ln(hz[i] / 440.0) / LN2 }, hopSeconds, minSeconds)

/** The same as [sungNotes] for pitches already in MIDI numbers (NaN = silence), [hopSeconds] apart. */
fun heldNotes(midi: DoubleArray, hopSeconds: Double, minSeconds: Double = 0.09): List<SungNote> {
    val smooth = medianFilter(midi, 2)
    val notes = ArrayList<SungNote>()
    var start = -1
    var gap = 0
    val current = ArrayList<Double>()
    fun close(end: Int) {
        if (start >= 0 && (end - start) * hopSeconds >= minSeconds && current.size >= 3) {
            // Skip the first 20 % (the slide into the note) and the last 10 %.
            val steady = current.subList((current.size * 0.2).toInt(), maxOf((current.size * 0.9).toInt(), (current.size * 0.2).toInt() + 1)).sorted()
            notes += SungNote(start * hopSeconds, end * hopSeconds, steady[steady.size / 2])
        }
        start = -1
        current.clear()
    }
    for (i in smooth.indices) {
        val m = smooth[i]
        if (m.isNaN()) {
            if (start >= 0 && ++gap > 2) close(i - gap + 1)
            continue
        }
        if (start >= 0) {
            val centre = current.sorted()[current.size / 2]
            if (abs(m - centre) > 0.8) {
                close(i - gap)
            }
        }
        if (start < 0) start = i
        gap = 0
        current += m
    }
    close(smooth.size - gap)
    return notes
}

/**
 * Where the singing is, as opposed to talking: talk has short, gliding sounds; singing holds
 * notes. Returns the span (seconds) from the first to the last stretch with plenty of held
 * notes, a little widened; null if the whole recording is singing (nothing to cut) or none is.
 */
fun singingSpan(notes: List<SungNote>, totalSeconds: Double): Pair<Double, Double>? {
    val held = notes.filter { it.duration >= 0.25 }
    if (held.isEmpty()) return null
    val window = 8.0
    fun dense(at: Double) = held.filter { it.end > at && it.start < at + window }
        .sumOf { minOf(it.end, at + window) - maxOf(it.start, at) } >= window * 0.3
    val first = held.firstOrNull { dense(it.start) } ?: return null
    val last = held.lastOrNull { dense(it.end - window) } ?: return null
    val start = (first.start - 0.5).coerceAtLeast(0.0)
    val end = (last.end + 0.5).coerceAtMost(totalSeconds)
    if (end <= start) return null
    // Only worth suggesting when it cuts something noticeable.
    if (start < 2.0 && end > totalSeconds - 2.0) return null
    return start to end
}

private val LN2 = ln(2.0)

private fun medianFilter(x: DoubleArray, radius: Int): DoubleArray = DoubleArray(x.size) { i ->
    if (x[i].isNaN()) return@DoubleArray Double.NaN
    val around = ArrayList<Double>(2 * radius + 1)
    for (j in maxOf(0, i - radius)..minOf(x.size - 1, i + radius)) if (!x[j].isNaN()) around += x[j]
    around.sort()
    around[around.size / 2]
}
