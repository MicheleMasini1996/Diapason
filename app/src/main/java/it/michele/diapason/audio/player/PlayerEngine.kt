package it.michele.diapason.audio.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import it.michele.diapason.R
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.TrimRange
import it.michele.diapason.library.pitchScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** A section of the song that repeats. */
data class LoopRange(val startMs: Long, val endMs: Long) {
    val isValid: Boolean get() = endMs - startMs >= MIN_LOOP_MS

    companion object {
        const val MIN_LOOP_MS = 300L
    }
}

data class PlayerUiState(
    val songId: String? = null,
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0,
    val speed: Double = 1.0,
    val semitones: Int = 0,
    val cents: Int = 0,
    /** The song plays from its separated voice/base file, mixed with these volumes. */
    val hasStems: Boolean = false,
    val voiceVolume: Float = 1f,
    val baseVolume: Float = 1f,
    /** The voice heard: null = the song's own (original), else a take sung over the base. */
    val voiceTakeId: String? = null,
    /** The chosen take is being prepared (a second or two). */
    val voiceLoading: Boolean = false,
    /** The useful part of the song (0 = from the start / to the end): playback stays inside. */
    val trimStartMs: Long = 0,
    val trimEndMs: Long = 0,
    /** Pieces in the middle that playback jumps over (talk between two runs of the song). */
    val cuts: List<TrimRange> = emptyList(),
    /** A and B markers; the loop is active only when [loopEnabled] is true and both are set. */
    val loopA: Long? = null,
    val loopB: Long? = null,
    val loopEnabled: Boolean = false,
    val error: String? = null,
) {
    val loop: LoopRange?
        get() = if (loopEnabled && loopA != null && loopB != null) LoopRange(loopA, loopB).takeIf { it.isValid } else null
}

/**
 * The song player shared by the whole app (screen, notification, background playback).
 *
 * ExoPlayer decodes the file (FFmpeg handles formats Android lacks); [StretchAudioProcessor]
 * changes speed and pitch independently. Must be used from the main thread.
 */
