package it.michele.diapason.ui.voice

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import it.michele.diapason.MainActivity
import it.michele.diapason.R
import it.michele.diapason.Tab
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.recorder.InputDevice
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.audio.recorder.StudioRecorder
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import it.michele.diapason.library.Song
import it.michele.diapason.library.SharePackages
import it.michele.diapason.library.SongDocument
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.SongRequests
import it.michele.diapason.library.Take
import it.michele.diapason.library.cleanTitle
import it.michele.diapason.library.titleKey
import it.michele.diapason.ui.components.TitleSuggestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.text.Normalizer

/** Which part of the Voice tab is shown. */
sealed interface VoicePage {
    data object Live : VoicePage
    data object List : VoicePage
    data class Player(val entryId: String) : VoicePage
}

/**
 * Something the user sang: a free recording of the Voice tab, or a take recorded on a Library
 * song. Both are listed together, grouped by song, to compare the same song across dates.
 */
data class VoiceEntry(
    val id: String,
    /** Song title, "" when not given yet. */
    val title: String,
    val artist: String,
    val date: Long,
    val durationMs: Long,
    val file: File,
    val sizeBytes: Long,
    /** Set for a free recording. */
    val recording: Recording? = null,
    /** Set for a take: the song it was recorded on, and the take itself. */
    val song: Song? = null,
    val take: Take? = null,
)

/** All the entries of one song (same [titleKey]), newest first. */
data class VoiceGroup(val title: String, val artist: String, val entries: List<VoiceEntry>)

/** Recording, the list of recordings and their playback (with the notes) in the Voice tab. */
class RecordingsViewModel(app: Application) : AndroidViewModel(app) {

    val engine = RecorderEngine.get(app)
    private val studio = StudioRecorder.get(app)
    private val repository = LibraryRepository.get(app)
    private val songPlayer = PlayerEngine.get(app)

    val state: StateFlow<RecorderState> = engine.state

    val library: StateFlow<Library> = repository.library

