package it.michele.diapason.audio.piano

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * Plays the piano through the phone's music output, with as little delay as the phone allows.
 *
 * While [start]ed, a dedicated thread renders [PianoSynth] in small blocks and writes them out;
 * key presses reach it through a queue, so they sound within a few milliseconds. The output is
 * kept open (with silence) while the piano screen is visible: opening it again for every note
 * would delay the first one. Safe to call from any thread.
 */
class PianoPlayer(context: Context) {

    private sealed interface Event {
        data class NoteOn(val midi: Int) : Event
        data class NoteOff(val midi: Int) : Event
        data class Sustain(val down: Boolean) : Event
        data class Reference(val a4: Double) : Event
        data object AllOff : Event
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private var running: Renderer? = null // guarded by lock

    /** True between [start] and [stop], unless the output was lost meanwhile. */
    val isRunning: Boolean get() = synchronized(lock) { running != null }

    /** Opens the output and starts playing [samples], tuned to [a4]. Does nothing if already started. */
    fun start(samples: PianoSampleSet, a4: Double) {
        synchronized(lock) {
            if (running != null) return
            val renderer = Renderer(samples, a4)
            running = renderer
            thread(name = "PianoPlayer") { renderer.run() }
        }
    }

    /** Lets the sounding notes fade quickly, then closes the output. */
    fun stop() {
        synchronized(lock) {
            running?.stopping = true
            running = null
        }
    }

    fun noteOn(midi: Int) = send(Event.NoteOn(midi))
    fun noteOff(midi: Int) = send(Event.NoteOff(midi))
    fun setSustain(down: Boolean) = send(Event.Sustain(down))
    fun setReference(a4: Double) = send(Event.Reference(a4))
    fun allNotesOff() = send(Event.AllOff)

    private fun send(event: Event) {
        synchronized(lock) { running }?.run { events.add(event) }
    }

    /** One opening of the output, from [start] to [stop]; a new start gets a new one. */
    private inner class Renderer(private val samples: PianoSampleSet, private val a4: Double) {
        val events = ConcurrentLinkedQueue<Event>()
        @Volatile var stopping = false

        fun run() {
            try {
                render()
            } finally {
                synchronized(lock) { if (running === this) running = null }
            }
        }

        private fun render() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val burst = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
                ?.toIntOrNull()?.takeIf { it in 32..2048 } ?: 256
            val track = createTrack(burst) ?: return
            val synth = PianoSynth(track.sampleRate, samples).also { it.a4 = a4 }
            val block = FloatArray(burst * 2)
            // Start with the smallest buffer and grow it by one block each time the phone falls
            // behind: the shortest delay this phone can keep without crackling.
            var bufferFrames = min(track.bufferCapacityInFrames, 2 * burst)
            track.bufferSizeInFrames = bufferFrames
            var underruns = 0
            var stopFrames = -1 // frames left to render after stop, for the fade
            track.play()
            try {
                while (true) {
                    if (stopping && stopFrames < 0) {
                        synth.allNotesOff()
                        stopFrames = (STOP_FADE_SECONDS * track.sampleRate).toInt()
                    }
                    if (stopFrames < 0) {
                        while (true) {
                            when (val e = events.poll() ?: break) {
                                is Event.NoteOn -> synth.noteOn(e.midi)
                                is Event.NoteOff -> synth.noteOff(e.midi)
                                is Event.Sustain -> synth.setSustain(e.down)
                                is Event.Reference -> synth.a4 = e.a4
                                Event.AllOff -> synth.allNotesOff()
                            }
                        }
                    } else if (stopFrames <= 0 || synth.isIdle) {
                        break
                    }
                    synth.render(block, burst)
                    if (track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING) < 0) break // output gone
                    if (stopFrames > 0) stopFrames -= burst
                    if (track.underrunCount > underruns) {
                        underruns = track.underrunCount
                        bufferFrames = min(track.bufferCapacityInFrames, bufferFrames + burst)
                        track.bufferSizeInFrames = bufferFrames
                    }
                }
            } finally {
                runCatching { track.stop() }
                track.release()
            }
        }

        private fun createTrack(burst: Int): AudioTrack? {
            // The device's native rate avoids resampling in the mixer.
            val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48_000
            val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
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
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                    .setBufferSizeInBytes(max(minBytes, MAX_BUFFER_BURSTS * burst * 2 * Float.SIZE_BYTES))
                    .build()
            } catch (e: UnsupportedOperationException) {
                return null
            }
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return null
            }
            return track
        }
    }

    private companion object {
        const val STOP_FADE_SECONDS = 0.15
        const val MAX_BUFFER_BURSTS = 8
    }
}
