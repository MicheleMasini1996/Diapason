package it.michele.diapason.library

/**
 * Something that can be cut: a song, a take or a recording. The parts removed are the start
 * (before [trimStartMs]), the end (from [trimEndMs]) and pieces in the middle ([cuts]), all in
 * the time of the file. While the file is whole, players jump over them (a "soft" cut, it can
 * be undone); cut for good, they are taken out of the file.
 */
interface Cuttable {
    val trimStartMs: Long
    val trimEndMs: Long
    val cuts: List<TrimRange>
    val durationMs: Long
}

/** Every removed part, sorted. With [durationMs] 0 (unknown) the end part runs to [Cuts.END]. */
fun Cuttable.removedParts(durationMs: Long = this.durationMs): List<TrimRange> =
    Cuts.removed(trimStartMs, trimEndMs, cuts, durationMs)

/** A soft cut as it is saved: start, end (0 = none) and the pieces in the middle. */
data class SoftCut(val trimStartMs: Long, val trimEndMs: Long, val middle: List<TrimRange>)

/** Working with removed parts: lists of [TrimRange] in milliseconds, sorted and not overlapping. */
object Cuts {
    /** "To the end", when the length is not known. */
    const val END = Long.MAX_VALUE

    /** Shorter pieces (removed or kept) are dropped: too short to hear or to see. */
    const val MIN_MS = 50L

    fun removed(trimStartMs: Long, trimEndMs: Long, middle: List<TrimRange>, durationMs: Long): List<TrimRange> {
        val parts = ArrayList<TrimRange>(middle.size + 2)
        if (trimStartMs > 0) parts += TrimRange(0, trimStartMs)
        parts += middle
        if (trimEndMs > 0) parts += TrimRange(trimEndMs, if (durationMs > 0) durationMs else END)
        return normalize(parts, durationMs)
    }

    /**
     * Sorted, inside the file, overlapping parts joined. A kept piece shorter than [MIN_MS]
     * between two removed parts (or at the very start or end) is removed too.
     */
    fun normalize(parts: List<TrimRange>, durationMs: Long): List<TrimRange> {
        val end = if (durationMs > 0) durationMs else END
        val sorted = parts
            .map { TrimRange(minOf(it.startMs, it.endMs).coerceIn(0, end), maxOf(it.startMs, it.endMs).coerceIn(0, end)) }
            .filter { it.endMs - it.startMs >= MIN_MS }
            .sortedBy { it.startMs }
        val out = ArrayList<TrimRange>(sorted.size)
        for (p in sorted) {
            val last = out.lastOrNull()
            if (last != null && p.startMs - last.endMs < MIN_MS) {
                out[out.lastIndex] = TrimRange(last.startMs, maxOf(last.endMs, p.endMs))
            } else {
                out += p
            }
        }
        if (out.isNotEmpty() && out.first().startMs in 1 until MIN_MS) out[0] = out[0].copy(startMs = 0)
        if (out.isNotEmpty() && end != END && end - out.last().endMs in 1 until MIN_MS) out[out.lastIndex] = out.last().copy(endMs = end)
        return out
    }

    /** What stays of a file of [durationMs] when [removed] is taken out. */
    fun kept(removed: List<TrimRange>, durationMs: Long): List<TrimRange> {
        val out = ArrayList<TrimRange>()
        var from = 0L
        for (r in removed) {
            if (r.startMs > from) out += TrimRange(from, minOf(r.startMs, durationMs))
            from = maxOf(from, r.endMs)
        }
        if (from < durationMs) out += TrimRange(from, durationMs)
        return out.filter { it.endMs > it.startMs }
    }

    /** Total length of [parts]. */
    fun length(parts: List<TrimRange>): Long = parts.sumOf { it.endMs - it.startMs }

    /** The removed part [ms] falls in, if any. */
    fun partAt(ms: Long, removed: List<TrimRange>): TrimRange? = removed.firstOrNull { ms >= it.startMs && ms < it.endMs }

    fun isRemoved(ms: Long, removed: List<TrimRange>): Boolean = partAt(ms, removed) != null

    /** [ms], or the end of the removed part it falls in (where playing goes on). */
    fun skip(ms: Long, removed: List<TrimRange>): Long = partAt(ms, removed)?.endMs ?: ms

    /**
     * Where time [ms] of the whole file lands once [removed] is taken out. A time inside a
     * removed part lands where that part was (the join).
     */
    fun map(ms: Long, removed: List<TrimRange>): Long {
        var shift = 0L
        for (r in removed) {
            if (ms <= r.startMs) break
            if (ms < r.endMs) return r.startMs - shift
            shift += r.endMs - r.startMs
        }
        return ms - shift
    }

    /** [removed] as it is saved for a soft cut: what touches the start or end becomes the trim. */
    fun asSoftCut(removed: List<TrimRange>, durationMs: Long): SoftCut {
        val parts = removed.toMutableList()
        val start = parts.firstOrNull()?.takeIf { it.startMs == 0L }?.also { parts.removeAt(0) }?.endMs ?: 0L
        val end = parts.lastOrNull()?.takeIf { durationMs > 0 && it.endMs >= durationMs }?.also { parts.removeAt(parts.lastIndex) }?.startMs ?: 0L
        return SoftCut(start, end, parts)
    }

    /** The pieces a file of [durationMs] is split into at [splits]. */
    fun pieces(splits: List<Long>, durationMs: Long): List<TrimRange> {
        val points = (listOf(0L) + splits.filter { it in 1 until durationMs }.sorted() + durationMs).distinct()
        return points.zipWithNext { a, b -> TrimRange(a, b) }
    }

    /** The parts of [piece] that are kept (not in [removed]). */
    fun keptIn(piece: TrimRange, removed: List<TrimRange>): List<TrimRange> =
        kept(removed, piece.endMs).mapNotNull { k ->
            val s = maxOf(k.startMs, piece.startMs)
            val e = minOf(k.endMs, piece.endMs)
            if (e - s >= MIN_MS) TrimRange(s, e) else null
        }

    /** [removed] seen from inside [piece]: the parts in it, in the piece's own time. */
    fun removedIn(piece: TrimRange, removed: List<TrimRange>): List<TrimRange> =
        normalize(
            removed.mapNotNull { r ->
                val s = maxOf(r.startMs, piece.startMs)
                val e = minOf(r.endMs, piece.endMs)
                if (e > s) TrimRange(s - piece.startMs, e - piece.startMs) else null
            },
            piece.endMs - piece.startMs,
        )
}
