package it.michele.diapason.audio.metronome

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

/** A tick as heard from the speaker, for the visual beat. [seq] grows by one per tick. */
data class VisualTick(val seq: Long, val beat: Int, val sub: Int, val bar: Int, val kind: TickKind)

/**
 * The metronome, shared by the screen and the background service.
 *
 * Timing never depends on timers: a dedicated audio thread writes small blocks of samples to an
 * [AudioTrack] and mixes each click in at the exact frame computed by [MetronomeScheduler].
 * The audio hardware clock therefore sets the tempo, so clicks are as steady as the sound card.
 */
class MetronomeEngine private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = MetronomePrefs(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _settings = MutableStateFlow(MetronomeSettings())
    val settings: StateFlow<MetronomeSettings> = _settings.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Tempo being played now: above the set tempo while the speed trainer raises it. */
    private val _liveBpm = MutableStateFlow(_settings.value.bpm)
    val liveBpm: StateFlow<Int> = _liveBpm.asStateFlow()

    private var renderer: Renderer? = null
    private var saveJob: Job? = null

    init {
        scope.launch {
            val saved = prefs.load()
            _settings.value = saved
            _liveBpm.value = saved.bpm
        }
    }

    fun update(transform: (MetronomeSettings) -> MetronomeSettings) {
        val old = _settings.value
        val new = transform(old)
        if (new == old) return
        _settings.value = new
        renderer?.apply(new)
        if (new.bpm != old.bpm || !new.trainer.enabled || renderer == null) _liveBpm.value = new.bpm
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(500)
            prefs.save(new)
        }
    }

    fun start() {
        if (renderer != null) return
        _liveBpm.value = _settings.value.bpm
        renderer = Renderer(_settings.value).also { it.start() }
        _isPlaying.value = true
        MetronomeService.start(appContext)
    }

    fun stop() {
        val r = renderer ?: return
        renderer = null
        r.shutdown()
        _isPlaying.value = false
        _liveBpm.value = _settings.value.bpm
    }

    fun toggle() = if (renderer != null) stop() else start()

    /** The tick the listener is hearing right now (null when stopped or before the first one). */
    fun audibleTick(): VisualTick? = renderer?.audibleTick()

    private fun onRendererFailed(r: Renderer) {
        scope.launch {
            if (renderer === r) stop()
        }
    }

    private inner class Renderer(initial: MetronomeSettings) : Thread("Metronome") {
        @Volatile private var running = true
        @Volatile private var sound = initial.sound
        @Volatile private var gain = loudness(initial.volume)

        private val rate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC).takeIf { it > 0 } ?: 48_000
        private val scheduler = MetronomeScheduler(rate, initial.toConfig())
        private val sounds = ClickSounds(rate)

        // Clicks currently sounding; fixed arrays so the audio loop never allocates.
        private val voiceSamples = arrayOfNulls<FloatArray>(MAX_VOICES)
        private val voicePos = IntArray(MAX_VOICES)
        private val voiceGain = FloatArray(MAX_VOICES)

        // Recent ticks with their frame number, for the visual beat (guarded by historyLock).
        private val historyLock = Any()
        private val histFrame = LongArray(HISTORY)
        private val histBeat = IntArray(HISTORY)
        private val histSub = IntArray(HISTORY)
        private val histBar = IntArray(HISTORY)
        private val histKind = IntArray(HISTORY)
        private var histCount = 0L

        @Volatile private var track: AudioTrack? = null
        private val timestamp = AudioTimestamp()
        private var framesWritten = 0L
        private var reportedBpm = initial.bpm

        private val sink = TickSink { offset, kind, beat, sub, bar ->
            startVoice(sounds.samples(sound, kind), offset)
            synchronized(historyLock) {
                val i = (histCount % HISTORY).toInt()
                histFrame[i] = framesWritten + offset
                histBeat[i] = beat
                histSub[i] = sub
                histBar[i] = bar
                histKind[i] = kind.ordinal
                histCount++
            }
        }

        fun apply(s: MetronomeSettings) {
            scheduler.setConfig(s.toConfig())
            sound = s.sound
            gain = loudness(s.volume)
        }

        fun shutdown() {
            running = false
            join(1_000)
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val t = createTrack()
            if (t == null) {
                onRendererFailed(this)
                return
            }
            track = t
            val block = FloatArray(BLOCK_FRAMES)
            try {
                t.play()
                while (running) {
                    block.fill(0f)
                    scheduler.render(framesWritten, BLOCK_FRAMES, sink)
                    mix(block)
                    var offset = 0
                    while (offset < BLOCK_FRAMES && running) {
                        val n = t.write(block, offset, BLOCK_FRAMES - offset, AudioTrack.WRITE_BLOCKING)
                        if (n < 0) throw IllegalStateException("AudioTrack write failed: $n")
                        offset += n
                    }
                    framesWritten += BLOCK_FRAMES
                    val bpm = scheduler.bpm.roundToInt()
                    if (bpm != reportedBpm) {
                        reportedBpm = bpm
                        _liveBpm.value = bpm
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Metronome audio stopped", e)
                onRendererFailed(this)
            } finally {
                track = null
                runCatching { t.pause(); t.flush() }
                t.release()
            }
        }

        fun audibleTick(): VisualTick? {
            val t = track ?: return null
            val played = synchronized(timestamp) {
                if (t.getTimestamp(timestamp)) {
                    timestamp.framePosition + (System.nanoTime() - timestamp.nanoTime) * rate / 1_000_000_000L
                } else {
                    t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                }
            }
            synchronized(historyLock) {
                val oldest = max(0L, histCount - HISTORY)
                var seq = histCount - 1
                while (seq >= oldest) {
                    val i = (seq % HISTORY).toInt()
                    if (histFrame[i] <= played) {
                        return VisualTick(seq, histBeat[i], histSub[i], histBar[i], TickKind.entries[histKind[i]])
                    }
                    seq--
                }
            }
            return null
        }

        private fun startVoice(samples: FloatArray, offset: Int) {
            if (samples.isEmpty()) return
            // Reuse a finished slot; if all are busy, replace the oldest click.
            var slot = 0
            for (v in 0 until MAX_VOICES) {
                if (voiceSamples[v] == null) {
                    slot = v
                    break
                }
                if (voicePos[v] > voicePos[slot]) slot = v
            }
            voiceSamples[slot] = samples
            voicePos[slot] = -offset
            voiceGain[slot] = gain
        }

        private fun mix(block: FloatArray) {
            for (v in 0 until MAX_VOICES) {
                val samples = voiceSamples[v] ?: continue
                val pos = voicePos[v]
                val g = voiceGain[v]
                val from = max(0, -pos)
                val to = minOf(BLOCK_FRAMES, samples.size - pos)
                for (i in from until to) block[i] += samples[pos + i] * g
                voicePos[v] = pos + BLOCK_FRAMES
                if (voicePos[v] >= samples.size) voiceSamples[v] = null
            }
            for (i in block.indices) block[i] = block[i].coerceIn(-1f, 1f)
        }

        private fun createTrack(): AudioTrack? = try {
            val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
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
                // A few blocks of headroom: enough to survive a busy CPU, small enough to react fast.
                .setBufferSizeInBytes(max(minBytes * 2, BLOCK_FRAMES * 8 * Float.SIZE_BYTES))
                .build()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open audio output", e)
            null
        }
    }

    companion object {
        private const val TAG = "Metronome"
        private const val BLOCK_FRAMES = 256
        private const val MAX_VOICES = 8
        private const val HISTORY = 64

        /** The volume slider feels even when the gain follows a square curve. */
        private fun loudness(volume: Float) = volume.coerceIn(0f, 1f).let { it * it }

        @Volatile private var instance: MetronomeEngine? = null

        fun get(context: Context): MetronomeEngine =
            instance ?: synchronized(this) {
                instance ?: MetronomeEngine(context).also { instance = it }
            }
    }
}
