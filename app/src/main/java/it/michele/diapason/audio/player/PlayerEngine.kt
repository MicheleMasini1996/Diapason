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
import kotlinx.coroutines.CoroutineStart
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** A section of the song that repeats. */
data class LoopRange(val startMs: Long, val endMs: Long) {
    val isValid: Boolean get() = endMs - startMs >= MIN_LOOP_MS

    companion object {
        const val MIN_LOOP_MS = 300L
    }
}

/** What is heard of a song: the voices over the base, or one of the two. */
enum class SongMix { ALL, BASE_ONLY, VOICES_ONLY }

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
    /**
     * Volume of the voices together: 1, or 0 while only the base is heard (each voice has its own
     * in [voiceBalance]; a recording sets here how loud its guide is). And volume of the base (the
     * whole song when not separated).
     */
    val voiceVolume: Float = 1f,
    val baseVolume: Float = 1f,
    /**
     * The voices on over the base, in the order they were turned on ([Song.voices]): the
     * original one and takes sung over the base, as layers.
     */
    val voices: List<String> = listOf(Song.ORIGINAL_VOICE),
    /** Each voice's own volume; missing = full. */
    val voiceBalance: Map<String, Float> = emptyMap(),
    /** The voice picked to see its score and notes, heard or not (null: see [focusVoice]). */
    val followed: String? = null,
    /** A take turned on is being prepared (a second or two). */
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

    /** The takes on over the base. */
    val voiceTakeIds: List<String> get() = voices.filter { it != Song.ORIGINAL_VOICE }

    /** The voices really heard: the original one is a voice of its own only in a separated song. */
    val heardVoices: List<String> get() = if (hasStems) voices else voiceTakeIds

    /**
     * The voice the score and the notes graph follow: the one picked, else the last one turned on
     * among those really heard (a voice at 0 % is skipped, its notes would not match the sound).
     */
    val focusVoice: String?
        get() = followed?.takeIf { hasStems || it != Song.ORIGINAL_VOICE }
            ?: heardVoices.lastOrNull { balanceOf(it) > 0f }
            ?: heardVoices.lastOrNull()

    fun balanceOf(voice: String): Float = voiceBalance[voice] ?: 1f

    /** The voices on that make a sound: none while only the base is heard. */
    val audibleVoices: List<String> get() = if (voiceVolume > 0f) heardVoices.filter { balanceOf(it) > 0f } else emptyList()

    /** What is heard, whichever way the volumes got there. */
    val mix: SongMix
        get() = when {
            audibleVoices.isEmpty() -> SongMix.BASE_ONLY
            baseVolume <= 0f -> SongMix.VOICES_ONLY
            else -> SongMix.ALL
        }

    /**
     * The same voices on, with [mix] heard. What was asked for always makes a sound: a base that
     * was off comes back at [base], and if every voice on is at 0 % the last one goes to full.
     */
    fun withMix(mix: SongMix, base: Float = 1f): PlayerUiState {
        val baseOn = if (baseVolume > 0f) baseVolume else base
        if (mix == SongMix.BASE_ONLY) return copy(voiceVolume = 0f, baseVolume = baseOn)
        val silent = heardVoices.lastOrNull()?.takeIf { heardVoices.none { v -> balanceOf(v) > 0f } }
        return copy(
            voiceVolume = 1f,
            baseVolume = if (mix == SongMix.VOICES_ONLY) 0f else baseOn,
            voiceBalance = if (silent != null) voiceBalance + (silent to 1f) else voiceBalance,
        )
    }

    /**
     * [voice] turned on or off. Turned on, it goes on top of the others, comes into focus and is
     * always heard: at full volume if it was at 0 %. The voices [excluded] go off, and so do the
     * others if only the base was heard: their ticks looked off, they must not come back by surprise.
     */
    fun withVoice(voice: String, on: Boolean, excluded: Set<String> = emptySet()): PlayerUiState {
        if (!on) return copy(voices = voices - voice, followed = followed.takeIf { it != voice })
        val silent = if (voiceVolume > 0f) emptyList() else heardVoices
        return copy(
            voices = voices - excluded - silent.toSet() - voice + voice,
            voiceVolume = 1f,
            voiceBalance = if (balanceOf(voice) > 0f) voiceBalance else voiceBalance + (voice to 1f),
            followed = null,
        )
    }

    /** The volume at which the [guide] voices of a recording are heard now (the loudest one's); full if they are silent. */
    fun guideVolume(guide: List<String>): Float = guide.maxOfOrNull(::balanceOf)?.takeIf { it > 0f } ?: 1f

    /** The volumes of the [guide] voices against each other: the loudest at full, none silent. */
    fun guideBalance(guide: List<String>): Map<String, Float> {
        val loudest = guideVolume(guide)
        return guide.associateWith { voice -> balanceOf(voice).takeIf { it > 0f }?.div(loudest) ?: 1f }
    }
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
            voiceVolume = if (song.voiceVolume > 0f) 1f else 0f,
            baseVolume = song.baseVolume,
            voices = song.voices.filter { id -> id == Song.ORIGINAL_VOICE || song.takes.any { it.id == id && it.withBase } }.let { heard ->
                // A singer heard (e.g. marked as one while the song was closed): not the original voice too.
                if (heard.any { id -> song.takes.any { it.id == id && it.songSinger } }) heard - Song.ORIGINAL_VOICE else heard
            },
            voiceBalance = song.ownVoiceVolumes,
            trimStartMs = song.trimStartMs,
            trimEndMs = song.trimEndMs,
            cuts = song.cuts,
        )
        mixOverride = null
        baseBefore = null
        preparedIds = emptySet()
        trimCache()
        applyMix()
        song.takes.filter { it.id in _state.value.voices }.forEach(::loadTakeVoice)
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

    /** The base's volume before only the voices were heard, to put it back (null: full). */
    private var baseBefore: Float? = null

    /**
     * Hears the voices over the base, or one of the two. With no voice on, the original one comes
     * on (in a song not separated, the newest take): asking for the voice always gives one.
     */
    fun setMix(song: Song, mix: SongMix) {
        if (_state.value.songId != song.id) open(song)
        if (mix != SongMix.BASE_ONLY && _state.value.heardVoices.isEmpty()) {
            val voice = if (_state.value.hasStems) Song.ORIGINAL_VOICE else song.takes.filter { it.withBase }.maxByOrNull { it.createdAt }?.id
            if (voice != null) setVoiceOn(song, voice, true)
        }
        val base = _state.value.baseVolume.takeIf { it > 0f } ?: baseBefore
        _state.update { it.withMix(mix, base ?: 1f) }
        baseBefore = base.takeIf { mix == SongMix.VOICES_ONLY }
        applyMix()
        persistSongSettings()
    }

    /** The base's volume, 0..1. */
    fun setBaseVolume(volume: Float) {
        baseBefore = null
        _state.update { it.copy(baseVolume = volume.coerceIn(0f, 1f)) }
        applyMix()
        persistSongSettings()
    }

    // --- the voices heard over the base: the original one and takes, as layers ---

    /** Prepared takes (song time, ready to mix): only those heard or asked for, they are big. */
    private val takeVoices = LinkedHashMap<String, TakeVoice>()
    /** Takes being prepared, by id. */
    private val loading = HashMap<String, Job>()
    /** Lets one take be prepared at a time (see [loadTakeVoice]). */
    private val preparing = Mutex()
    /** Takes asked for ahead (the guide of the next recording): kept ready too. */
    private var preparedIds: Set<String> = emptySet()
    /** While recording with guide voices: the user's own mix, to put back and to save. */
    private var mixOverride: MixSnapshot? = null

    data class MixSnapshot(val voices: List<String>, val voiceVolume: Float, val baseVolume: Float, val voiceBalance: Map<String, Float>)

    /**
     * Turns [voice] (a take's id, or [Song.ORIGINAL_VOICE]) on or off over the base. A voice turned
     * on goes on top of the others, e.g. a harmony over the lead, and comes into focus. False
     * when it would be one take too many.
     */
    fun setVoiceOn(song: Song, voice: String, on: Boolean): Boolean {
        if (_state.value.songId != song.id) open(song)
        if (on) {
            val take = song.takes.firstOrNull { it.id == voice }
            // The original voice holds all the song's singers: never heard together with one of them.
            val next = _state.value.withVoice(voice, true, excluded = song.voicesExcludedBy(voice))
            if (take != null && next.voiceTakeIds.size > MAX_TAKES_HEARD) {
                _state.update { it.copy(error = appContext.getString(R.string.voice_too_many, MAX_TAKES_HEARD)) }
                return false
            }
            _state.value = next
            take?.let(::loadTakeVoice)
        } else {
            _state.update { it.withVoice(voice, false) }
        }
        trimCache()
        applyMix()
        persistSongSettings()
        return true
    }

    /**
     * A take was marked as one of the song's singers (or not any more): if it is heard, the
     * original voice goes off, since it holds that singer too.
     */
    fun singerChanged(song: Song) {
        if (_state.value.songId != song.id) return
        val singers = song.takes.filter { it.songSinger }.map { it.id }
        if (singers.none { it in _state.value.voices }) return
        _state.update { it.copy(voices = it.voices - Song.ORIGINAL_VOICE) }
        applyMix()
        persistSongSettings()
    }

    /** Makes [voice] the one the score and the notes graph follow, whether it is heard or not. */
    fun focusOn(voice: String) {
        // Among the voices on, the last one is in focus: so it still is when the song is opened again.
        _state.update { it.copy(voices = if (voice in it.voices) it.voices - voice + voice else it.voices, followed = voice) }
        persistSongSettings()
    }

    /** Sets [voice]'s own volume (0..1). */
    fun setVoiceBalance(voice: String, volume: Float) {
        _state.update { it.copy(voiceBalance = it.voiceBalance + (voice to volume.coerceIn(0f, 1f))) }
        applyMix()
        persistSongSettings()
    }

    private fun mixSnapshot() = _state.value.let { MixSnapshot(it.voices, it.voiceVolume, it.baseVolume, it.voiceBalance) }

    /**
     * A mix for the time of a recording: the guide [voices] at [voiceVolume], balanced as in the
     * user's own mix, over the base at [baseVolume]. Heard at once, never saved; [restoreMix] puts
     * the user's mix back.
     */
    fun setTemporaryMix(song: Song, voices: List<String>, voiceVolume: Float, baseVolume: Float) {
        if (mixOverride == null) mixOverride = mixSnapshot()
        _state.update {
            it.copy(
                voices = voices, voiceVolume = voiceVolume.coerceIn(0f, 1f), baseVolume = baseVolume.coerceIn(0f, 1f),
                voiceBalance = it.voiceBalance + it.guideBalance(voices),
            )
        }
        song.takes.filter { it.id in voices }.forEach(::loadTakeVoice)
        applyMix()
    }

    fun restoreMix() {
        val saved = mixOverride ?: return
        mixOverride = null
        _state.update { it.copy(voices = saved.voices, voiceVolume = saved.voiceVolume, baseVolume = saved.baseVolume, voiceBalance = saved.voiceBalance) }
        trimCache()
        applyMix()
    }

    /** Starts preparing [takes] early (the guide chosen before recording), so they are heard from the first second. */
    fun prepareTakes(takes: List<Take>) {
        preparedIds = takes.map { it.id }.toSet()
        takes.forEach(::loadTakeVoice)
        trimCache()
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
        loading.remove(take.id)?.cancel()
        if (take.id in keptIds()) loadTakeVoice(take)
    }

    /** A take was deleted: forget it, and take it out of the voices heard. */
    fun forgetTake(takeId: String) {
        takeVoices.remove(takeId)
        loading.remove(takeId)?.cancel()
        preparedIds = preparedIds - takeId
        _state.update { it.withVoice(takeId, false).copy(voiceBalance = it.voiceBalance - takeId) }
        mixOverride = mixOverride?.let { it.copy(voices = it.voices - takeId, voiceBalance = it.voiceBalance - takeId) }
        applyMix()
    }

    private fun loadTakeVoice(take: Take) {
        if (take.id in takeVoices || take.id in loading) return
        // Started only once listed, so that its end always finds itself in the list.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // The take is placed at the song's sample rate, if the player knows it by then.
                // Not giving up without it: the mixer converts any rate (giving up left the take silent).
                val rate = withTimeoutOrNull(5_000) {
                    while (player.audioFormat == null) delay(50)
                    player.audioFormat!!.sampleRate
                }
                // A whole-song take holds tens of MB while it is prepared: one at a time, so that
                // two of them never need that memory together (that crashed the app).
                val voice = preparing.withLock { TakeVoiceLoader.load(take, library.takeFile(take), rate) }
                takeVoices[take.id] = voice
                trimCache()
                applyMix()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot prepare take ${take.id}", e)
                takeFailed(take, R.string.error_take_unreadable)
            } catch (e: OutOfMemoryError) {
                // Said, instead of the app closing.
                Log.w(TAG, "No memory for take ${take.id}", e)
                takeFailed(take, R.string.error_take_memory)
            } finally {
                loading.remove(take.id)
                showLoading()
            }
        }
        loading[take.id] = job
        showLoading()
        job.start()
    }

    /** A take that cannot be heard goes off, with a message saying why (never silent while it looks on). */
    private fun takeFailed(take: Take, message: Int) {
        if (take.id !in _state.value.voices) return
        _state.update { it.copy(voices = it.voices - take.id, error = appContext.getString(message)) }
        applyMix()
    }

    /** "Preparing" shows while a take that should be heard is not ready yet. */
    private fun showLoading() = _state.update { s -> s.copy(voiceLoading = s.voices.any { it in loading }) }

    /** Takes to keep ready: those heard, those of the user's mix during a recording, the guide asked for. */
    private fun keptIds(): Set<String> = _state.value.voices.toSet() + mixOverride?.voices.orEmpty() + preparedIds

    /** Forgets the other prepared takes (each holds the whole take in memory) and stops preparing them. */
    private fun trimCache() {
        val keep = keptIds()
        takeVoices.keys.retainAll(keep)
        loading.filterKeys { it !in keep }.values.forEach { it.cancel() }
    }

    /** Sends the voices on and the volumes to the mixer. */
    private fun applyMix() {
        val s = _state.value
        voiceMix.voiceGain = if (Song.ORIGINAL_VOICE in s.voices) s.voiceVolume * s.balanceOf(Song.ORIGINAL_VOICE) else 0f
        voiceMix.takes = s.voiceTakeIds.mapNotNull { id -> takeVoices[id]?.let { TakeLayer(it, s.voiceVolume * s.balanceOf(id)) } }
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
        preparedIds = emptySet()
        trimCache()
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
            // During a recording with guide voices, the user's own mix is what gets saved.
            val mix = mixOverride ?: mixSnapshot()
            library.updateSong(id) {
                it.copy(
                    speed = s.speed, semitones = s.semitones, cents = s.cents,
                    voiceVolume = mix.voiceVolume, baseVolume = mix.baseVolume, voices = mix.voices, voiceBalance = mix.voiceBalance,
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

        /** Takes heard at once, at most: each one is held whole in memory (about 25 MB for 4 minutes). */
        const val MAX_TAKES_HEARD = 6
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
