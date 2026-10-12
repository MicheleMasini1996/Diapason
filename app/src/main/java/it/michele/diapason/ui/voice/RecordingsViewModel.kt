package it.michele.diapason.ui.voice

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import it.michele.diapason.R
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.recorder.InputDevice
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.audio.recorder.StudioRecorder
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import it.michele.diapason.library.SongDocument
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

/** Which part of the Voice tab is shown. */
sealed interface VoicePage {
    data object Live : VoicePage
    data object List : VoicePage
    data class Player(val recordingId: String) : VoicePage
}

/** Recording, the list of recordings and their playback (with the notes) in the Voice tab. */
class RecordingsViewModel(app: Application) : AndroidViewModel(app) {

    val engine = RecorderEngine.get(app)
    private val studio = StudioRecorder.get(app)
    private val repository = LibraryRepository.get(app)

    val state: StateFlow<RecorderState> = engine.state

    val recordings: StateFlow<List<Recording>> = repository.library
        .map { lib -> lib.recordings.sortedByDescending { it.createdAt } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _page = MutableStateFlow<VoicePage>(VoicePage.Live)
    val page: StateFlow<VoicePage> = _page.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // --- playback ---

    private val player = ExoPlayer.Builder(app).build()
    private val _playingId = MutableStateFlow<String?>(null)
    val playingId: StateFlow<String?> = _playingId.asStateFlow()
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Notes of the open recording (null while loading or if it has no sound). */
    private val _track = MutableStateFlow<PitchTrack?>(null)
    val track: StateFlow<PitchTrack?> = _track.asStateFlow()
    private val _analysing = MutableStateFlow(false)
    val analysing: StateFlow<Boolean> = _analysing.asStateFlow()

    val playPositionMs: Long get() = player.currentPosition

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    player.seekTo(0)
                    player.pause()
                }
            }
        })
    }

    // --- navigation inside the tab ---

    fun showLive() {
        stopPlayback()
        _page.value = VoicePage.Live
    }

    fun showList() {
        stopPlayback()
        _page.value = VoicePage.List
    }

    fun open(recording: Recording) {
        _page.value = VoicePage.Player(recording.id)
        load(recording)
    }

    // --- recording ---

    fun record() {
        stopPlayback()
        viewModelScope.launch {
            if (!studio.start()) _message.value = getApplication<Application>().getString(R.string.rec_error_busy)
        }
    }

    fun stop() {
        engine.stopRecording()
    }

    fun togglePause() = if (state.value.paused) engine.resume() else engine.pause()

    fun discard() = engine.cancelRecording()

    fun setGain(db: Float) = engine.setGain(db)

    fun inputs(): List<InputDevice> = engine.inputs()

    fun selectInput(device: InputDevice?) {
        engine.preferredInputId = device?.id
        engine.restartInput()
    }

    // --- playback ---

    fun fileOf(recording: Recording): File = repository.recordingFile(recording)

    private fun load(recording: Recording) {
        _playingId.value = recording.id
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(fileOf(recording))))
        player.prepare()
        _track.value = null
        viewModelScope.launch {
            val audio = fileOf(recording)
            val saved = PitchTrack.load(PitchTrack.fileFor(audio))
            _track.value = saved ?: run {
                // Recordings made before notes were saved: analyse once and keep the result.
                _analysing.value = true
                PitchTrack.analyze(audio)?.also { it.save(PitchTrack.fileFor(audio)) }.also { _analysing.value = false }
            }
        }
    }

    fun togglePlay() = if (player.isPlaying) player.pause() else player.play()

    fun seek(ms: Long) = player.seekTo(ms.coerceAtLeast(0))

    fun seekBy(deltaMs: Long) = seek(player.currentPosition + deltaMs)

    private fun stopPlayback() {
        player.stop()
        _playingId.value = null
    }

    // --- lyrics and chords of the song with the same title ---

    val library: StateFlow<Library> = repository.library

    fun documentFile(document: SongDocument): File = repository.documentFile(document)

    fun setScrollSpeed(document: SongDocument, speed: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(scrollSpeed = speed) } }
    }

    fun rename(recording: Recording, name: String) {
        viewModelScope.launch { repository.renameRecording(recording.id, name) }
    }

    fun delete(recording: Recording) {
        if (_playingId.value == recording.id) stopPlayback()
        if ((_page.value as? VoicePage.Player)?.recordingId == recording.id) _page.value = VoicePage.List
        viewModelScope.launch { repository.deleteRecording(recording.id) }
    }

    fun addToLibrary(recording: Recording) {
        viewModelScope.launch {
            repository.recordingToSong(recording)
            _message.value = getApplication<Application>().getString(R.string.recordings_added_to_library, recording.name)
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    override fun onCleared() {
        player.release()
    }
}
