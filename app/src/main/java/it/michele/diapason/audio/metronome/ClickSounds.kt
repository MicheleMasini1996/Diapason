package it.michele.diapason.audio.metronome

import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The click samples, synthesised once at the device sample rate (no audio files to ship).
 * Each sound has three variants: accent (strong, higher), normal beat, subdivision (soft).
 */
internal class ClickSounds(private val sampleRate: Int) {

    private val cache: Map<ClickSound, Array<FloatArray>> =
        ClickSound.entries.associateWith { sound -> Array(3) { kind -> make(sound, TickKind.entries[kind]) } }

    /** Samples for [kind]; empty for muted ticks. */
    fun samples(sound: ClickSound, kind: TickKind): FloatArray =
        if (kind == TickKind.MUTED) EMPTY else cache.getValue(sound)[kind.ordinal]

    private fun make(sound: ClickSound, kind: TickKind): FloatArray {
        val gain = when (kind) {
            TickKind.ACCENT -> 1.0
            TickKind.NORMAL -> 0.72
            else -> 0.42
        }
        val raw = when (sound) {
            ClickSound.CLASSICO -> classic(kind)
            ClickSound.LEGNO -> woodblock(kind)
            ClickSound.BEEP -> beep(kind)
            ClickSound.CLAVE -> clave(kind)
        }
        normalise(raw, gain)
        fadeTail(raw)
        return raw
    }

    /** A short, bright sine "tick" with a fast decay, like a mechanical metronome's bell. */
    private fun classic(kind: TickKind): FloatArray {
        val f = pick(kind, 1760.0, 1320.0, 1050.0)
        return render(0.06) { t -> sin(2 * PI * f * t) * exp(-t / 0.009) * attack(t, 0.0005) }
    }

    /** Wood block: a few inharmonic damped modes plus a tiny noise "knock" at the start. */
    private fun woodblock(kind: TickKind): FloatArray {
        val f = pick(kind, 1150.0, 880.0, 760.0)
        val random = Random(7)
        return render(0.09) { t ->
            val body = sin(2 * PI * f * t) * exp(-t / 0.028) +
                0.5 * sin(2 * PI * f * 2.31 * t) * exp(-t / 0.012) +
                0.25 * sin(2 * PI * f * 3.87 * t) * exp(-t / 0.006)
            val knock = random.nextGaussian() * exp(-t / 0.0015) * 0.6
            (body + knock) * attack(t, 0.0003)
        }
    }

    /** Electronic beep: a pure tone with a flat top and soft edges. */
    private fun beep(kind: TickKind): FloatArray {
        val f = pick(kind, 1000.0, 800.0, 600.0)
        val length = 0.05
        return render(length) { t ->
            val edge = min(attack(t, 0.002), attack(length - t, 0.008))
            sin(2 * PI * f * t) * edge
        }
    }

    /** Clave: a very short, hard, high "tock". */
    private fun clave(kind: TickKind): FloatArray {
        val f = pick(kind, 2900.0, 2500.0, 2200.0)
        return render(0.05) { t -> sin(2 * PI * f * t) * exp(-t / 0.011) * attack(t, 0.0002) }
    }

    private fun pick(kind: TickKind, accent: Double, normal: Double, sub: Double) = when (kind) {
        TickKind.ACCENT -> accent
        TickKind.NORMAL -> normal
        else -> sub
    }

    private inline fun render(seconds: Double, f: (Double) -> Double): FloatArray {
        val n = (seconds * sampleRate).toInt()
        return FloatArray(n) { i -> f(i.toDouble() / sampleRate).toFloat() }
    }

    /** Linear ramp from 0 to 1 over [duration] seconds. */
    private fun attack(t: Double, duration: Double) = min(1.0, max(0.0, t / duration))

    private fun normalise(samples: FloatArray, peak: Double) {
        val top = samples.maxOf { abs(it) }.takeIf { it > 0f } ?: return
        val k = (peak * 0.9 / top).toFloat()
        for (i in samples.indices) samples[i] *= k
    }

    /** The last 3 ms always fade to silence, so no sample ends with a pop. */
    private fun fadeTail(samples: FloatArray) {
        val n = min(samples.size, (0.003 * sampleRate).toInt())
        for (i in 0 until n) samples[samples.size - 1 - i] *= i.toFloat() / n
    }

    private companion object {
        val EMPTY = FloatArray(0)
    }
}
