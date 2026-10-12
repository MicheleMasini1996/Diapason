package it.michele.diapason.audio.recorder

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

data class TakeState(
    val recordingSongId: String? = null,
    val recordingWithBase: Boolean = false,
    /** elapsedRealtime when the recording started. */
    val recordingStartedAt: Long = 0,
    val playingTakeId: String? = null,
    val playingWithBase: Boolean = false,
) {
    val isRecording: Boolean get() = recordingSongId != null
}

/**
 * Records the user (optionally while the song plays) and plays the recordings back,
 * alone or together with the song.
 */
class TakeController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val engine = PlayerEngine.get(appContext)
    private val library = LibraryRepository.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(TakeState())
    val state: StateFlow<TakeState> = _state.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var recordingFile: File? = null
    private var basePositionMs = 0L
    private var baseStartDelayMs = 0L
    private var loopWasEnabled = false

    /** Plays recordings. It does not take audio focus, so it can play together with the song. */
    private val takePlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            /* handleAudioFocus= */ false,
        )
        .build()
        .apply {
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) stopPlayback()
                }
            })
        }

    private var startJob: Job? = null

    val takePositionMs: Long get() = takePlayer.currentPosition

    /** Current microphone level, 0..1, for the meter. */
    fun level(): Float = try {
        (recorder?.maxAmplitude ?: 0) / 32767f
    } catch (e: IllegalStateException) {
        0f
    }

    /**
     * Starts recording. With [withBase] the song plays from its current position (or from the
     * start of the active loop) while recording, so the take can be heard over it later.
     */
    fun startRecording(song: Song, withBase: Boolean): Boolean {
        if (_state.value.isRecording) return false
        stopPlayback()
        val file = File(library.takesDir, "${LibraryRepository.newId()}.m4a")
        val rec = createRecorder()
        try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(48_000)
            rec.setAudioEncodingBitRate(160_000)
            rec.setAudioChannels(1)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start recording", e)
            rec.release()
            file.delete()
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        recorder = rec
        recordingFile = file

        if (withBase) {
            engine.open(song)
            val loop = engine.state.value.loop
            loopWasEnabled = engine.state.value.loopEnabled
            // The take is one straight line in time: the song must not jump back while recording.
            if (loop != null) {
                engine.setLoopEnabled(false)
                engine.seekTo(loop.startMs)
            }
            basePositionMs = engine.positionMs
            engine.play()
            baseStartDelayMs = SystemClock.elapsedRealtime() - startedAt
        } else {
            engine.pause()
        }
        _state.value = TakeState(recordingSongId = song.id, recordingWithBase = withBase, recordingStartedAt = startedAt)
        return true
    }

    /** Stops recording and adds the take to the song. */
    fun stopRecording() {
        val s = _state.value
        val songId = s.recordingSongId ?: return
        val rec = recorder ?: return
        val file = recordingFile ?: return
        val durationMs = SystemClock.elapsedRealtime() - s.recordingStartedAt
        val ok = try {
            rec.stop()
            true
        } catch (e: RuntimeException) {
            // stop() throws when nothing was recorded (e.g. a very short tap).
            false
        } finally {
            rec.release()
            recorder = null
            recordingFile = null
        }
        if (s.recordingWithBase) {
            engine.pause()
            if (loopWasEnabled) engine.setLoopEnabled(true)
        }
        _state.value = TakeState()
        if (!ok || durationMs < 500) {
            file.delete()
            return
        }
        val player = engine.state.value
        scope.launch {
            library.updateSong(songId) { song ->
                val take = Take(
                    id = LibraryRepository.newId(),
                    name = "Registrazione ${song.takes.size + 1}",
                    fileName = file.name,
                    createdAt = System.currentTimeMillis(),
                    durationMs = durationMs,
                    withBase = s.recordingWithBase,
                    songPositionMs = basePositionMs,
                    speed = player.speed,
                    semitones = player.semitones,
                    cents = player.cents,
                    syncOffsetMs = if (s.recordingWithBase) baseStartDelayMs + Take.DEFAULT_SYNC_OFFSET_MS else 0,
                )
                song.copy(takes = song.takes + take)
            }
        }
    }

    /** Plays [take]; with [withBase] the song plays along, lined up with the recording. */
    fun play(song: Song, take: Take, withBase: Boolean) {
        if (_state.value.isRecording) return
        stopPlayback()
        val file = library.takeFile(take)
        takePlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        takePlayer.prepare()
        val useBase = withBase && take.withBase
        _state.value = TakeState(playingTakeId = take.id, playingWithBase = useBase)

        if (!useBase) {
            engine.pause()
            takePlayer.play()
            return
        }
        engine.open(song)
        engine.setLoopEnabled(false)
        engine.setSpeed(take.speed)
        engine.setPitch(take.semitones, take.cents)
        engine.seekTo(take.songPositionMs)
        takePlayer.seekTo(take.syncOffsetMs.coerceAtLeast(0))
        // Start both only when both are ready, so they begin together.
        startJob = scope.launch {
            withTimeoutOrNull(3_000) {
                while (takePlayer.playbackState != Player.STATE_READY ||
                    engine.player.playbackState != Player.STATE_READY
                ) delay(20)
            }
            if (_state.value.playingTakeId != take.id) return@launch
            engine.play()
            takePlayer.play()
        }
    }

    /** Shifts the playing take against the song by [deltaMs] (positive = voice earlier). */
    fun nudgeSync(deltaMs: Long) {
        if (_state.value.playingWithBase) takePlayer.seekTo((takePlayer.currentPosition + deltaMs).coerceAtLeast(0))
    }

    fun stopPlayback() {
        startJob?.cancel()
        val wasWithBase = _state.value.playingWithBase
        if (_state.value.playingTakeId != null) {
            takePlayer.stop()
            if (wasWithBase) engine.pause()
            _state.update { it.copy(playingTakeId = null, playingWithBase = false) }
        }
    }

    @Suppress("DEPRECATION")
    private fun createRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(appContext) else MediaRecorder()

    companion object {
        private const val TAG = "TakeController"

        @Volatile private var instance: TakeController? = null

        fun get(context: Context): TakeController =
            instance ?: synchronized(this) {
                instance ?: TakeController(context).also { instance = it }
            }
    }
}
