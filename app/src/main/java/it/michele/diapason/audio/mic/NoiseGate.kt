package it.michele.diapason.audio.mic

import kotlin.math.log10
import kotlin.math.min

/**
 * Decides whether a reading is loud enough to be a note by comparing it with the room's own
 * background noise, not with a fixed level.
 *
 * Phones differ a lot in microphone gain. The raw microphone of a Pixel 11 hears a guitar string
 * at -58..-78 dBFS in a room at -80, so the old fixed gate of -55 dBFS heard nothing at all.
 *
 * The room noise is a low percentile, over the last [windowNanos], of how loud the room can be
 * according to each reading (see [roomIn]). A clear note repeats what was already known, so a
 * long held note is not taken for noise, and neither are the strokes of the pick while the same
 * string is played again and again: they have no clear note, but the notes outnumber them. (When
 * notes were not counted, those strokes were all that was left after 5 s: the gate took them for
 * the room and refused the string.)
 *
 * Pure Kotlin and not thread-safe: use it from one coroutine.
 */
class NoiseGate(
    private val windowNanos: Long = 5_000_000_000L,
    private val percentile: Double = 0.1,
    /** Readings below this clarity count as background noise. */
    private val noiseClarity: Double = 0.7,
    /** A reading this clear is surely a note, whatever was learned about the room. */
    private val sureClarity: Double = 0.9,
    /** Readings kept: more than [windowNanos] of the Voice screen, the fastest one (94 per second). */
    capacity: Int = 512,
) {
    private val levels = DoubleArray(capacity)
    private val times = LongArray(capacity)
    private val recent = DoubleArray(capacity)
    private var count = 0
    private var next = 0

    /** Background noise of the room in dBFS, or NaN until a reading without a note was heard. */
    var noiseDb = Double.NaN
        private set

    /** Feeds one reading and tells whether it is at least [marginDb] louder than the room noise. */
    fun passes(reading: PitchReading, marginDb: Double): Boolean {
        val room = roomIn(reading, marginDb)
        if (!room.isNaN()) learn(room, reading.timeNanos)
        // Until the room has been heard, only the clarity decides.
        return noiseDb.isNaN() || reading.levelDb >= noiseDb + marginDb
    }

    /** How loud the room can be, judging from one reading (NaN: it does not tell). */
    private fun roomIn(reading: PitchReading, marginDb: Double): Double = when {
        // No clear note: what is heard is the room.
        reading.frequency.isNaN() || reading.clarity < noiseClarity -> reading.levelDb
        // An accepted note covers the room, which stays as it was known.
        noiseDb.isNaN() || reading.levelDb >= noiseDb + marginDb -> noiseDb
        // A sure note would be refused: the room was learned wrong (e.g. from strummed chords). It
        // cannot be louder than what is left of the sound without the note.
        reading.clarity >= sureClarity -> min(noiseDb, reading.levelDb + 10 * log10((1 - reading.clarity).coerceAtLeast(0.001)))
        else -> Double.NaN
    }

    /** Forgets the room (a new listening session may be somewhere else). */
    fun reset() {
        count = 0
        next = 0
        noiseDb = Double.NaN
    }

    private fun learn(levelDb: Double, timeNanos: Long) {
        levels[next] = levelDb
        times[next] = timeNanos
        next = (next + 1) % levels.size
        if (count < levels.size) count++

        var n = 0
        for (i in 0 until count) {
            if (timeNanos - times[i] <= windowNanos) recent[n++] = levels[i]
        }
        recent.sort(0, n)
        noiseDb = recent[((n - 1) * percentile).toInt()]
    }
}
