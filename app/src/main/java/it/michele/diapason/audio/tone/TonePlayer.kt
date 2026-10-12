package it.michele.diapason.audio.tone

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Plays reference tones: a warm sine with a few soft harmonics and a smooth envelope.
 *
 * A dedicated thread renders the sound in small blocks, so [play] (retrigger) and [stop] take effect
 * within milliseconds and always through a short fade, never with a click. Safe to call from any thread.
 */
class TonePlayer {

    private sealed interface Command {
        data class Play(val frequency: Double, val durationMillis: Int) : Command
        data object Stop : Command
    }

    /** The audio output and its synth, created once and handed from one render thread to the next. */
    private class Output(val track: AudioTrack, val synth: ToneSynth)

    private val lock = Any()
    private var pending: Command? = null // guarded by lock
    private var renderer: Thread? = null // guarded by lock
    private var released = false // guarded by lock
    private var output: Output? = null // used only by the running render thread, or under lock when none runs
    private val block = FloatArray(BLOCK_FRAMES)

    private val _isPlaying = MutableStateFlow(false)

    /** True from [play] until the tone has fully faded out. */
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Plays [frequency] Hz for about [durationMillis], replacing any tone already playing. */
    fun play(frequency: Double, durationMillis: Int = DEFAULT_DURATION_MS) =
        send(Command.Play(frequency, durationMillis))

    /** Fades the current tone out quickly. */
    fun stop() = send(Command.Stop)

    /** Stops and frees the audio output. The player cannot be used afterwards. */
    fun release() {
        synchronized(lock) {
            released = true
            if (renderer == null) {
                output?.track?.release()
                output = null
            } else {
                pending = Command.Stop
            }
        }
    }

    private fun send(command: Command) {
        synchronized(lock) {
            if (released || (renderer == null && command == Command.Stop)) return
            pending = command
            if (renderer == null) {
                _isPlaying.value = true
                renderer = thread(name = "TonePlayer") { renderLoop() }
            }
        }
    }

    private fun renderLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val out = output ?: createOutput()?.also { synchronized(lock) { output = it } }
        if (out == null) {
            finish()
            return
        }
        val track = out.track
        val synth = out.synth
        track.play()
        while (true) {
            when (val command = synchronized(lock) { pending.also { pending = null } }) {
                is Command.Play -> synth.start(command.frequency, command.durationMillis * track.sampleRate / 1000)
                Command.Stop -> synth.stop()
                null -> Unit
            }
            if (synth.isIdle) {
                track.stop() // plays out the queued tail, then stops
                if (finish()) return
                track.play()
                continue
            }
            synth.render(block, block.size)
            if (track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING) < 0) {
                // The output died (e.g. audio server restart): drop it, a new one is made next time.
                synchronized(lock) { output = null }
                track.release()
                synth.reset()
                finish()
                return
            }
        }
    }

    /** Ends the render thread unless a new command arrived meanwhile. Returns true if it ended. */
    private fun finish(): Boolean = synchronized(lock) {
        if (pending != null && !released && output != null) return false
        pending = null
        renderer = null
        _isPlaying.value = false
        if (released) {
            output?.track?.release()
            output = null
        }
        true
    }

    private fun createOutput(): Output? {
        // The device's native rate avoids resampling in the mixer.
        val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48_000
        val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (minBytes <= 0) return null
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .setBufferSizeInBytes(max(minBytes, BLOCK_FRAMES * 4 * Float.SIZE_BYTES))
                .build()
        } catch (e: UnsupportedOperationException) {
            return null
        }
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return null
        }
        return Output(track, ToneSynth(track.sampleRate))
    }

    companion object {
        const val DEFAULT_DURATION_MS = 1500
        private const val BLOCK_FRAMES = 256
    }
}

/**
 * The sound of [TonePlayer], without any Android code so it can be unit-tested.
 *
 * Harmonic k has amplitude 1/k^tilt: low notes get a brighter spectrum (tilt ≈ 0.9) so they stay
 * audible on small phone speakers that cannot reproduce the fundamental; high notes stay close to a
 * pure sine (tilt ≈ 1.8). The envelope is a smoothstep curve, whose slope is zero at both ends.
 */
internal class ToneSynth(private val sampleRate: Int) {

    private enum class Stage { IDLE, ATTACK, SUSTAIN, RELEASE }

