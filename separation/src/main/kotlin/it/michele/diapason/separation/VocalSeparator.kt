package it.michele.diapason.separation

import kotlin.math.PI
import kotlin.math.cos

/**
 * Settings of an MDX-Net vocal model (as published with the UVR models). The model looks at
 * about 6 seconds of audio at a time, as a spectrogram (a picture of frequencies over time).
 */
data class MdxConfig(
    val nFft: Int = 7680,
    val hop: Int = 1024,
    val dimF: Int = 3072,
    val dimT: Int = 256,
    /** Loudness correction published with the model. */
    val compensate: Float = 1.009f,
    val sampleRate: Int = 44_100,
) {
    /** Samples per model call. */
    val chunk: Int get() = hop * (dimT - 1)
    val trim: Int get() = nFft / 2
    /** Useful samples per call: the edges of each chunk are only context. */
    val generated: Int get() = chunk - 2 * trim
    val tensorSize: Int get() = 4 * dimF * dimT

    companion object {
        /** "Kim_Vocal_2": the model chosen after comparing on the MUSDB18 test songs. */
        val KIM_VOCAL_2 = MdxConfig(compensate = 1.009f)
    }
}

/** The neural network: spectrogram of the mix in, spectrogram of the voice out ([1, 4, dimF, dimT]). */
fun interface SpectrogramModel {
    fun run(input: FloatArray, output: FloatArray)
}

/** Stereo audio at the model's sample rate, readable at any position. */
interface StereoSource {
    val frames: Long

    /** Fills [count] frames from [start]; positions outside 0 until [frames] read as silence. */
    fun read(start: Long, left: FloatArray, right: FloatArray, count: Int)
}

/** Receives the separated audio in order, block by block. */
fun interface StemSink {
    fun write(vocalsLeft: FloatArray, vocalsRight: FloatArray, baseLeft: FloatArray, baseRight: FloatArray, count: Int)
}

/**
 * Splits a song into voice and accompaniment ("base"): the model estimates the voice; the base
 * is exactly the mix minus the voice, so the two always add up to the original.
 */
class VocalSeparator(private val config: MdxConfig, private val model: SpectrogramModel) {

    private val stft = MdxStft(config)

    /** Number of model calls for a song of [frames] samples (for progress and time estimates). */
    fun chunks(frames: Long): Int = ((frames + config.generated - 1) / config.generated).toInt()

    /** Returns false if [isCancelled] stopped it. [onProgress] goes from 0 to 1. */
    fun separate(
        source: StereoSource,
        sink: StemSink,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): Boolean {
        val c = config
        val inL = FloatArray(c.chunk)
        val inR = FloatArray(c.chunk)
        val outL = FloatArray(c.chunk)
        val outR = FloatArray(c.chunk)
        val spec = FloatArray(c.tensorSize)
        val pred = FloatArray(c.tensorSize)
        val vocL = FloatArray(c.generated)
        val vocR = FloatArray(c.generated)
        val baseL = FloatArray(c.generated)
        val baseR = FloatArray(c.generated)

        val total = chunks(source.frames)
        var start = 0L
        var done = 0
        while (start < source.frames) {
            if (isCancelled()) return false
            // The window starts trim samples early: those and the last trim are context only.
            source.read(start - c.trim, inL, inR, c.chunk)
            stft.forward(inL, inR, spec)
            model.run(spec, pred)
            stft.inverse(pred, outL, outR)

            val count = minOf(c.generated.toLong(), source.frames - start).toInt()
            for (i in 0 until count) {
                val vl = outL[c.trim + i] * c.compensate
                val vr = outR[c.trim + i] * c.compensate
                vocL[i] = vl
                vocR[i] = vr
                baseL[i] = inL[c.trim + i] - vl
                baseR[i] = inR[c.trim + i] - vr
            }
            sink.write(vocL, vocR, baseL, baseR, count)
            start += c.generated
            onProgress(++done / total.toFloat())
        }
        return true
    }
}

/**
 * Short-time Fourier transform with exactly the conventions the model was trained with
 * (PyTorch's stft/istft, centred frames, reflect padding, periodic Hann window).
 * Both stereo channels go through one complex FFT (left as real part, right as imaginary part).
 */
