package it.michele.diapason.audio.piano

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * One recorded piano note: interleaved stereo 16-bit samples, starting at the hammer and already
 * faded out at the end.
 */
class PianoSample(val midi: Int, val sampleRate: Int, val data: ShortArray) {
    val frames: Int get() = data.size / 2
}

/** The recorded notes. Keys without their own recording use the nearest one, retuned. */
class PianoSampleSet(val samples: List<PianoSample>) {
    init {
        require(samples.isNotEmpty())
    }

    fun nearest(midi: Int): PianoSample = samples.minBy { abs(it.midi - midi) }

    /** Memory used by the samples, in bytes. */
    val bytes: Long get() = samples.sumOf { it.data.size * 2L }
}

/**
 * The sound of the piano: many notes at once, built from recorded notes. No Android code, so it
 * can be unit-tested.
 *
 * Each key plays the nearest recording, read faster or slower to reach its pitch (at most one
 * semitone away, which a listener does not notice). Like on a real piano, releasing a key stops
 * the note within a fraction of a second (the damper), unless the sustain pedal is down; the top
 * keys have no damper and ring on. Every change of sound goes through a short fade, never a cut,
 * so there are no clicks. A limiter keeps big chords from clipping.
 *
 * Used by one thread only.
 */
class PianoSynth(private val outputRate: Int, private val samples: PianoSampleSet) {

    private class Voice {
        var sample: PianoSample? = null // null = free
        var midi = 0
        var position = 0.0 // in frames of the sample
        var step = 0.0
        var gain = 1.0
        var fade = 1.0 // gain multiplier per frame; 1 = not fading
        var age = 0L // larger = started later
        val isFree: Boolean get() = sample == null
        val isFading: Boolean get() = fade < 1.0
    }

    private val voices = Array(MAX_VOICES) { Voice() }
    private val keyDown = BooleanArray(128)
    private var sustain = false
    private var started = 0L
    private var limiterLevel = 0.0
    private val limiterRelease = 1.0 - 1.0 / (LIMITER_RELEASE_SECONDS * outputRate)

    /** The reference A in Hz: notes started from now on follow it. */
    var a4: Double = 440.0

    /** Number of notes still sounding. */
    val activeVoices: Int get() = voices.count { !it.isFree }

    val isIdle: Boolean get() = voices.all { it.isFree }

    fun noteOn(midi: Int) {
        if (midi !in 0..127) return
        keyDown[midi] = true
        // Striking a key that still sounds: the old sound gives way to the new one.
        for (v in voices) if (!v.isFree && v.midi == midi && !v.isFading) v.fadeOut(RESTRIKE_FADE_SECONDS)
        // Too many notes: the oldest gives way.
        if (voices.count { !it.isFree && !it.isFading } >= SOFT_VOICE_LIMIT) {
            voices.filter { !it.isFree && !it.isFading }.minBy { it.age }.fadeOut(STEAL_FADE_SECONDS)
        }
        val sample = samples.nearest(midi)
        val voice = voices.firstOrNull { it.isFree }
            ?: voices.minBy { if (it.isFading) it.gain else 2.0 + it.age } // rare: cut the quietest
        voice.sample = sample
        voice.midi = midi
        voice.position = 0.0
        voice.step = sample.sampleRate.toDouble() / outputRate * 2.0.pow((midi - sample.midi) / 12.0) * a4 / 440.0
        voice.gain = 1.0
        voice.fade = 1.0
        voice.age = ++started
    }

    fun noteOff(midi: Int) {
        if (midi !in 0..127) return
        keyDown[midi] = false
        if (!sustain) damp(midi)
    }

    /** The sustain pedal: while down, released keys keep sounding. */
    fun setSustain(down: Boolean) {
        if (sustain == down) return
        sustain = down
        if (!down) for (midi in keyDown.indices) if (!keyDown[midi]) damp(midi)
    }

