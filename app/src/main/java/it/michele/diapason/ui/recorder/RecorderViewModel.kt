package it.michele.diapason.ui.recorder

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import it.michele.diapason.audio.recorder.InputDevice
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.audio.recorder.StudioRecorder
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class RecorderViewModel(app: Application) : AndroidViewModel(app) {

    val engine = RecorderEngine.get(app)
    private val studio = StudioRecorder.get(app)
    private val repository = LibraryRepository.get(app)

    val state: StateFlow<RecorderState> = engine.state

    val recordings: StateFlow<List<Recording>> = repository.library
        .map { lib -> lib.recordings.sortedByDescending { it.createdAt } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // --- playback of recordings ---

    private val player = ExoPlayer.Builder(app).build()
    private val _playingId = MutableStateFlow<String?>(null)
    val playingId: StateFlow<String?> = _playingId.asStateFlow()
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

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

    fun startMonitoring() = engine.startMonitoring()

    fun stopMonitoring() = engine.stopMonitoring()

    fun record() {
        stopPlayback()
        viewModelScope.launch {
            if (!studio.start()) _message.value = "Non riesco ad avviare la registrazione: il microfono è occupato?"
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

    fun fileOf(recording: Recording): File = repository.recordingFile(recording)

    fun togglePlay(recording: Recording) {
        if (_playingId.value == recording.id) {
            if (player.isPlaying) player.pause() else player.play()
            return
        }
        _playingId.value = recording.id
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(fileOf(recording))))
        player.prepare()
        player.play()
    }

    fun seek(ms: Long) = player.seekTo(ms)

    private fun stopPlayback() {
        player.stop()
        _playingId.value = null
    }

    fun rename(recording: Recording, name: String) {
        viewModelScope.launch { repository.renameRecording(recording.id, name) }
    }

    fun delete(recording: Recording) {
        if (_playingId.value == recording.id) stopPlayback()
        viewModelScope.launch { repository.deleteRecording(recording.id) }
    }

    fun addToLibrary(recording: Recording) {
        viewModelScope.launch {
            repository.recordingToSong(recording)
            _message.value = "\"${recording.name}\" è nella Libreria: puoi rallentarla e usare i loop."
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    override fun onCleared() {
        player.release()
    }
}
