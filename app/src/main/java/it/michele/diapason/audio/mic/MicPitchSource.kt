package it.michele.diapason.audio.mic

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import it.michele.diapason.audio.pitch.PitchDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.max

/** One analysis of the microphone signal. */
data class PitchReading(
    /** Detected pitch in Hz, or NaN when no clear pitch was found. */
    val frequency: Double,
    /** 0..1: how periodic the sound is (a clean note is above 0.9). */
    val clarity: Double,
    /** Loudness of the analysis window in dBFS. */
    val levelDb: Double,
    /** Capture time of the newest sample of the window, in the [System.nanoTime] time base. */
    val timeNanos: Long,
) {
    /** True when there is a pitch, loud enough to pass the noise gate and clear enough to trust. */
    fun isVoiced(gateDb: Double, minClarity: Double): Boolean =
        !frequency.isNaN() && levelDb >= gateDb && clarity >= minClarity
}

/** The microphone could not be opened (busy, missing permission, or no supported format). */
class MicUnavailableException(message: String) : Exception(message)

/**
 * Listens to the microphone and detects the pitch over a sliding window.
 *
 * [readings] is cold: each collection opens its own recorder and releases it when the collector
 * is cancelled, so a screen listens only while it collects.
 */
class MicPitchSource(context: Context, private val config: Config) {

    /** Analysis window and hop in samples (at 48 kHz), plus the pitch range to search. */
    data class Config(
        val windowSize: Int,
        val hopSize: Int,
        val minFrequency: Double,
        val maxFrequency: Double,
    ) {
        init {
            require(hopSize in 1..windowSize) { "The hop must fit in the window" }
        }

        companion object {
            /** Instruments: a long window for sub-cent precision down to the low B of a 5-string bass. */
            val TUNER = Config(windowSize = 4096, hopSize = 1024, minFrequency = 27.0, maxFrequency = 4200.0)

            /** Voice: a shorter window and hop so the graph follows fast melodic movement. */
            val VOICE = Config(windowSize = 2048, hopSize = 512, minFrequency = 60.0, maxFrequency = 1600.0)
        }
    }

    private val appContext = context.applicationContext

    /**
     * Pitch readings, one per hop (about 47 per second for the tuner, 94 for the voice).
     * Throws [MicUnavailableException] if the microphone cannot be used.
     */
    fun readings(): Flow<PitchReading> = flow {
        val record = openRecorder()
        try {
            val window = FloatArray(config.windowSize)
            val hop = config.hopSize
            val detector = PitchDetector(record.sampleRate, window.size, config.minFrequency, config.maxFrequency)
            val clock = SampleClock(record.sampleRate)

            // Fill the whole window once, then slide it: shift by one hop and read only the new hop.
            record.readFully(window, 0, window.size)
            var frames = window.size.toLong()
            while (true) {
                currentCoroutineContext().ensureActive()
                val result = detector.detect(window)
                emit(PitchReading(result.frequency, result.clarity, result.levelDb, clock.timeOf(frames)))
                System.arraycopy(window, hop, window, 0, window.size - hop)
                record.readFully(window, window.size - hop, hop)
                frames += hop
            }
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }
        // Never let a slow collector block the audio thread: drop the oldest reading instead.
        .buffer(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        .flowOn(Dispatchers.IO)

    // The permission is checked right here; screens also sit inside MicPermissionGate.
    @SuppressLint("MissingPermission")
    private suspend fun openRecorder(): AudioRecord {
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) throw MicUnavailableException("Microphone permission not granted")

        // Opening can fail for a moment while another screen is still releasing its recorder.
        repeat(START_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_DELAY_MS)
            val record = buildRecorder() ?: return@repeat
            try {
                record.startRecording()
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return record
            } catch (e: IllegalStateException) {
                // Busy microphone: release and retry.
            }
            record.release()
        }
        throw MicUnavailableException("The microphone is busy or unsupported")
    }

    /** First working combination of source and sample rate, or null if none initialises. */
    @SuppressLint("MissingPermission")
    private fun buildRecorder(): AudioRecord? {
        for (source in audioSources()) {
            for (rate in SAMPLE_RATES) {
                val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
                if (minBytes <= 0) continue
                // A generous buffer (several windows) so a busy CPU never causes lost samples.
                val bytes = max(minBytes, config.windowSize * 4 * Float.SIZE_BYTES)
                val record = try {
                    AudioRecord.Builder()
                        .setAudioSource(source)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                                .setSampleRate(rate)
                                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                                .build(),
                        )
                        .setBufferSizeInBytes(bytes)
                        .build()
                } catch (e: UnsupportedOperationException) {
                    continue
                } catch (e: IllegalArgumentException) {
                    continue
                }
                if (record.state == AudioRecord.STATE_INITIALIZED) return record
                record.release()
            }
        }
        return null
    }

    /**
     * UNPROCESSED gives the raw signal when the phone supports it. VOICE_RECOGNITION is the next
     * best: no automatic gain or noise suppression, which would distort the level and the pitch.
     */
    private fun audioSources(): List<Int> {
        val audioManager = appContext.getSystemService(AudioManager::class.java)
        val unprocessed = audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        return listOfNotNull(
            MediaRecorder.AudioSource.UNPROCESSED.takeIf { unprocessed },
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
    }

    private fun AudioRecord.readFully(buffer: FloatArray, offset: Int, count: Int) {
        var done = 0
        while (done < count) {
            val n = read(buffer, offset + done, count - done, AudioRecord.READ_BLOCKING)
            if (n < 0) throw MicUnavailableException("Microphone read failed ($n)")
            done += n
        }
    }

    private companion object {
        val SAMPLE_RATES = intArrayOf(48_000, 44_100)
        const val START_ATTEMPTS = 10
        const val RETRY_DELAY_MS = 100L
    }
}

/**
 * Turns a sample count into a [System.nanoTime] timestamp.
 *
 * Reads often return in bursts, so "now" at read time would space the readings unevenly; the
 * sample count is perfectly regular. The origin is re-anchored if the audio clock gets ahead of
 * the wall clock or falls far behind it (lost samples, clock drift).
 */
private class SampleClock(private val sampleRate: Int) {
    private var originNanos = 0L
    private var anchored = false

    fun timeOf(frames: Long): Long {
        val now = System.nanoTime()
        val offset = frames * 1_000_000_000L / sampleRate
        val time = originNanos + offset
        if (!anchored || time > now || now - time > MAX_LAG_NANOS) {
            originNanos = now - offset
            anchored = true
            return now
        }
        return time
    }

    private companion object {
        const val MAX_LAG_NANOS = 150_000_000L
    }
}