    private val amplitudes = DoubleArray(MAX_HARMONICS)
    private var harmonics = 0
    private var phase = 0.0 // in cycles, 0..1
    private var phaseStep = 0.0
    private var level = 0.0 // envelope position, 0..1
    private var stage = Stage.IDLE
    private var sustainLeft = 0
    private var releaseStep = 0.0
    private val attackStep = 1.0 / (ATTACK_SECONDS * sampleRate)

    // A tone requested while another one sounds: it starts once the old one has faded out.
    private var queuedFrequency = Double.NaN
    private var queuedSamples = 0

    val isIdle: Boolean get() = stage == Stage.IDLE

    fun start(frequency: Double, durationSamples: Int) {
        if (stage == Stage.IDLE) {
            begin(frequency, durationSamples)
        } else {
            queuedFrequency = frequency
            queuedSamples = durationSamples
            fadeOut(RETRIGGER_FADE_SECONDS)
        }
    }

    fun stop() {
        queuedFrequency = Double.NaN
        if (stage != Stage.IDLE) fadeOut(STOP_FADE_SECONDS)
    }

    fun reset() {
        stage = Stage.IDLE
        level = 0.0
        queuedFrequency = Double.NaN
    }

    fun render(out: FloatArray, count: Int) {
        for (i in 0 until count) {
            when (stage) {
                Stage.ATTACK -> {
                    level += attackStep
                    if (level >= 1.0) {
                        level = 1.0
                        stage = Stage.SUSTAIN
                    }
                }
                Stage.SUSTAIN -> if (--sustainLeft <= 0) {
                    stage = Stage.RELEASE
                    releaseStep = 1.0 / (RELEASE_SECONDS * sampleRate)
                }
                Stage.RELEASE -> {
                    level -= releaseStep
                    if (level <= 0.0) {
                        level = 0.0
                        if (queuedFrequency.isNaN()) stage = Stage.IDLE else {
                            begin(queuedFrequency, queuedSamples)
                            queuedFrequency = Double.NaN
                        }
                    }
                }
                Stage.IDLE -> Unit
            }
            out[i] = if (level > 0.0) {
                val envelope = level * level * (3 - 2 * level)
                (GAIN * envelope * oscillator()).toFloat()
            } else {
                0f
            }
            phase += phaseStep
            if (phase >= 1.0) phase -= 1.0
        }
    }

    private fun begin(frequency: Double, durationSamples: Int) {
        val nyquist = sampleRate / 2.0
        val f = frequency.coerceIn(1.0, nyquist * 0.9)
        // Tilt goes from 0.9 at 80 Hz and below to 1.8 at 440 Hz and above (log-frequency scale).
        val t = (ln(f / 80.0) / ln(440.0 / 80.0)).coerceIn(0.0, 1.0)
        val tilt = 0.9 + 0.9 * t
        harmonics = 0
        var sum = 0.0
        for (k in 1..MAX_HARMONICS) {
            if (k > 1 && k * f > nyquist * 0.9) break
            amplitudes[k - 1] = 1.0 / k.toDouble().pow(tilt)
            sum += amplitudes[k - 1]
            harmonics = k
        }
        // Normalised so the peak can never exceed GAIN.
        for (k in 0 until harmonics) amplitudes[k] /= sum

        phaseStep = f / sampleRate
        phase = 0.0
        level = 0.0
        releaseStep = 0.0
        sustainLeft = max(0, durationSamples - ((ATTACK_SECONDS + RELEASE_SECONDS) * sampleRate).toInt())
        stage = Stage.ATTACK
    }

    /** Quick fade; never slower than a fade already in progress. */
    private fun fadeOut(seconds: Double) {
        stage = Stage.RELEASE
        releaseStep = max(releaseStep, 1.0 / (seconds * sampleRate))
    }

    /** Sum of the harmonics; sin(kx) via the Chebyshev recurrence, so only one sin and one cos per sample. */
    private fun oscillator(): Double {
        val angle = 2 * PI * phase
        val s1 = sin(angle)
        val twoCos = 2 * cos(angle)
        var previous = 0.0
        var current = s1
        var sum = amplitudes[0] * s1
        for (k in 1 until harmonics) {
            val nextValue = twoCos * current - previous
            previous = current
            current = nextValue
            sum += amplitudes[k] * current
        }
        return sum
    }

    companion object {
        const val GAIN = 0.5
        const val ATTACK_SECONDS = 0.03
        const val RELEASE_SECONDS = 0.25
        const val RETRIGGER_FADE_SECONDS = 0.02
        const val STOP_FADE_SECONDS = 0.06
        private const val MAX_HARMONICS = 8
    }
}
