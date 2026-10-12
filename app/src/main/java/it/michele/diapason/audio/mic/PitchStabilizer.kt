package it.michele.diapason.audio.mic

import kotlin.math.abs
import kotlin.math.roundToInt

/** What a pitch display should show after [PitchStabilizer] has cleaned the raw readings. */
data class StablePitch(
    /** Median-filtered pitch of the sound right now, in MIDI units; NaN when silent (also while holding). */
    val midi: Double,
    /** Note to display, with hysteresis applied, or [NO_NOTE]. Kept for a moment after the sound stops. */
    val note: Int,
    /** Pitch paired with [note]: frozen while a note change is being confirmed and while holding. */
    val displayMidi: Double,
    /** 1 while the sound lasts, then fades to 0 during the hold. */
    val alpha: Float,
) {
    val hasNote: Boolean get() = note != NO_NOTE
    val isSounding: Boolean get() = !midi.isNaN()

    /** Distance from [note] in cents (positive = sharp). */
    val cents: Double get() = if (hasNote) (displayMidi - note) * 100.0 else 0.0

    companion object {
        const val NO_NOTE = Int.MIN_VALUE
        val SILENT = StablePitch(Double.NaN, NO_NOTE, Double.NaN, 0f)
    }
}

/**
 * Turns the raw, slightly jumpy stream of detected pitches into something calm to display.
 *
 * 1. Median filter (in MIDI units) over the last [medianSize] voiced readings: a one-off octave
 *    error is outvoted by its neighbours.
 * 2. Hysteresis: the note changes only after [confirmReadings] consecutive readings agree on a new
 *    note, and only once the pitch is [switchMargin] semitones past the half-way point, so a pitch
 *    sitting between two notes does not make the display flicker.
 * 3. Hold: when the sound stops, the last note stays for [holdNanos] while fading out.
 *
 * The candidate notes are every semitone, or only [targets] (for example the strings of a guitar).
 * Pure Kotlin and not thread-safe: use it from one coroutine.
 */
class PitchStabilizer(
    private val medianSize: Int = 5,
    private val confirmReadings: Int = 2,
    private val holdNanos: Long = 500_000_000L,
    private val switchMargin: Double = 0.1,
    /** After this much silence the median starts from scratch, so a new note is not mixed with the old one. */
    private val historyResetNanos: Long = 120_000_000L,
) {
    init {
        require(medianSize >= 1 && confirmReadings >= 1)
    }

    /** Notes that can be selected (MIDI numbers); null or empty = any semitone. */
    var targets: List<Int>? = null
        set(value) {
            if (field != value) {
                field = value
                clearNote()
            }
        }

    private val recent = DoubleArray(medianSize)
    private val sorted = DoubleArray(medianSize)
    private var count = 0
    private var next = 0

    private var note = StablePitch.NO_NOTE
    private var displayMidi = Double.NaN
    private var candidate = StablePitch.NO_NOTE
    private var candidateCount = 0
    private var lastVoicedNanos = Long.MIN_VALUE

    /** Feeds one reading: [midi] is NaN when the reading was silent or rejected by the gate. */
    fun push(midi: Double, timeNanos: Long): StablePitch {
        if (midi.isNaN()) return silence(timeNanos)

        recent[next] = midi
        next = (next + 1) % medianSize
        if (count < medianSize) count++
        val filtered = median()
        lastVoicedNanos = timeNanos
        selectNote(filtered)
        return if (note == StablePitch.NO_NOTE) {
            StablePitch(filtered, StablePitch.NO_NOTE, Double.NaN, 0f)
        } else {
            StablePitch(filtered, note, displayMidi, 1f)
        }
    }

    fun reset() {
        count = 0
        next = 0
        lastVoicedNanos = Long.MIN_VALUE
        clearNote()
    }

    private fun silence(timeNanos: Long): StablePitch {
        // A silent reading breaks the "consecutive" agreement needed to change note.
        candidateCount = 0
        val silentFor = if (lastVoicedNanos == Long.MIN_VALUE) Long.MAX_VALUE else timeNanos - lastVoicedNanos
        if (silentFor >= historyResetNanos) count = 0
        if (note == StablePitch.NO_NOTE) return StablePitch.SILENT
        if (silentFor >= holdNanos) {
            clearNote()
            return StablePitch.SILENT
        }
        val alpha = 1f - silentFor.toFloat() / holdNanos
        return StablePitch(Double.NaN, note, displayMidi, alpha)
    }

    private fun selectNote(midi: Double) {
        val nearest = nearestTarget(midi)
        val keepCurrent = nearest == note ||
            // Inside the hysteresis band around the half-way point the current note keeps winning.
            (note != StablePitch.NO_NOTE && abs(midi - note) - abs(midi - nearest) < 2 * switchMargin)
        if (keepCurrent) {
            candidateCount = 0
            displayMidi = midi
            return
        }
        if (nearest == candidate) candidateCount++ else {
            candidate = nearest
            candidateCount = 1
        }
        if (candidateCount >= confirmReadings) {
            note = nearest
            displayMidi = midi
            candidateCount = 0
        }
        // Otherwise displayMidi stays frozen on the last value that agreed with the shown note.
    }

    private fun nearestTarget(midi: Double): Int {
        val list = targets?.takeIf { it.isNotEmpty() } ?: return midi.roundToInt()
        var best = list[0]
        for (t in list) if (abs(midi - t) < abs(midi - best)) best = t
        return best
    }

    /** Median of the stored readings; with an even count, the lower of the two middle values. */
    private fun median(): Double {
        System.arraycopy(recent, 0, sorted, 0, count)
        sorted.sort(0, count)
        return sorted[(count - 1) / 2]
    }

    private fun clearNote() {
        note = StablePitch.NO_NOTE
        displayMidi = Double.NaN
        candidate = StablePitch.NO_NOTE
        candidateCount = 0
    }
}
