package it.michele.diapason.audio.recorder

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import it.michele.diapason.R
import it.michele.diapason.audio.mic.PitchReading
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.mic.StreamingPitchAnalyzer
import it.michele.diapason.audio.pitch.PitchResult
import it.michele.diapason.data.appDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

data class RecorderState(
    /** The microphone is open (level meter live), recording or not. */
    val listening: Boolean = false,
    val recording: Boolean = false,
    val paused: Boolean = false,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    /** Name of the microphone in use. */
    val inputName: String = "",
    val error: String? = null,
)

data class RecordingResult(
    val file: File,
    val durationMs: Long,
    val sampleRate: Int,
    val channels: Int,
    /** When the first sample of the file reached the microphone (System.nanoTime); 0 = unknown. */
    val firstSampleNanos: Long = 0,
)

/** A microphone the user can choose. */
data class InputDevice(val id: Int, val name: String)

/** Latest input levels, written by the audio thread and read by the UI each frame. */
class LevelMeter {
    @Volatile var peakLeft = 0f
    @Volatile var peakRight = 0f
    @Volatile var rmsLeft = 0f
    @Volatile var rmsRight = 0f
    /** Last time (System.nanoTime) a sample reached full scale. */
    @Volatile var lastClipNanos = 0L
}

/**
 * Recent loudness for the scrolling waveform: one peak per audio block (~20 ms), about 10 s.
 * Written by the audio thread; a slightly torn read by the UI only affects one bar for one frame.
 */
class LiveWaveform(val capacity: Int = 512) {
    val peaks = FloatArray(capacity)
    @Volatile var count = 0L

    internal fun add(peak: Float) {
        peaks[(count % capacity).toInt()] = peak
        count++
    }

    fun clear() {
        count = 0
    }
}

/**
 * High-quality recorder shared by the "Registra" screen and the song takes.
 *
 * One audio thread reads the microphone as 32-bit float at 48 kHz (stereo when the phone allows
 * it), applies the user's gain, updates the meters and, while recording, feeds the file writer.
 * It prefers the UNPROCESSED microphone source: no automatic gain or noise reduction, which
 * would squash the dynamics of music.
 */