class MdxStft(private val c: MdxConfig) {
    private val n = c.nFft
    private val pad = n / 2
    private val window = FloatArray(n) { (0.5 - 0.5 * cos(2.0 * PI * it / n)).toFloat() }
    private val fft = FactorFft(n)
    private val re = FloatArray(n)
    private val im = FloatArray(n)
    private val paddedL = FloatArray(c.chunk + n)
    private val paddedR = FloatArray(c.chunk + n)
    private val accL = DoubleArray(c.chunk + n)
    private val accR = DoubleArray(c.chunk + n)
    private val norm = DoubleArray(c.chunk + n).also { norm ->
        for (t in 0 until c.dimT) for (j in 0 until n) norm[t * c.hop + j] += window[j].toDouble() * window[j]
    }

    /** [left]/[right] hold chunk samples; [out] receives [4, dimF, dimT]: L.re, L.im, R.re, R.im. */
    fun forward(left: FloatArray, right: FloatArray, out: FloatArray) {
        reflectPad(left, paddedL)
        reflectPad(right, paddedR)
        val f = c.dimF
        val t = c.dimT
        for (frame in 0 until t) {
            val offset = frame * c.hop
            for (j in 0 until n) {
                re[j] = paddedL[offset + j] * window[j]
                im[j] = paddedR[offset + j] * window[j]
            }
            fft.forward(re, im)
            for (k in 0 until f) {
                val mirror = if (k == 0) 0 else n - k
                val zr = re[k]
                val zi = im[k]
                val mr = re[mirror]
                val mi = im[mirror]
                // Split the two real signals: L = (Z[k] + conj Z[−k]) / 2, R = (Z[k] − conj Z[−k]) / 2i.
                out[(0 * f + k) * t + frame] = 0.5f * (zr + mr)
                out[(1 * f + k) * t + frame] = 0.5f * (zi - mi)
                out[(2 * f + k) * t + frame] = 0.5f * (zi + mi)
                out[(3 * f + k) * t + frame] = -0.5f * (zr - mr)
            }
        }
    }

    /** Back to audio: [spec] is [4, dimF, dimT]; fills chunk samples per channel. */
    fun inverse(spec: FloatArray, left: FloatArray, right: FloatArray) {
        java.util.Arrays.fill(accL, 0.0)
        java.util.Arrays.fill(accR, 0.0)
        val f = c.dimF
        val t = c.dimT
        for (frame in 0 until t) {
            java.util.Arrays.fill(re, 0f)
            java.util.Arrays.fill(im, 0f)
            for (k in 0 until f) {
                val lr = spec[(0 * f + k) * t + frame]
                val li = if (k == 0) 0f else spec[(1 * f + k) * t + frame] // a real signal has a real DC bin
                val rr = spec[(2 * f + k) * t + frame]
                val ri = if (k == 0) 0f else spec[(3 * f + k) * t + frame]
                // Z = L + i·R, with each spectrum completed by its mirror image (conjugate).
                re[k] = lr - ri
                im[k] = li + rr
                if (k > 0) {
                    re[n - k] = lr + ri
                    im[n - k] = -li + rr
                }
            }
            fft.inverse(re, im)
            val offset = frame * c.hop
            for (j in 0 until n) {
                accL[offset + j] += re[j] / n * window[j]
                accR[offset + j] += im[j] / n * window[j]
            }
        }
        for (i in 0 until c.chunk) {
            val w = norm[pad + i].coerceAtLeast(1e-8)
            left[i] = (accL[pad + i] / w).toFloat()
            right[i] = (accR[pad + i] / w).toFloat()
        }
    }

    /** numpy/PyTorch "reflect": [x3 x2 x1 | x0 … xn−1 | xn−2 xn−3 …], without repeating the edge. */
    private fun reflectPad(x: FloatArray, out: FloatArray) {
        val len = c.chunk
        System.arraycopy(x, 0, out, pad, len)
        for (j in 0 until pad) {
            out[pad - 1 - j] = x[j + 1]
            out[pad + len + j] = x[len - 2 - j]
        }
    }
}

/** A whole song held in memory (tests, short clips). */
class FloatArraySource(private val left: FloatArray, private val right: FloatArray) : StereoSource {
    override val frames: Long get() = left.size.toLong()

    override fun read(start: Long, left: FloatArray, right: FloatArray, count: Int) {
        for (i in 0 until count) {
            val p = start + i
            if (p in 0 until frames) {
                left[i] = this.left[p.toInt()]
                right[i] = this.right[p.toInt()]
            } else {
                left[i] = 0f
                right[i] = 0f
            }
        }
    }
}
