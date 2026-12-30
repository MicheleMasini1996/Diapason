package it.michele.diapason.audio.recorder

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import it.michele.diapason.R
import it.michele.diapason.audio.AudioOutputs
import it.michele.diapason.audio.analysis.SingingCoach
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.SongMix
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.nextName
import it.michele.diapason.library.removedParts
import it.michele.diapason.audio.player.CutSkipper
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
import java.io.File
import kotlin.math.max

/**
 * What plays in the headphones, besides the base, while recording a take: some [voices] (the
 * original one, earlier takes: the parts already there when adding a harmony) at [volume].
 * None: the user sings instead of the original voice.
 */
data class RecordingGuide(val voices: List<String>, val volume: Float) {
    companion object {
        val BaseOnly = RecordingGuide(emptyList(), 0f)
    }
}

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

    private val recorder = RecorderEngine.get(appContext)
    private var recordingFormat = RecordingFormat.FLAC
    private var basePositionMs = 0L
    private var baseStartDelayMs = 0L
    private var loopWasEnabled = false

    /** Where the song is heard while recording over it ([AudioOutputs.current]). */
    private var output = ""

    /** Readings of when the song position at the take start was heard (System.nanoTime). */
    private val baseHeardAt = ArrayList<Long>()
    private var baseClockJob: Job? = null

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

    /** A take heard alone skips the parts cut from it. */
    private val takeCuts = CutSkipper(takePlayer, onEnd = { stopPlayback() })

    private var startJob: Job? = null

    /** The song started playing a take over the base: its end (or a pause) ends that. */
    private var baseStarted = false

    /** A take over the base is paused only for a moment (its notes are browsed): it goes on. */
    private var holding = false

    init {
        scope.launch { SettingsRepository.get(appContext).settings.collect { recordingFormat = it.recordingFormat } }
        scope.launch {
            engine.state.collect { player ->
                if (!_state.value.playingWithBase || holding) return@collect
                if (player.isPlaying) {
                    baseStarted = true
                } else if (baseStarted) {
                    _state.update { it.copy(playingTakeId = null, playingWithBase = false) }
                }
            }
        }
    }

    val takePositionMs: Long get() = takePlayer.currentPosition

    /** The take heard alone is playing (not paused). */
    val takePlaying: Boolean get() = takePlayer.isPlaying

    fun pauseTake() = takePlayer.pause()

    fun resumeTake() = takePlayer.play()

    /** Moves the take heard alone to [ms] (its own time), past any piece cut away. */
    fun seekTake(ms: Long) = takePlayer.seekTo(takeCuts.startFrom(ms.coerceAtLeast(0)))

    /** Pauses the take heard over the song without ending it (while its notes are browsed). */
    fun pauseOverBase() {
        holding = true
        engine.pause()
    }

    /** Goes on after [pauseOverBase]. */
    fun resumeOverBase() {
        holding = false
        baseStarted = false
        engine.play()
    }

    /** Current microphone level, 0..1, for the meter. */
    fun level(): Float = max(recorder.meter.peakLeft, recorder.meter.peakRight)

    /**
     * Starts recording. With [withBase] the song plays from its current position (or from the
     * start of the active loop) while recording, so the take can be heard over it later;
     * [guide] says what is heard besides the base (the user's own mix comes back afterwards).
     */
    fun startRecording(song: Song, withBase: Boolean, guide: RecordingGuide = RecordingGuide.BaseOnly): Boolean {
        if (_state.value.isRecording) return false
        stopPlayback()
        val format = recordingFormat
        val file = File(library.takesDir, "${LibraryRepository.newId()}.${format.extension}")
        val songId = song.id
        if (!recorder.startRecording(file, format) { onTakeFinished(songId, it) }) return false
        val startedAt = SystemClock.elapsedRealtime()
        baseClockJob?.cancel()
        baseHeardAt.clear()

        if (withBase) {
            engine.open(song)
            val base = engine.state.value.baseVolume.takeIf { it > 0f } ?: 1f
            engine.setTemporaryMix(song, guide.voices, guide.volume, base)
            val loop = engine.state.value.loop
            loopWasEnabled = engine.state.value.loopEnabled
            // The take is one straight line in time: the song must not jump back while recording.
            if (loop != null) {
                engine.setLoopEnabled(false)
                engine.seekTo(loop.startMs)
            }
            // If the song has ended, play() starts it again from the beginning: note that place.
            engine.moveToPlayStart()
            basePositionMs = engine.positionMs
            engine.play()
            baseStartDelayMs = SystemClock.elapsedRealtime() - startedAt
            output = AudioOutputs.current(appContext)
            val songMs = basePositionMs
            baseClockJob = scope.launch { watchBaseClock(songMs) }
        } else {
            engine.pause()
        }
        _state.value = TakeState(recordingSongId = song.id, recordingWithBase = withBase, recordingStartedAt = startedAt)
        return true
    }

    /**
     * Notes, a few times a second, when the song position [songMs] (where the take began) was
     * actually heard. The player's position includes the headphones' delay, as far as the phone
     * knows it; the first second of sound is skipped, while the player's clock settles.
     */
    private suspend fun watchBaseClock(songMs: Long) {
        var playingSince = -1L
        while (true) {
            val now = System.nanoTime()
            when {
                !engine.player.isPlaying -> playingSince = -1
                playingSince < 0 -> playingSince = now
                now - playingSince >= CLOCK_SETTLE_NANOS ->
                    baseHeardAt += TakeSync.heardAtNanos(songMs, now, engine.positionMs, engine.state.value.speed)
            }
            delay(CLOCK_READING_MS)
        }
    }

    /** Stops recording; the take is added to the song by [onTakeFinished]. */
    fun stopRecording() {
        if (_state.value.isRecording) recorder.stopRecording()
    }

    /** Runs however the recording was stopped (this screen or the notification). */
    private fun onTakeFinished(songId: String, result: RecordingResult) {
        val s = _state.value
        baseClockJob?.cancel()
        val measuredSyncMs = if (s.recordingWithBase) TakeSync.offsetMs(result.firstSampleNanos, baseHeardAt) else null
        val readings = baseHeardAt.size
        val readingsRange = TakeSync.settledRangeMs(result.firstSampleNanos, baseHeardAt)
        val output = output
        if (s.recordingWithBase) {
            engine.pause()
            engine.restoreMix()
            if (loopWasEnabled) engine.setLoopEnabled(true)
        }
        _state.value = TakeState()
        if (result.durationMs < 500) {
            result.file.delete()
            return
        }
        val player = engine.state.value
        scope.launch {
            // The measured delay plus what the user taught for these headphones; the old guess
            // when it could not be measured.
            val correction = if (measuredSyncMs != null) SyncCorrections.get(appContext, output) else 0L
            val syncOffsetMs = when {
                !s.recordingWithBase -> 0L
                measuredSyncMs != null -> (measuredSyncMs + correction).coerceIn(Take.MIN_SYNC_OFFSET_MS, Take.MAX_SYNC_OFFSET_MS)
                else -> baseStartDelayMs + Take.DEFAULT_SYNC_OFFSET_MS
            }
            if (s.recordingWithBase) {
                Log.i(
                    TAG,
                    "Take over '$output': measured $measuredSyncMs ms from $readings readings (later ones $readingsRange ms), " +
                        "correction $correction ms, " +
                        "sync $syncOffsetMs ms (old guess ${baseStartDelayMs + Take.DEFAULT_SYNC_OFFSET_MS} ms)",
                )
            }
            library.updateSong(songId) { song ->
                val take = Take(
                    id = LibraryRepository.newId(),
                    name = nextName(song.takes.map { it.name }) { appContext.getString(R.string.take_default_name, it) },
                    fileName = result.file.name,
                    createdAt = System.currentTimeMillis(),
                    durationMs = result.durationMs,
                    withBase = s.recordingWithBase,
                    songPositionMs = basePositionMs,
                    speed = player.speed,
                    semitones = player.semitones,
                    cents = player.cents,
                    syncOffsetMs = syncOffsetMs,
                    measuredSyncMs = measuredSyncMs,
                    output = if (s.recordingWithBase) output else "",
                )
                song.copy(takes = song.takes + take)
            }
            // Score it and look for talk to cut, in the background.
            SingingCoach.get(appContext).refresh(songId)
        }
    }

    /**
     * Plays [take]: alone, or with [withBase] over the song (the take is added on top of the voices
     * heard, mixed in song time: it follows speed, transposition and loops).
     */
    fun play(song: Song, take: Take, withBase: Boolean) {
        if (_state.value.isRecording) return
        stopPlayback()
        holding = false
        if (withBase && take.withBase) {
            if (!engine.setVoiceOn(song, take.id, true)) return
            // Asked for with the base, also where only the voices were heard.
            if (engine.state.value.baseVolume <= 0f) engine.setMix(song, SongMix.ALL)
            // Where the kept part of the take begins, in the song.
            engine.seekTo((take.songPositionMs + (take.trimStartMs - take.syncOffsetMs) * take.speed).toLong().coerceAtLeast(0))
            baseStarted = false
            _state.value = TakeState(playingTakeId = take.id, playingWithBase = true)
            engine.play()
            return
        }
        engine.pause()
        takePlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(library.takeFile(take))))
        takePlayer.prepare()
        takeCuts.set(take.removedParts())
        takePlayer.seekTo(takeCuts.startFrom(0))
        _state.value = TakeState(playingTakeId = take.id)
        takePlayer.play()
    }

    fun stopPlayback() {
        startJob?.cancel()
        holding = false
        val wasWithBase = _state.value.playingWithBase
        if (_state.value.playingTakeId != null) {
            takePlayer.stop()
            if (wasWithBase) engine.pause()
            _state.update { it.copy(playingTakeId = null, playingWithBase = false) }
        }
    }

    companion object {
        private const val TAG = "TakeSync"
        private const val CLOCK_SETTLE_NANOS = 1_000_000_000L
        private const val CLOCK_READING_MS = 200L

        @Volatile private var instance: TakeController? = null

        fun get(context: Context): TakeController =
            instance ?: synchronized(this) {
                instance ?: TakeController(context).also { instance = it }
            }
    }
}
