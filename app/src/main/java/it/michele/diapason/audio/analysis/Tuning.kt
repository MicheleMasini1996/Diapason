package it.michele.diapason.audio.analysis

import it.michele.diapason.separation.FactorFft
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How far the instruments are from A = 440 Hz ([cents], −50..+50), and how sure that is.
 *
 * Each note held gives its own value and [cents] is the middle one, so a ringing drum, one odd
 * instrument or the singer cannot pull it away. [spread] is how much the notes disagree
 * (typical distance from the middle, in cents); [notes] how many different notes were heard.
 * [steadiness] (0..1) is how much each note comes back at the same pitch every time it is
 * played: high for instruments, low for a voice, which never sings a note twice the same.
 */
@Serializable
data class Tuning(
    val cents: Double,
    val spread: Double,
    val notes: Int,
    val steadiness: Double,
) {
    /** The notes agree: clear enough to compare the singing with. */
    val clear: Boolean get() = notes >= MIN_NOTES && spread <= MAX_SPREAD

    /** The sound has instruments, it is not a voice alone (for a free recording). */
    val instruments: Boolean get() = steadiness >= MIN_STEADINESS

    /** The A of the instruments, in Hz. */
    val a4: Double get() = 440.0 * 2.0.pow(cents / 1200)

    companion object {
        /** Raised when the method changes, so saved measurements are made again. */
        const val VERSION = 1

        // Measured on real recordings. Bands, pianos, rehearsals: notes agree within 2-13 cents,
        // steadiness 0.41-0.87 (a separated base with effects: 0.37). Takes of a voice alone:
        // 17-29 cents, steadiness 0.09-0.28. A song whose drums drown the music: 24 cents.
        const val MIN_NOTES = 4
        const val MAX_SPREAD = 15.0
        const val MIN_STEADINESS = 0.35
    }
}

/** The A the sung notes are compared with, and where it comes from. */
data class TuningReference(val a4: Double, val source: Source) {
    enum class Source {
        /** Measured on the base of the song. */
        BASE,

        /** Measured on the instruments heard in the recording itself. */
        RECORDING,

        /** Measured, but not clear: the A of the Settings. */
        UNSURE,

        /** A free recording of a voice alone, no instruments: the A of the Settings. */
        NO_INSTRUMENTS,

        /** Nothing measured (yet): the A of the Settings. */
        SETTINGS,
    }

    /** Cents from A = 440 Hz. */
    val cents: Double get() = 1200 * log2(a4 / 440.0)

    /** The same reference with the base heard [cents] higher (a take sung over a transposed base). */
    fun moved(cents: Double): TuningReference = copy(a4 = a4 * 2.0.pow(cents / 1200))

    companion object {
        /** A song and the takes sung over it: the tuning of its base when clear. */
        fun ofBase(key: KeyTrack?, settingsA4: Double): TuningReference = when {
            key == null -> TuningReference(settingsA4, Source.SETTINGS)
            key.tuning.clear -> TuningReference(key.tuning.a4, Source.BASE)
            else -> TuningReference(settingsA4, Source.UNSURE)
        }

        /** A free recording: the tuning of its instruments when there are some and it is clear. */
        fun ofRecording(tuning: Tuning?, settingsA4: Double): TuningReference = when {
            tuning == null -> TuningReference(settingsA4, Source.SETTINGS)
            !tuning.instruments -> TuningReference(settingsA4, Source.NO_INSTRUMENTS)
            tuning.clear -> TuningReference(tuning.a4, Source.RECORDING)
            else -> TuningReference(settingsA4, Source.UNSURE)
        }
    }
}

/**
 * Measures the [Tuning] of audio fed in blocks ([add]), then [finish]. The channels are
 * averaged. Only sounds that last count (a drum hit changes from one window to the next). The
 * tuning comes from 100 Hz to 1 kHz: the notes themselves, not the high overtones, which
 * strings play a little sharp. In a mix the voice hardly moves it, as the band holds many more
 * notes (measured on real songs: less than one cent).
 */
