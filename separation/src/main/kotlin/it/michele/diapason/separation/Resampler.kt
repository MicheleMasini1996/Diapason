package it.michele.diapason.separation

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Converts audio between sample rates (e.g. 48 kHz video soundtracks to the model's 44.1 kHz).
 * Band-limited interpolation: each output sample is a weighted sum of 64 neighbouring input
 * samples (windowed sinc), with a filter that removes what the lower rate cannot hold.
 * Streaming: feed blocks with [process], then call [flush] once at the end.
 */
class Resampler(private val fromRate: Int, private val toRate: Int, private val channels: Int) {

    private val step = fromRate.toDouble() / toRate
    // Below the target Nyquist with room for the transition band (the model ignores >17.6 kHz anyway).
    private val cutoff = 0.90 * min(1.0, toRate.toDouble() / fromRate)

    // Input kept in memory: only what the filter still needs.
    private var buffer = FloatArray(4096 * channels)
    private var bufferFrames = 0
    /** Input frame index of buffer[0]. */
    private var bufferStart = 0L
    /** Position of the next output sample, in input frames. */
    private var position = 0.0

    private val table = FloatArray(HALF * RESOLUTION + 2).also { t ->
        for (i in t.indices) {
            val d = i.toDouble() / RESOLUTION
            t[i] = (kernel(d) * cutoff).toFloat()
        }
    }

    /** Adds [frames] interleaved frames; resampled frames go to [out] (interleaved). */
    fun process(input: FloatArray, frames: Int, out: (FloatArray, Int) -> Unit) {
        append(input, frames)
        emit(out, final = false)
    }

    /** Emits the remaining output (the end of the signal is followed by silence). */
    fun flush(out: (FloatArray, Int) -> Unit) {
        val silence = FloatArray(HALF * 2 * channels)
        append(silence, HALF * 2)
        emit(out, final = true)
    }

    private var inputTotal = 0L
    private var outputEmitted = 0L

    private fun append(input: FloatArray, frames: Int) {
        val needed = (bufferFrames + frames) * channels
        if (needed > buffer.size) buffer = buffer.copyOf(max(needed, buffer.size * 2))
        System.arraycopy(input, 0, buffer, bufferFrames * channels, frames * channels)
        bufferFrames += frames
    }

    private fun emit(out: (FloatArray, Int) -> Unit, final: Boolean) {
        // On flush, stop at the true end of the input (the appended silence is only padding).
        if (!final) inputTotal = bufferStart + bufferFrames
        val limitFrames = if (final) ((inputTotal) / step).toLong() else Long.MAX_VALUE
        val result = FloatArray(((bufferFrames / step).toInt() + 2) * channels)
        var count = 0
        while (true) {
            if (outputEmitted >= limitFrames) break
            val center = floor(position).toLong()
            // The filter needs HALF samples after the centre.
            if (center + HALF >= bufferStart + bufferFrames) break
            val frac = position - center
            for (c in 0 until channels) {
                var sum = 0.0
                for (j in -HALF + 1..HALF) {
                    val index = center + j - bufferStart
                    if (index < 0) continue
                    val d = kotlin.math.abs(j - frac)
                    sum += buffer[(index * channels + c).toInt()] * tap(d)
                }
                result[count * channels + c] = sum.toFloat()
            }
            count++
            outputEmitted++
            position += step
        }
        if (count > 0) out(result, count)
        // Drop input no longer needed by the filter.
        val keepFrom = max(bufferStart, floor(position).toLong() - HALF)
        val drop = (keepFrom - bufferStart).toInt()
        if (drop > 0) {
            System.arraycopy(buffer, drop * channels, buffer, 0, (bufferFrames - drop) * channels)
            bufferFrames -= drop
            bufferStart += drop
        }
    }

    private fun tap(distance: Double): Float {
        val x = distance * RESOLUTION
        val i = x.toInt()
        if (i >= HALF * RESOLUTION) return 0f
        val f = (x - i).toFloat()
        return table[i] * (1 - f) + table[i + 1] * f
    }

    /** sinc(cutoff·d) shaped by a Kaiser-like window that reaches zero at ±HALF. */
    private fun kernel(d: Double): Double {
        if (d >= HALF) return 0.0
        val x = PI * cutoff * d
        val sinc = if (d == 0.0) 1.0 else sin(x) / x
        val r = d / HALF
        val window = besselI0(BETA * sqrt(1 - r * r)) / besselI0(BETA)
        return sinc * window
    }

    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        var k = 1
        while (term > 1e-12 * sum) {
            term *= (x / (2 * k)) * (x / (2 * k))
            sum += term
            k++
        }
        return sum
    }

    private companion object {
        const val HALF = 32
        const val RESOLUTION = 512
        const val BETA = 8.0
    }
}