class RecorderEngine private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(RecorderState())
    val state: StateFlow<RecorderState> = _state.asStateFlow()

    val meter = LevelMeter()
    val waveform = LiveWaveform()

    private val _pitch = MutableSharedFlow<PitchReading>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Pitch of the input (≈ 94 readings per second) while the microphone is open: one source for all screens. */
    val pitch: SharedFlow<PitchReading> = _pitch.asSharedFlow()

    private val _gain = MutableStateFlow(0f)

    /** Digital input gain in dB (0..24), applied before metering and recording. */
    val gain: StateFlow<Float> = _gain.asStateFlow()
    val gainDb: Float get() = _gain.value
    private var saveGainJob: Job? = null

    /** Chosen microphone, or null for the phone's own. Applies the next time the mic opens. */
    @Volatile var preferredInputId: Int? = null

    private val lock = Any()
    private var thread: CaptureThread? = null // guarded by lock
    private var writer: AudioFileWriter? = null // guarded by lock
    private var writerFile: File? = null // guarded by lock
    private var finishCallback: ((RecordingResult) -> Unit)? = null // guarded by lock
    // Notes sung during the recording, one value per pitch hop (guarded by lock).
    private var trackValues = FloatArray(4096)
    private var trackCount = 0
    private var trackHopSeconds = 0.0
    private var monitorRequested = false // guarded by lock
    // When the first recorded sample reached the microphone, to line takes up with the song
    // (guarded by lock). The index counts every frame the capture thread has read.
    private var firstSampleIndex = -1L
    private var firstSampleNanos = 0L
    private var firstSampleExact = false

    @Volatile private var recordedFrames = 0L

    init {
        scope.launch { appContext.appDataStore.data.first()[GAIN_KEY]?.let { _gain.value = it.coerceIn(0f, MAX_GAIN_DB) } }
    }

    fun setGain(db: Float) {
        _gain.value = db.coerceIn(0f, MAX_GAIN_DB)
        saveGainJob?.cancel()
        saveGainJob = scope.launch {
            delay(400)
            appContext.appDataStore.edit { it[GAIN_KEY] = gainDb }
        }
    }

    /** Milliseconds recorded so far (pauses excluded). */
    fun recordedMs(): Long {
        val rate = _state.value.sampleRate
        return if (rate > 0) recordedFrames * 1000 / rate else 0
    }

    private fun describe(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> appContext.getString(R.string.input_phone)
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> appContext.getString(R.string.input_wired)
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> appContext.getString(R.string.input_bluetooth)
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> appContext.getString(R.string.input_line)
        else -> device.productName?.toString()?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.input_usb)
    }

    /** Microphones available now: built-in, wired headset, USB… */
    fun inputs(): List<InputDevice> {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return devices
            .filter { it.type in USEFUL_INPUTS }
            .distinctBy { it.type to it.productName.toString() }
            .map { InputDevice(it.id, describe(it)) }
    }

    /** Opens the microphone to show levels (the "Registra" screen does this while visible). */
    fun startMonitoring() {
        synchronized(lock) {
            monitorRequested = true
            ensureThread()
        }
    }

    fun stopMonitoring() {
        val old = synchronized(lock) {
            monitorRequested = false
            if (writer == null) detachThread() else null
        }
        old?.shutdown()
    }

    /** Re-opens the microphone, e.g. after choosing another input. */
    fun restartInput() {
        val old = synchronized(lock) {
            if (writer != null) return
            detachThread()
        }
        old?.shutdown()
        synchronized(lock) { if (monitorRequested) ensureThread() }
    }

    /**
     * Starts writing to [file]. [onFinished] runs when the recording is stopped from anywhere
     * (screen or notification), so the caller can file it. Returns false if already recording or
     * the microphone cannot open.
     */
    fun startRecording(file: File, format: RecordingFormat, onFinished: (RecordingResult) -> Unit): Boolean {
        if (!hasPermission()) return false
        val t = synchronized(lock) {
            if (writer != null) return false
            ensureThread() ?: return false
        }
        // Wait outside the lock: the audio thread needs it as soon as it runs.
        val opened = t.awaitOpen()
        val failed = synchronized(lock) {
            if (!opened || thread !== t) {
                true
            } else {
                writer = try {
                    AudioFileWriter.create(format, file, t.sampleRate, t.channels)
                } catch (e: Exception) {
                    Log.e(TAG, "Cannot create $file", e)
                    null
                }
                writerFile = file
                finishCallback = onFinished
                trackCount = 0
                trackHopSeconds = PitchTrack.hopFor(t.sampleRate).toDouble() / t.sampleRate
                recordedFrames = 0
                firstSampleIndex = -1
                firstSampleNanos = 0
                firstSampleExact = false
                waveform.clear()
                writer == null
            }
        }
        if (failed) {
            if (!monitorRequested) synchronized(lock) { detachThread() }?.shutdown()
            return false
        }
        _state.update { it.copy(recording = true, paused = false, error = null) }
        RecorderService.start(appContext)
        return true
    }

    fun pause() = _state.update { if (it.recording) it.copy(paused = true) else it }

    fun resume() = _state.update { if (it.recording) it.copy(paused = false) else it }

    /** Stops and finishes the file. Null if nothing was recording. */
    fun stopRecording(): RecordingResult? {
        val stop = synchronized(lock) {
            val w = writer ?: return null
            val t = thread
            writer = null
            val file = writerFile!!
            writerFile = null
            val callback = finishCallback
            finishCallback = null
            val track = PitchTrack(trackHopSeconds, trackValues.copyOf(trackCount))
            Log.i(TAG, "First sample at ${firstSampleNanos / 1_000_000} ms, from the recorder clock: $firstSampleExact")
            Stop(w, file, t?.sampleRate ?: 0, t?.channels ?: 0, if (!monitorRequested) detachThread() else null, callback, track, firstSampleNanos)
        }
        stop.thread?.shutdown()
        val (w, file, rate, channels) = stop
        val durationMs = if (rate > 0) recordedFrames * 1000 / rate else 0
        try {
            w.close()
            stop.track.save(PitchTrack.fileFor(file))
        } catch (e: Exception) {
            Log.e(TAG, "Cannot finish $file", e)
        }
        _state.update { it.copy(recording = false, paused = false) }
        val result = RecordingResult(file, durationMs, rate, channels, stop.firstSampleNanos)
        stop.callback?.invoke(result)
        return result
    }

    /** Stops and deletes the file. */
    fun cancelRecording() {
        val (w, old) = synchronized(lock) {
            val w = writer ?: return
            writer = null
            writerFile = null
            finishCallback = null
            w to if (!monitorRequested) detachThread() else null
        }
        old?.shutdown()
        runCatching { w.discard() }
        _state.update { it.copy(recording = false, paused = false) }
    }

    private fun hasPermission() =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // Called with lock held.
    private fun ensureThread(): CaptureThread? {
        thread?.let { return it }
        if (!hasPermission()) return null
        return CaptureThread().also {
            thread = it
            it.start()
        }
    }

    /** Called with lock held; the caller shuts the returned thread down after releasing it. */
    private fun detachThread(): CaptureThread? {
        val t = thread ?: return null
        thread = null
        return t
    }

    /** Called by the audio thread with each pitch reading of the input. */
    private fun onPitch(result: PitchResult) {
        _pitch.tryEmit(PitchReading(result.frequency, result.clarity, result.levelDb, System.nanoTime()))
        synchronized(lock) {
            if (writer == null || _state.value.paused) return
            if (trackCount == trackValues.size) trackValues = trackValues.copyOf(trackValues.size * 2)
            trackValues[trackCount++] = if (StreamingPitchAnalyzer.isVoiced(result)) result.frequency.toFloat() else Float.NaN
        }
    }

    /**
     * Called by the audio thread for every block it reads (gain already applied). The block's
     * first frame is frame [startFrame] of the capture and reached the microphone at [startNanos]
     * (System.nanoTime): [exactTime] when that comes from the recorder's own clock.
     */
    private fun onBlock(samples: FloatArray, frames: Int, channels: Int, startFrame: Long, startNanos: Long, exactTime: Boolean) {
        var peakL = 0f
        var peakR = 0f
        var sumL = 0.0
        var sumR = 0.0
        var clipped = false
        for (i in 0 until frames) {
            val l = samples[i * channels]
            val r = if (channels == 2) samples[i * channels + 1] else l
            val al = abs(l)
            val ar = abs(r)
            if (al > peakL) peakL = al
            if (ar > peakR) peakR = ar
            sumL += l * l
            sumR += r * r
            if (al >= CLIP_LEVEL || ar >= CLIP_LEVEL) clipped = true
        }
        meter.peakLeft = peakL
        meter.peakRight = peakR
        meter.rmsLeft = sqrt(sumL / frames).toFloat()
        meter.rmsRight = sqrt(sumR / frames).toFloat()
        if (clipped) meter.lastClipNanos = System.nanoTime()
        waveform.add(max(peakL, peakR))

        synchronized(lock) {
            val w = writer ?: return
            if (_state.value.paused) return
            // Some phones start giving the recorder's clock a little after the start: then the
            // first sample is placed again with it, counting the frames in between.
            if (firstSampleIndex < 0) {
                firstSampleIndex = startFrame
                firstSampleNanos = startNanos
                firstSampleExact = exactTime
            } else if (exactTime && !firstSampleExact) {
                firstSampleNanos = startNanos - framesToNanos(startFrame - firstSampleIndex, _state.value.sampleRate)
                firstSampleExact = true
            }
            try {
                w.write(samples, frames)
                recordedFrames += frames
            } catch (e: Exception) {
                Log.e(TAG, "Write failed", e)
                _state.update { it.copy(error = appContext.getString(R.string.rec_error_write)) }
            }
        }
    }

    private inner class CaptureThread : Thread("Recorder") {
        @Volatile private var running = true
        @Volatile var sampleRate = 0
        @Volatile var channels = 0
        private val opened = java.util.concurrent.CountDownLatch(1)
        @Volatile private var openOk = false

        fun awaitOpen(): Boolean {
            opened.await(2, java.util.concurrent.TimeUnit.SECONDS)
            return openOk
        }

        fun shutdown() {
            running = false
            join(1_000)
        }

        override fun run() {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val record = open()
            if (record == null) {
                opened.countDown()
                _state.update { it.copy(listening = false, error = appContext.getString(R.string.rec_error_unavailable)) }
                return
            }
            sampleRate = record.sampleRate
            channels = record.channelCount
            openOk = true
            _state.update { it.copy(listening = true, sampleRate = sampleRate, channels = channels, error = null) }
            opened.countDown()

            // ~20 ms blocks: smooth meters, small enough to stop quickly.
            val frames = sampleRate / 50
            val buffer = FloatArray(frames * channels)
            val analyzer = StreamingPitchAnalyzer(sampleRate, hop = PitchTrack.hopFor(sampleRate))
            val pitchCallback: (PitchResult) -> Unit = ::onPitch
            val timestamp = AudioTimestamp()
            var framesRead = 0L
            try {
                record.startRecording()
                // The actual route is known only once recording has started.
                val input = record.routedDevice?.let(::describe) ?: appContext.getString(R.string.input_phone)
                _state.update { it.copy(inputName = input) }
                while (running) {
                    var read = 0
                    while (read < buffer.size && running) {
                        val n = record.read(buffer, read, buffer.size - read, AudioRecord.READ_BLOCKING)
                        if (n < 0) throw IllegalStateException("read failed: $n")
                        read += n
                    }
                    if (!running) break
                    val startFrame = framesRead
                    framesRead += frames
                    // When this block reached the microphone: from the recorder's own clock when
                    // the phone gives it, else guessed from now (the block has just arrived).
                    val exactTime = record.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                    val startNanos = if (exactTime) {
                        timestamp.nanoTime + framesToNanos(startFrame - timestamp.framePosition, sampleRate)
                    } else {
                        System.nanoTime() - framesToNanos(frames.toLong(), sampleRate)
                    }
                    val gain = 10f.pow(gainDb / 20f)
                    if (gain != 1f) for (i in buffer.indices) buffer[i] *= gain
                    onBlock(buffer, frames, channels, startFrame, startNanos, exactTime)
                    analyzer.push(buffer, frames, channels, pitchCallback)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Capture stopped", e)
                _state.update { it.copy(error = appContext.getString(R.string.rec_error_interrupted)) }
            } finally {
                runCatching { record.stop() }
                record.release()
                _state.update { it.copy(listening = false) }
                meter.peakLeft = 0f
                meter.peakRight = 0f
            }
        }

        @SuppressLint("MissingPermission")
        private fun open(): AudioRecord? {
            val preferred = preferredInputId?.let { id ->
                audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }
            }
            for (source in sources()) {
                for (channelMask in intArrayOf(AudioFormat.CHANNEL_IN_STEREO, AudioFormat.CHANNEL_IN_MONO)) {
                    for (rate in intArrayOf(48_000, 44_100)) {
                        val min = AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_FLOAT)
                        if (min <= 0) continue
                        val record = try {
                            AudioRecord.Builder()
                                .setAudioSource(source)
                                .setAudioFormat(
                                    AudioFormat.Builder()
                                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                        .setSampleRate(rate)
                                        .setChannelMask(channelMask)
                                        .build(),
                                )
                                // Half a second of buffer: a busy moment never loses audio.
                                .setBufferSizeInBytes(max(min * 4, rate / 2 * 8))
                                .build()
                        } catch (e: Exception) {
                            continue
                        }
                        if (record.state != AudioRecord.STATE_INITIALIZED) {
                            record.release()
                            continue
                        }
                        if (preferred != null) record.preferredDevice = preferred
                        Log.i(TAG, "Opened source=$source rate=$rate channels=${record.channelCount}")
                        return record
                    }
                }
            }
            return null
        }

        private fun sources(): List<Int> {
            val unprocessed = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
            return listOfNotNull(
                MediaRecorder.AudioSource.UNPROCESSED.takeIf { unprocessed },
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC,
            )
        }
    }

    private data class Stop(
        val writer: AudioFileWriter,
        val file: File,
        val rate: Int,
        val channels: Int,
        val thread: CaptureThread?,
        val callback: ((RecordingResult) -> Unit)?,
        val track: PitchTrack,
        val firstSampleNanos: Long,
    )

    companion object {
        private const val TAG = "Recorder"
        const val MAX_GAIN_DB = 24f
        private const val CLIP_LEVEL = 0.999f
        private val GAIN_KEY = floatPreferencesKey("recorder_gain_db")

        private fun framesToNanos(frames: Long, rate: Int): Long = if (rate > 0) frames * 1_000_000_000L / rate else 0
        private val USEFUL_INPUTS = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_MIC,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        )


        @Volatile private var instance: RecorderEngine? = null

        fun get(context: Context): RecorderEngine =
            instance ?: synchronized(this) {
                instance ?: RecorderEngine(context).also { instance = it }
            }
    }
}