@OptIn(UnstableApi::class)
class PlayerEngine private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val library = LibraryRepository.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val stretch = StretchAudioProcessor()
    private val clock = StreamClock()
    val voiceMix = VoiceMixAudioProcessor(clock)
    val player: ExoPlayer

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    /** Current position in the song; cheap, poll it from the UI. */
    val positionMs: Long get() = player.currentPosition.coerceAtLeast(0)

    private var loopMessage: PlayerMessage? = null
    private var persistJob: Job? = null

    init {
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = TimedAudioSink(
                DefaultAudioSink.Builder(context)
                    .setAudioProcessorChain(StretchProcessorChain(voiceMix, stretch))
                // A short output buffer makes speed/pitch changes audible quickly.
                .setAudioOutputProvider(
                    AudioTrackAudioOutputProvider.Builder(context)
                        .setAudioTrackBufferSizeProvider(
                            DefaultAudioTrackBufferSizeProvider.Builder()
                                .setMinPcmBufferDurationUs(150_000)
                                .setMaxPcmBufferDurationUs(400_000)
                                .build(),
                        )
                        .build(),
                )
                .build(),
                clock,
            )
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            // FLAC always goes to FFmpeg: some phones' decoders (e.g. Samsung's) accept the
            // 4-channel file of a separated song but never output any sound.
            .setMediaCodecSelector { mimeType, secure, tunneling ->
                if (mimeType == MimeTypes.AUDIO_FLAC) emptyList() else MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
            }

        player = ExoPlayer.Builder(appContext, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus= */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(5_000)
            .setSeekForwardIncrementMs(5_000)
            .build()

        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
                if (!isPlaying) savePosition()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                _state.update {
                    it.copy(
                        isBuffering = playbackState == Player.STATE_BUFFERING,
                        durationMs = player.duration.takeIf { d -> d != C.TIME_UNSET } ?: it.durationMs,
                    )
                }
                if (playbackState == Player.STATE_READY) storeDurationIfMissing()
                if (playbackState == Player.STATE_ENDED) onEnded()
            }

            override fun onPlayerError(error: PlaybackException) {
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    -> appContext.getString(R.string.error_play_unsupported)
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> appContext.getString(R.string.error_file_missing)
                    else -> appContext.getString(R.string.error_play_generic, error.errorCodeName)
                }
                _state.update { it.copy(error = message) }
            }
        })

        scope.launch {
            SettingsRepository.get(appContext).settings.collect {
                stretch.highQuality = it.highQualityStretch
                stretch.formantPreserved = it.preserveFormants
            }
        }
        scope.launch { trackPracticeTime() }
    }

    /** Loads [song] (keeping playback if it is already the current one). */
    fun open(song: Song) {
        if (_state.value.songId == song.id) {
            _state.update { it.copy(title = song.title, artist = song.artist) }
            return
        }
        savePosition()
        val stems = library.stemsFile(song)
        val uri = Uri.fromFile(stems ?: library.songFile(song))
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(song.id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist.ifBlank { null })
                    .build(),
            )
            .build()
        clearLoopMessage()
        _state.value = PlayerUiState(
            songId = song.id,
            title = song.title,
            artist = song.artist,
            durationMs = song.durationMs,
            speed = song.speed,
            semitones = song.semitones,
            cents = song.cents,
            hasStems = stems != null,
            voiceVolume = song.voiceVolume,
            baseVolume = song.baseVolume,
            voiceTakeId = song.voiceTakeId?.takeIf { id -> song.takes.any { it.id == id && it.withBase } },
            trimStartMs = song.trimStartMs,
            trimEndMs = song.trimEndMs,
            cuts = song.cuts,
        )
        mixOverride = null
        applyMix()
        _state.value.voiceTakeId?.let { id -> loadTakeVoice(song.takes.first { it.id == id }) }
        stretch.speed = song.speed
        stretch.pitchScale = song.pitchScale
        val resumeAt = song.lastPositionMs
            .takeIf { song.durationMs == 0L || it < song.durationMs - 2_000 }
            ?.takeIf { insideTrim(it) }
            ?: song.trimStartMs
        player.setMediaItem(item, resumeAt)
        player.prepare()
        refreshTrim()
    }

    /**
     * Switches between the original file and the separated one when stems appear or are deleted,
     * keeping the position and whether it was playing.
     */
    fun refreshStems(song: Song) {
        if (_state.value.songId != song.id) return
        val hasStems = library.stemsFile(song) != null
        if (hasStems == _state.value.hasStems) return
        val position = positionMs
        val wasPlaying = player.isPlaying
        val before = _state.value
        _state.update { it.copy(songId = null) } // force open() to reload
        open(song.copy(lastPositionMs = position))
        // Keep the A-B loop the user had set.
        _state.update { it.copy(loopA = before.loopA, loopB = before.loopB, loopEnabled = before.loopEnabled) }
        refreshLoop()
        if (wasPlaying) player.play()
    }

    /** Mixer of a separated song: volumes 0..1. */
    fun setStemVolumes(voice: Float, base: Float) {
        val v = voice.coerceIn(0f, 1f)
        val b = base.coerceIn(0f, 1f)
        _state.update { it.copy(voiceVolume = v, baseVolume = b) }
        applyMix()
        persistSongSettings()
    }

    // --- the voice heard over the base: original or a take ---

    /** Prepared takes (song time, ready to mix); only the last few, they are big. */
    private val takeVoices = LinkedHashMap<String, TakeVoice>()
    private var voiceJob: Job? = null
    /** While recording with a guide voice: the user's own mix, to put back and to save. */
    private var mixOverride: MixSnapshot? = null

    data class MixSnapshot(val voiceTakeId: String?, val voiceVolume: Float, val baseVolume: Float)

    /** Hears [take] over the base instead of the original voice (null = original). */
    fun selectVoice(song: Song, take: Take?) {
        if (_state.value.songId != song.id) open(song)
        _state.update { it.copy(voiceTakeId = take?.id) }
        if (take != null) loadTakeVoice(take)
        applyMix()
        persistSongSettings()
    }

    fun mixSnapshot() = _state.value.let { MixSnapshot(it.voiceTakeId, it.voiceVolume, it.baseVolume) }

    /**
     * A mix for the time of a recording (e.g. only the base, or a guide voice quietly): heard
     * at once, never saved; [restoreMix] puts the user's mix back.
     */
    fun setTemporaryMix(guide: Take?, voiceVolume: Float, baseVolume: Float) {
        if (mixOverride == null) mixOverride = mixSnapshot()
        _state.update { it.copy(voiceTakeId = guide?.id, voiceVolume = voiceVolume.coerceIn(0f, 1f), baseVolume = baseVolume.coerceIn(0f, 1f)) }
        if (guide != null) loadTakeVoice(guide)
        applyMix()
    }

    fun restoreMix() {
        val saved = mixOverride ?: return
        mixOverride = null
        _state.update { it.copy(voiceTakeId = saved.voiceTakeId, voiceVolume = saved.voiceVolume, baseVolume = saved.baseVolume) }
        applyMix()
    }

    /** Starts preparing a take early (e.g. chosen as guide before recording). */
    fun prepareTake(take: Take) {
        if (take.id !in takeVoices) loadTakeVoice(take, select = false)
    }

    /** The take was moved against the song or trimmed: follow it without reloading. */
    fun takeChanged(take: Take) {
        val voice = takeVoices[take.id] ?: return
        takeVoices[take.id] = TakeVoiceLoader.placed(take, voice)
        applyMix()
    }

    /** A take's file or place changed for good (it was cut): prepare it again if it is heard. */
    fun reloadTake(take: Take) {
        takeVoices.remove(take.id)
        if (_state.value.voiceTakeId == take.id) loadTakeVoice(take)
    }

    /** A take was deleted: forget it, and go back to the original voice if it was chosen. */
    fun forgetTake(takeId: String) {
        takeVoices.remove(takeId)
        if (_state.value.voiceTakeId == takeId) _state.update { it.copy(voiceTakeId = null) }
        if (mixOverride?.voiceTakeId == takeId) mixOverride = mixOverride?.copy(voiceTakeId = null)
        applyMix()
    }

    private fun loadTakeVoice(take: Take, select: Boolean = true) {
        if (take.id in takeVoices) {
            applyMix()
            return
        }
        if (select) {
            voiceJob?.cancel()
            _state.update { it.copy(voiceLoading = true) }
        }
        val job = scope.launch {
            try {
                // The take is converted to the song's sample rate: wait until the song is loaded.
                val rate = withTimeoutOrNull(5_000) {
                    while (player.audioFormat == null) delay(50)
                    player.audioFormat!!.sampleRate
                } ?: return@launch
                val voice = TakeVoiceLoader.load(take, library.takeFile(take), rate)
                takeVoices[take.id] = voice
                while (takeVoices.size > 2) takeVoices.remove(takeVoices.keys.first { it != take.id })
                applyMix()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot prepare take ${take.id}", e)
                if (_state.value.voiceTakeId == take.id) {
                    _state.update { it.copy(voiceTakeId = null, error = appContext.getString(R.string.error_take_unreadable)) }
                    applyMix()
                }
            } finally {
                if (select) _state.update { it.copy(voiceLoading = false) }
            }
        }
        if (select) voiceJob = job
    }

    /** Sends the current choice of voice and volumes to the mixer. */
    private fun applyMix() {
        val s = _state.value
        val take = s.voiceTakeId?.let { takeVoices[it] }
        voiceMix.take = take
        voiceMix.takeGain = if (take != null) s.voiceVolume else 0f
        voiceMix.voiceGain = if (s.voiceTakeId == null) s.voiceVolume else 0f
        voiceMix.baseGain = s.baseVolume
    }

    /** Stops and forgets the current song (e.g. when it is deleted). */
    fun close() {
        savePosition()
        clearLoopMessage()
        player.stop()
        player.clearMediaItems()
        _state.value = PlayerUiState()
        mixOverride = null
        applyMix()
    }

    fun togglePlay() = if (player.isPlaying) player.pause() else play()

    fun play() {
        moveToPlayStart()
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    /**
     * Goes where [play] would start: back to the start (of the loop or the useful part) when the
     * song has ended or is outside the useful part. Lets a take note where the song really starts.
     */
    fun moveToPlayStart() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(_state.value.loop?.startMs ?: _state.value.trimStartMs)
        else if (_state.value.loop == null && !insideTrim(positionMs)) player.seekTo(_state.value.trimStartMs)
        else Cuts.partAt(positionMs, _state.value.cuts)?.let { player.seekTo(it.endMs) }
    }

    // --- the useful part of the song ---

    private var trimMessage: PlayerMessage? = null

    /** Jumps over the pieces cut in the middle; inside a loop, back to its start if the piece ends after it. */
    private val middleCuts = CutSkipper(player, after = { part -> _state.value.loop?.takeIf { part.endMs >= it.endMs }?.startMs ?: part.endMs })

    private fun insideTrim(ms: Long): Boolean {
        val s = _state.value
        return ms >= s.trimStartMs && (s.trimEndMs <= 0 || ms < s.trimEndMs) && !Cuts.isRemoved(ms, s.cuts)
    }

    /**
     * Keeps playback inside [start, end] (0 = no limit) and out of [cuts]; e.g. without the talk
     * before, between and after the runs of a rehearsal.
     */
    fun setTrim(song: Song, startMs: Long, endMs: Long, cuts: List<TrimRange>) {
        if (_state.value.songId != song.id) return
        _state.update { it.copy(trimStartMs = startMs, trimEndMs = endMs, cuts = cuts) }
        refreshTrim()
        if (!insideTrim(positionMs)) seekTo(Cuts.skip(positionMs, cuts).takeIf { insideTrim(it) } ?: startMs)
    }

    private fun refreshTrim() {
        middleCuts.set(_state.value.cuts)
        trimMessage?.cancel()
        trimMessage = null
        val end = _state.value.trimEndMs.takeIf { it > 0 } ?: return
        trimMessage = player.createMessage { _, _ ->
            // At the end of the useful part: like the end of the song (a loop has its own jump).
            if (_state.value.loop == null && _state.value.trimEndMs == end) {
                player.pause()
                player.seekTo(_state.value.trimStartMs)
            }
        }
            .setLooper(Looper.getMainLooper())
            .setPosition(0, end)
            .setDeleteAfterDelivery(false)
            .send()
    }

    fun pause() = player.pause()

    /** Moves to [ms]; inside a piece cut in the middle, to the end of that piece. */
    fun seekTo(ms: Long) {
        val duration = _state.value.durationMs
        val target = Cuts.skip(ms, _state.value.cuts)
        player.seekTo(if (duration > 0) target.coerceIn(0, duration) else target.coerceAtLeast(0))
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    // --- speed and pitch ---

    fun setSpeed(speed: Double) {
        val s = ((speed.coerceIn(MIN_SPEED, MAX_SPEED) * 100).roundToInt()) / 100.0
        if (s == _state.value.speed) return
        _state.update { it.copy(speed = s) }
        applyStretch()
        persistSongSettings()
    }

    fun setPitch(semitones: Int, cents: Int) {
        val st = semitones.coerceIn(-12, 12)
        val c = cents.coerceIn(-50, 50)
        _state.update { it.copy(semitones = st, cents = c) }
        applyStretch()
        persistSongSettings()
    }

    private fun applyStretch() {
        val s = _state.value
        stretch.speed = s.speed
        stretch.pitchScale = pitchScale(s.semitones, s.cents)
        // While paused, audio already queued for the speaker still has the old settings:
        // re-seek to the same spot to replace it, so the change is heard as soon as play resumes.
        if (!player.isPlaying && player.playbackState == Player.STATE_READY) player.seekTo(player.currentPosition)
    }

    /** Saves speed/pitch with the song, after the user stops moving the slider. */
    private fun persistSongSettings() {
        persistJob?.cancel()
        persistJob = scope.launch {
            delay(600)
            val s = _state.value
            val id = s.songId ?: return@launch
            // During a recording with a guide voice, the user's own mix is what gets saved.
            val mix = mixOverride ?: MixSnapshot(s.voiceTakeId, s.voiceVolume, s.baseVolume)
            library.updateSong(id) {
                it.copy(
                    speed = s.speed, semitones = s.semitones, cents = s.cents,
                    voiceVolume = mix.voiceVolume, baseVolume = mix.baseVolume, voiceTakeId = mix.voiceTakeId,
                )
            }
        }
    }

    // --- A-B loop ---

    /** A button: puts A at the current position, or removes it if it is already set. */
    fun toggleLoopA() {
        if (_state.value.loopA == null) {
            setLoopA()
        } else {
            _state.update { it.copy(loopA = null, loopEnabled = false) }
            refreshLoop()
        }
    }

    /** B button: puts B at the current position, or removes it if it is already set. */
    fun toggleLoopB() {
        if (_state.value.loopB == null) {
            setLoopB()
        } else {
            _state.update { it.copy(loopB = null, loopEnabled = false) }
            refreshLoop()
        }
    }

    fun setLoopA(ms: Long = positionMs) {
        _state.update {
            val b = it.loopB?.takeIf { b -> b - ms >= LoopRange.MIN_LOOP_MS }
            it.copy(loopA = ms, loopB = b, loopEnabled = b != null || it.loopEnabled)
        }
        refreshLoop()
    }

    fun setLoopB(ms: Long = positionMs) {
        _state.update {
            val a = it.loopA ?: 0L
            if (ms - a < LoopRange.MIN_LOOP_MS) return
            it.copy(loopA = a, loopB = ms, loopEnabled = true)
        }
        refreshLoop()
        // Jump back to A right away, so the user immediately hears the loop.
        if (player.isPlaying) seekTo(_state.value.loopA ?: 0)
    }

    fun setLoop(range: LoopRange) {
        _state.update { it.copy(loopA = range.startMs, loopB = range.endMs, loopEnabled = true) }
        refreshLoop()
        seekTo(range.startMs)
    }

    fun setLoopEnabled(enabled: Boolean) {
        _state.update { it.copy(loopEnabled = enabled) }
        refreshLoop()
    }

    fun clearLoop() {
        _state.update { it.copy(loopA = null, loopB = null, loopEnabled = false) }
        refreshLoop()
    }

    /**
     * A player message fires when playback reaches B and jumps back to A. It is kept after
     * delivery, so it fires again on every repetition.
     */
    private fun refreshLoop() {
        clearLoopMessage()
        val loop = _state.value.loop ?: return
        loopMessage = player.createMessage { _, _ ->
            if (_state.value.loop == loop) player.seekTo(loop.startMs)
        }
            .setLooper(Looper.getMainLooper())
            .setPosition(0, loop.endMs)
            .setDeleteAfterDelivery(false)
            .send()
        val pos = positionMs
        if (pos < loop.startMs || pos > loop.endMs) seekTo(loop.startMs)
    }

    private fun clearLoopMessage() {
        loopMessage?.cancel()
        loopMessage = null
    }

    private fun onEnded() {
        val loop = _state.value.loop
        if (loop != null) {
            player.seekTo(loop.startMs)
            player.play()
        } else {
            _state.value.songId?.let { id -> library.updateSongAsync(id) { it.copy(lastPositionMs = 0) } }
        }
    }

    // --- bookkeeping ---

    private fun savePosition() {
        val id = _state.value.songId ?: return
        val pos = positionMs
        library.updateSongAsync(id) { it.copy(lastPositionMs = pos) }
    }

    private fun storeDurationIfMissing() {
        val id = _state.value.songId ?: return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        library.updateSongAsync(id) { if (it.durationMs == duration) it else it.copy(durationMs = duration) }
    }

    /** Counts practice time while a song plays; saved every few seconds. */
    private suspend fun trackPracticeTime() {
        var songId: String? = null
        var seconds = 0L
        while (scope.isActive) {
            delay(1_000)
            val current = _state.value.songId
            if (current != songId) {
                flushPractice(songId, seconds)
                songId = current
                seconds = 0
            }
            if (player.isPlaying) seconds++
            if (seconds >= 10 || (!player.isPlaying && seconds > 0)) {
                flushPractice(songId, seconds)
                seconds = 0
            }
        }
    }

    private fun flushPractice(songId: String?, seconds: Long) {
        if (songId == null || seconds == 0L) return
        val now = System.currentTimeMillis()
        library.updateSongAsync(songId) { it.copy(practiceSeconds = it.practiceSeconds + seconds, lastPlayedAt = now) }
    }

    fun consumeError() = _state.update { it.copy(error = null) }

    companion object {
        private const val TAG = "PlayerEngine"
        const val MIN_SPEED = 0.25
        const val MAX_SPEED = 2.0

        @Volatile private var instance: PlayerEngine? = null

        fun get(context: Context): PlayerEngine =
            instance ?: synchronized(this) {
                instance ?: PlayerEngine(context).also { instance = it }
            }
    }
}

/**
 * Replaces ExoPlayer's default speed processor (Sonic) with ours. ExoPlayer's own speed always
 * stays 1.0; the position it reports is corrected through [StretchAudioProcessor.mediaDurationUs].
 */
@OptIn(UnstableApi::class)
private class StretchProcessorChain(
    private val stemMix: VoiceMixAudioProcessor,
    private val processor: StretchAudioProcessor,
) : AudioProcessorChain {
    // The stem mixer runs first, so the stretcher only works on two channels.
    override fun getAudioProcessors(): Array<AudioProcessor> = arrayOf(stemMix, processor)
    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters) = PlaybackParameters.DEFAULT
    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean) = false
    override fun getMediaDuration(playoutDuration: Long) = processor.mediaDurationUs(playoutDuration)
    override fun getSkippedOutputFrameCount() = 0L
}
