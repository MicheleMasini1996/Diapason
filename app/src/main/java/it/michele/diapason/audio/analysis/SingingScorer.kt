package it.michele.diapason.audio.analysis

import it.michele.diapason.library.SingingScore
import it.michele.diapason.library.TrimRange
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Judges how in tune [notes] are against the key of the base ([key]), with the A at
 * [reference] (see [TuningReference.ofBase]). The notes must already be in song time and in
 * the song's original key.
 *
 * Each held note counts for its length (at most 1.5 s, so one long note cannot decide
 * everything). A note on a note that fits the key of that moment earns full marks within 15
 * cents of its centre (hard to hear), then less and less, nothing from 50 cents (a quarter
 * tone) off. A note
 * that does not fit the key earns nothing. Notes where the base is silent are not judged.
 */
fun scoreSinging(notes: List<SungNote>, key: KeyTrack, reference: TuningReference): SingingScore? {
    val judged = ArrayList<Judged>()
    for (n in notes) {
        val allowed = key.allowedAt((n.start + n.end) / 2) ?: continue
        val m = n.midi - reference.cents / 100
        val nearest = m.roundToInt()
        val cents = (m - nearest) * 100
        val fits = allowed[Math.floorMod(nearest, 12)]
        val credit = if (!fits) 0.0 else (1 - (abs(cents) - 15).coerceAtLeast(0.0) / 35).coerceIn(0.0, 1.0)
        judged += Judged(n.start, n.end, minOf(n.duration, 1.5), fits, abs(cents), credit)
    }
    val total = judged.sumOf { it.weight }
    if (total < 3.0) return null // Too little singing to say anything.
    val score = 100 * judged.sumOf { it.weight * it.credit } / total
    val inScale = 100 * judged.filter { it.fits }.sumOf { it.weight } / total
    val offs = judged.filter { it.fits }.map { it.cents }.sorted()
    return SingingScore(
        score = score.roundToInt(),
        inScalePercent = inScale.roundToInt(),
        centsOff = if (offs.isEmpty()) 50 else offs[offs.size / 2].roundToInt(),
        weakSpots = weakSpots(judged, score),
        sungSeconds = judged.sumOf { it.end - it.start }.roundToInt(),
        tuningA4 = reference.a4,
        version = SingingScore.VERSION,
    )
}

private class Judged(val start: Double, val end: Double, val weight: Double, val fits: Boolean, val cents: Double, val credit: Double)

/** Up to three 4-second passages clearly worse than the rest, worst first. */
private fun weakSpots(judged: List<Judged>, overall: Double): List<TrimRange> {
    if (judged.isEmpty()) return emptyList()
    val length = 4.0
    val candidates = ArrayList<Pair<Double, Double>>() // start, score
    var t = judged.first().start
    val last = judged.last().end
    while (t < last) {
        val inside = judged.filter { it.end > t && it.start < t + length }
        val weight = inside.sumOf { it.weight }
        if (weight >= 1.0) candidates += t to 100 * inside.sumOf { it.weight * it.credit } / weight
        t += 1.0
    }
    val chosen = ArrayList<Pair<Double, Double>>()
    for (c in candidates.sortedBy { it.second }) {
        if (chosen.size == 3 || c.second >= minOf(75.0, overall - 5)) break
        if (chosen.none { abs(it.first - c.first) < length }) chosen += c
    }
    return chosen.map { (start, _) -> TrimRange((start * 1000).roundToLong(), ((start + length) * 1000).roundToLong()) }
}