    /** Free recordings and takes, newest first. */
    val entries: StateFlow<List<VoiceEntry>> = repository.library
        .map { lib -> entriesOf(lib) }
        .flowOn(Dispatchers.IO) // reads file sizes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The same entries, grouped by song; the group sung most recently first. */
    val groups: StateFlow<List<VoiceGroup>> = entries
        .map { list -> groupsOf(list) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun entriesOf(lib: Library): List<VoiceEntry> {
        val free = lib.recordings.map { r ->
            VoiceEntry(
                id = r.id,
                title = r.title,
                artist = r.artist,
                date = r.date,
                durationMs = r.durationMs,
                file = repository.recordingFile(r),
                sizeBytes = r.sizeBytes,
                recording = r,
            )
        }
        val takes = lib.songs.flatMap { song ->
            song.takes.map { t ->
                val file = repository.takeFile(t)
                VoiceEntry(
                    id = t.id,
                    title = song.title,
                    artist = song.artist,
                    date = t.createdAt,
                    durationMs = t.durationMs,
                    file = file,
                    sizeBytes = file.length(),
                    song = song,
                    take = t,
                )
            }
        }
        return (free + takes).sortedByDescending { it.date }
    }

    private fun groupsOf(list: List<VoiceEntry>): List<VoiceGroup> =
        list.groupBy { titleKey(it.title) }.map { (key, entries) ->
            // A title the user typed reads better than a file name like "23062026-Song-v4".
            val title = if (key.isEmpty()) "" else entries.firstOrNull { it.recording != null }?.title ?: cleanTitle(entries.first().title)
            VoiceGroup(title, entries.firstNotNullOfOrNull { e -> e.artist.ifBlank { null } }.orEmpty(), entries)
        }

    fun entry(id: String): VoiceEntry? = entries.value.firstOrNull { it.id == id }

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

    fun open(entry: VoiceEntry) {
        _page.value = VoicePage.Player(entry.id)
        load(entry)
    }

    /** Shows the song of a take in the Library, where it can be heard over the song again. */
    fun openInLibrary(entry: VoiceEntry) {
        val song = entry.song ?: return
        stopPlayback()
        SongRequests.open(song.id)
        MainActivity.pendingTab.value = Tab.LIBRARY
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

    // --- title, artist, date ---

    /** The recording just made, waiting for its title. */
    val justSaved: StateFlow<String?> = studio.justSaved

    fun titleAsked() = studio.titleAsked()

    fun setDetails(recording: Recording, title: String, artist: String, date: Long) {
        viewModelScope.launch {
            repository.updateRecording(recording.id) { it.copy(title = title.trim(), artist = artist.trim(), date = date) }
        }
    }

    /**
     * Titles to offer for [query]: the song open in the Library first (it is probably the one
     * just sung), then songs and earlier recordings, most recently used first.
     */
    fun suggestions(query: String, limit: Int = 4): List<TitleSuggestion> {
        val lib = repository.library.value
        val current = lib.song(songPlayer.state.value.songId)
        val songs = lib.songs.map { maxOf(it.lastPlayedAt, it.addedAt) to TitleSuggestion(cleanTitle(it.title), it.artist) }
        val earlier = lib.recordings.filter { it.title.isNotBlank() }.map { it.createdAt to TitleSuggestion(it.title, it.artist) }
        val all = listOfNotNull(current?.let { TitleSuggestion(cleanTitle(it.title), it.artist) }) +
            (songs + earlier).sortedByDescending { it.first }.map { it.second }
        val wanted = searchable(query)
        return all.groupBy { titleKey(it.title) }.values
            // Versions of the same song: offer it once, with an artist if any version has one.
            .map { same -> same.first().copy(artist = same.firstNotNullOfOrNull { it.artist.ifBlank { null } }.orEmpty()) }
            .filter { wanted.isEmpty() || wanted in searchable(it.title) || wanted in searchable(it.artist) }
            .filterNot { searchable(it.title) == wanted }
            .take(limit)
    }

    private fun searchable(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "")
        .lowercase()
        .trim()

    // --- playback ---

    private fun load(entry: VoiceEntry) {
        _playingId.value = entry.id
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(entry.file)))
        player.prepare()
        _track.value = null
        viewModelScope.launch {
            val audio = entry.file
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

    fun delete(entry: VoiceEntry) {
        if (_playingId.value == entry.id) stopPlayback()
        if ((_page.value as? VoicePage.Player)?.entryId == entry.id) _page.value = VoicePage.List
        viewModelScope.launch {
            when {
                entry.recording != null -> repository.deleteRecording(entry.recording.id)
                entry.song != null && entry.take != null -> repository.deleteTake(entry.song.id, entry.take.id)
            }
        }
    }

    fun addToLibrary(recording: Recording, title: String) {
        viewModelScope.launch {
            repository.recordingToSong(recording)
            _message.value = getApplication<Application>().getString(R.string.recordings_added_to_library, title)
        }
    }

    // --- sending a recording to a friend ---

    private val packages = SharePackages(app, repository)
    private val settings = SettingsRepository.get(app)

    /** The name friends see on what the user shares (asked once). */
    val shareName: StateFlow<String> = settings.settings.map { it.shareName }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun shareRecording(recording: Recording, name: String, onReady: (File) -> Unit) {
        viewModelScope.launch {
            settings.update { it.copy(shareName = name.trim()) }
            try {
                onReady(packages.exportRecording(recording, name))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = getApplication<Application>().getString(R.string.share_failed)
            }
        }
    }

    // --- lyrics and chords of the song with the same title ---

    fun documentFile(document: SongDocument): File = repository.documentFile(document)

    fun setScrollSpeed(document: SongDocument, speed: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(scrollSpeed = speed) } }
    }

    fun consumeMessage() {
        _message.value = null
    }

    override fun onCleared() {
        player.release()
    }
}
