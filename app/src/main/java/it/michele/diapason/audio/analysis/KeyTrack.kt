package it.michele.diapason.audio.analysis

import it.michele.diapason.separation.FactorFft
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.round
import kotlin.math.sqrt

/**
 * The key of the music, moment by moment, worked out from the harmony of the base.
 *
 * Every [hopSeconds] there is a window: its key ([keys]: 0-11 = major on that note, C = 0;
 * 12-23 = minor; -1 = no music) and the notes that fit there ([allowed], 12 flags from C):
 * the notes of the scale, plus any note the band plays a lot (borrowed chords, blue notes).
 * So modulations and variations are followed. [tuning] is how far the band is from
 * A = 440 Hz. [loudness] (dB, one value per window) helps find where the music starts.
 */
@Serializable
class KeyTrack(
    val hopSeconds: Double,
    val keys: IntArray,
    val allowed: List<BooleanArray>,
    val tuning: Tuning,
    val loudness: FloatArray,
) {
    fun windowAt(seconds: Double): Int = (seconds / hopSeconds).toInt().coerceIn(0, keys.size - 1)

    /** The notes that fit at [seconds] (song time); null where there is no music. */
    fun allowedAt(seconds: Double): BooleanArray? {
        if (keys.isEmpty()) return null
        val w = windowAt(seconds)
        return if (keys[w] < 0) null else allowed[w]
    }

    companion object {
        const val VERSION = 3
    }
}

/**
 * Builds a [KeyTrack] from audio fed in blocks ([add]), then [finish]. Mono is enough: the
 * channels are averaged. About one second of work per minute of music.
 */
class KeyAnalyzer(private val sampleRate: Int) {
    private val size = 8192
    private val hop = 4096
    private val fft = FactorFft(size)
    private val window = FloatArray(size) { (0.5 - 0.5 * cos(2 * PI * it / size)).toFloat() }
    private val re = FloatArray(size)
    private val im = FloatArray(size)
    private val ring = FloatArray(size)
    private var filled = 0
    private var sinceLast = 0

    /** Spectrum energy folded on one octave in 10-cent steps (120 bins), per block of about 2 s. */
    private val framesPerBlock = maxOf(1, (2.0 * sampleRate / hop).toInt())
    private val blocks = ArrayList<FloatArray>()
    private val blockEnergy = ArrayList<Double>()
    private var current = FloatArray(120)
    private var currentEnergy = 0.0
    private var framesInBlock = 0

    /** The band's tuning, measured on the same sound. */
    private val tuning = TuningAnalyzer(sampleRate)

    // Which fine bin each FFT bin falls in (relative to A = 440 Hz), -1 outside 80 Hz-5 kHz.
    private val binOf = IntArray(size / 2) { k ->
        val f = k.toDouble() * sampleRate / size
        if (f < 80 || f > 5000) -1 else {
            val cents = 1200 * ln(f / 440.0) / ln(2.0) + 900 // C = 0
            (Math.floorMod(round(cents / 10).toInt(), 120))
        }
    }

    fun add(samples: FloatArray, frames: Int, channels: Int) {
        tuning.add(samples, frames, channels)
        for (f in 0 until frames) {
            var mono = 0f
            for (c in 0 until channels) mono += samples[f * channels + c]
            ring[filled % size] = mono / channels
            filled++
            if (filled >= size && ++sinceLast >= hop) {
                sinceLast = 0
                analyseFrame()
            }
        }
    }

    private fun analyseFrame() {
        val startIndex = filled % size
        var energy = 0.0
        for (i in 0 until size) {
            val x = ring[(startIndex + i) % size]
            energy += x * x
            re[i] = x * window[i]
            im[i] = 0f
        }
        fft.forward(re, im)
        for (k in 1 until size / 2) {
            val b = binOf[k]
            if (b < 0) continue
            // Square root: loud bass notes should not hide everything else.
            current[b] += sqrt(sqrt(re[k] * re[k] + im[k] * im[k]))
        }
        currentEnergy += energy / size
        if (++framesInBlock == framesPerBlock) closeBlock()
    }

    private fun closeBlock() {
        blocks += current
        blockEnergy += currentEnergy / framesInBlock.coerceAtLeast(1)
        current = FloatArray(120)
        currentEnergy = 0.0
        framesInBlock = 0
    }