class TuningAnalyzer(private val sampleRate: Int) {
    // About a third of a second: enough to tell apart notes a few cents from each other.
    private val size = if (sampleRate > 60_000) 32768 else 16384
    private val hop = size / 4
    private val fft = FactorFft(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private val ring = FloatArray(size)
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private var filled = 0L
    private var sinceLast = 0

    private val from = max(2, (MIN_HZ * size / sampleRate).toInt())
    private val to = min(size / 2 - 2, (MAX_HZ * size / sampleRate).toInt())
    private val magnitude = FloatArray(to + 2)

    /** Peaks of the previous window (cents from A = 440 Hz, sorted), to keep only lasting sounds. */
    private var previous = DoubleArray(0)
    private var current = DoubleArray(64)

    /**
     * Per note (semitones from A = 440 Hz, + [OFFSET]): the sum of weight × direction of its
     * offset, and of the weights alone (the two match when the note always has the same offset).
     */
    private val noteRe = DoubleArray(NOTES)
    private val noteIm = DoubleArray(NOTES)
    private val noteWeight = DoubleArray(NOTES)

    fun add(samples: FloatArray, frames: Int, channels: Int) {
        for (f in 0 until frames) {
            var mono = 0f
            for (c in 0 until channels) mono += samples[f * channels + c]
            ring[(filled % size).toInt()] = mono / channels
            filled++
            if (filled >= size && ++sinceLast >= hop) {
                sinceLast = 0
                analyseWindow()
            }
        }
    }

    private fun analyseWindow() {
        val start = (filled % size).toInt()
        for (i in 0 until size) {
            re[i] = ring[(start + i) % size] * window[i]
            im[i] = 0f
        }
        fft.forward(re, im)
        var loudest = 0f
        for (k in from - 1..to + 1) {
            magnitude[k] = sqrt(re[k] * re[k] + im[k] * im[k])
            if (k in from..to && magnitude[k] > loudest) loudest = magnitude[k]
        }
        if (loudest <= 0f) {
            previous = DoubleArray(0)
            return
        }
        var count = 0
        for (k in from..to) {
            val m = magnitude[k]
            if (m < loudest * MIN_SHARE || m <= magnitude[k - 1] || m < magnitude[k + 1]) continue
            // Where the peak really is, between two bins (parabola through three log magnitudes).
            val a = ln(magnitude[k - 1] + 1e-9)
            val b = ln(m + 1e-9)
            val c = ln(magnitude[k + 1] + 1e-9)
            val delta = (0.5 * (a - c) / (a - 2 * b + c)).let { if (it.isNaN()) 0.0 else it.coerceIn(-0.5, 0.5) }
            val hz = (k + delta) * sampleRate / size
            val cents = 1200 * log2(hz / 440.0)
            if (count == current.size) current = current.copyOf(count * 2)
            current[count++] = cents
            if (!lasted(cents)) continue
            val weight = sqrt(m.toDouble())
            val note = round(cents / 100).toInt()
            val index = note + OFFSET
            if (index !in 0 until NOTES) continue
            val angle = 2 * PI * (cents - note * 100) / 100
            noteRe[index] += weight * cos(angle)
            noteIm[index] += weight * sin(angle)
            noteWeight[index] += weight
        }
        previous = current.copyOf(count).also { it.sort() }
    }

    /** A peak at [cents] was already there in the previous window. */
    private fun lasted(cents: Double): Boolean {
        val p = previous
        if (p.isEmpty()) return false
        var lo = 0
        var hi = p.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (p[mid] < cents) lo = mid + 1 else hi = mid
        }
        return (lo < p.size && abs(p[lo] - cents) < STABLE_CENTS) || (lo > 0 && abs(p[lo - 1] - cents) < STABLE_CENTS)
    }

    fun finish(): Tuning {
        val weights = DoubleArray(NOTES) { hypot(noteRe[it], noteIm[it]) }
        val total = weights.sum()
        val steadiness = if (total > 0) total / noteWeight.sum() else 0.0
        // Notes heard too little to be trusted on their own are left out.
        val kept = (0 until NOTES).filter { total > 0 && weights[it] >= total * MIN_NOTE_SHARE }
        if (kept.isEmpty()) return Tuning(0.0, 50.0, 0, steadiness)
        val offsets = kept.map { atan2(noteIm[it], noteRe[it]) * 50 / PI }
        val w = kept.map { weights[it] }
        // The middle value on a circle (−50 and +50 cents are the same place): the offset with
        // the smallest weighted distance to all the others.
        var best = offsets[0]
        var bestCost = Double.MAX_VALUE
        for (candidate in offsets) {
            var cost = 0.0
            for (j in offsets.indices) cost += w[j] * abs(wrap(offsets[j] - candidate))
            if (cost < bestCost) {
                bestCost = cost
                best = candidate
            }
        }
        var squares = 0.0
        for (j in offsets.indices) squares += w[j] * wrap(offsets[j] - best).let { it * it }
        return Tuning(best, sqrt(squares / w.sum()), kept.size, steadiness)
    }

    private companion object {
        const val MIN_HZ = 100.0
        const val MAX_HZ = 1000.0

        /** Peaks quieter than this share of the loudest one in the window are not counted. */
        const val MIN_SHARE = 0.05f

        /** A peak lasts if the previous window had one this close (cents). */
        const val STABLE_CENTS = 15.0

        const val NOTES = 64
        const val OFFSET = 32
        const val MIN_NOTE_SHARE = 0.01

        fun wrap(cents: Double): Double = (cents + 50).mod(100.0) - 50
    }
}