    /** Stops every note quickly (all keys up, pedal up). */
    fun allNotesOff() {
        keyDown.fill(false)
        sustain = false
        for (v in voices) if (!v.isFree) v.fadeOut(STEAL_FADE_SECONDS)
    }

    /** Writes [frames] interleaved stereo frames into [out], replacing what is there. */
    fun render(out: FloatArray, frames: Int) {
        out.fill(0f, 0, frames * 2)
        for (v in voices) if (!v.isFree) renderVoice(v, out, frames)
        // Limiter: instant on the way down, slow on the way back up.
        for (i in 0 until frames) {
            val l = out[2 * i] * MASTER_GAIN
            val r = out[2 * i + 1] * MASTER_GAIN
            val peak = max(abs(l), abs(r)).toDouble()
            limiterLevel = max(peak, limiterLevel * limiterRelease)
            val g = if (limiterLevel > LIMIT) LIMIT / limiterLevel else 1.0
            out[2 * i] = (l * g).toFloat()
            out[2 * i + 1] = (r * g).toFloat()
        }
    }

    private fun damp(midi: Int) {
        if (midi >= FIRST_KEY_WITHOUT_DAMPER) return
        val seconds = dampSeconds(midi)
        for (v in voices) if (!v.isFree && v.midi == midi && !v.isFading) v.fadeOut(seconds)
    }

    private fun Voice.fadeOut(seconds: Double) {
        // Down to silence (−80 dB) in [seconds], the natural, exponential way a sound dies away.
        val f = 10.0.pow(-4.0 / (seconds * outputRate))
        fade = if (isFading) min(fade, f) else f
    }

    private fun renderVoice(v: Voice, out: FloatArray, frames: Int) {
        val sample = v.sample!!
        val data = sample.data
        val last = sample.frames - 3
        var pos = v.position
        var gain = v.gain
        val step = v.step
        val fade = v.fade
        for (i in 0 until frames) {
            val index = pos.toInt()
            if (index >= last || gain < SILENT) {
                v.sample = null
                return
            }
            // Catmull-Rom cubic interpolation between the four nearest frames: clean even when
            // the recording is read at a different speed.
            val t = pos - index
            val k = 2 * index
            val k0 = if (index > 0) k - 2 else k
            for (c in 0..1) {
                val p0 = data[k0 + c].toDouble()
                val p1 = data[k + c].toDouble()
                val p2 = data[k + 2 + c].toDouble()
                val p3 = data[k + 4 + c].toDouble()
                val value = p1 + 0.5 * t * (p2 - p0 + t * (2 * p0 - 5 * p1 + 4 * p2 - p3 + t * (3 * (p1 - p2) + p3 - p0)))
                out[2 * i + c] += (value * gain * SCALE).toFloat()
            }
            pos += step
            gain *= fade
        }
        v.position = pos
        v.gain = gain
    }

    companion object {
        /** Notes kept sounding before the oldest gives way. */
        const val SOFT_VOICE_LIMIT = 32
        private const val MAX_VOICES = 48

        /** On a grand piano the top keys, from F6, have no damper. */
        const val FIRST_KEY_WITHOUT_DAMPER = 89

        const val RESTRIKE_FADE_SECONDS = 0.08
        const val STEAL_FADE_SECONDS = 0.05
        const val MASTER_GAIN = 1.2f
        const val LIMIT = 0.89 // −1 dB
        private const val LIMITER_RELEASE_SECONDS = 0.3
        private const val SILENT = 1e-4 // −80 dB
        private const val SCALE = 1.0 / 32768

        /** Time for a released note to die away: about 0.8 s in the bass, 0.2 s high up. */
        fun dampSeconds(midi: Int): Double {
            val t = ((midi - 21) / (88.0 - 21)).coerceIn(0.0, 1.0)
            return 0.8 * (0.2 / 0.8).pow(t)
        }
    }
}