    /** Windows of 8 seconds every 2 seconds. */
    fun finish(): KeyTrack {
        if (framesInBlock > 0) closeBlock()
        val n = blocks.size
        val loudness = FloatArray(n) { (10 * log10(blockEnergy[it] + 1e-12)).toFloat() }
        val hopSeconds = framesPerBlock.toDouble() * hop / sampleRate
        val bandTuning = tuning.finish()
        if (n == 0) return KeyTrack(hopSeconds, IntArray(0), emptyList(), bandTuning, loudness)

        // Chroma per block: energy within ±50 cents of each note, the band's tuning included
        // (its best guess even when unsure: it only has to be right within a quarter tone).
        val shift = round(bandTuning.cents / 10).toInt()
        val chroma = blocks.map { b ->
            DoubleArray(12) { pc -> (-4..5).sumOf { d -> b[Math.floorMod(pc * 10 + shift + d, 120)].toDouble() } }
        }
        val quiet = loudness.max() - 30
        val windowBlocks = 4
        val scores = Array(n) { DoubleArray(24) }
        val sums = Array(n) { DoubleArray(12) }
        for (t in 0 until n) {
            val from = (t - windowBlocks / 2 + 1).coerceAtLeast(0)
            val to = (t + windowBlocks / 2).coerceAtMost(n - 1)
            for (j in from..to) for (pc in 0 until 12) sums[t][pc] += chroma[j][pc]
            for (k in 0 until 24) scores[t][k] = correlation(sums[t], profile(k))
        }
        // Smooth over time: a key change must be clear for a while to be believed.
        val penalty = 0.25
        val dp = Array(n) { DoubleArray(24) }
        val from = Array(n) { IntArray(24) }
        dp[0] = scores[0].copyOf()
        for (t in 1 until n) {
            val bestPrev = dp[t - 1].indices.maxBy { dp[t - 1][it] }
            for (k in 0 until 24) {
                val stay = dp[t - 1][k]
                val move = dp[t - 1][bestPrev] - penalty
                if (stay >= move) {
                    dp[t][k] = stay + scores[t][k]
                    from[t][k] = k
                } else {
                    dp[t][k] = move + scores[t][k]
                    from[t][k] = bestPrev
                }
            }
        }
        val keys = IntArray(n)
        keys[n - 1] = dp[n - 1].indices.maxBy { dp[n - 1][it] }
        for (t in n - 1 downTo 1) keys[t - 1] = from[t][keys[t]]
        val allowed = List(n) { t ->
            val k = keys[t]
            val tonic = k % 12
            val steps = if (k < 12) MAJOR else MINOR
            val set = BooleanArray(12)
            for (s in steps) set[(tonic + s) % 12] = true
            val max = sums[t].max()
            for (pc in 0 until 12) if (max > 0 && sums[t][pc] >= 0.6 * max) set[pc] = true
            set
        }
        for (t in 0 until n) if (loudness[t] < quiet) keys[t] = -1
        return KeyTrack(hopSeconds, keys, allowed, bandTuning, loudness)
    }

    companion object {
        /** Major scale, and minor with both the natural and the raised 7th. */
        private val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        private val MINOR = intArrayOf(0, 2, 3, 5, 7, 8, 10, 11)

        // Krumhansl-Kessler key profiles: how much each note "belongs" to a key.
        private val MAJOR_PROFILE = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        private val MINOR_PROFILE = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

        private fun profile(key: Int): DoubleArray {
            val base = if (key < 12) MAJOR_PROFILE else MINOR_PROFILE
            val tonic = key % 12
            return DoubleArray(12) { pc -> base[Math.floorMod(pc - tonic, 12)] }
        }

        private fun correlation(a: DoubleArray, b: DoubleArray): Double {
            val ma = a.average()
            val mb = b.average()
            var num = 0.0
            var da = 0.0
            var db = 0.0
            for (i in a.indices) {
                num += (a[i] - ma) * (b[i] - mb)
                da += (a[i] - ma) * (a[i] - ma)
                db += (b[i] - mb) * (b[i] - mb)
            }
            return if (da == 0.0 || db == 0.0) 0.0 else num / sqrt(da * db)
        }
    }
}
