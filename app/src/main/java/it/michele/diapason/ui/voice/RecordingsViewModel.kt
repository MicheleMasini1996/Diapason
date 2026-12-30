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
import it.michele.diapason.audio.analysis.SingingCoach
import it.michele.diapason.audio.analysis.Tuning
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.recorder.InputDevice
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.audio.recorder.StudioRecorder
import it.michele.diapason.audio.recorder.TakeController
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import it.michele.diapason.library.Song
import it.michele.diapason.library.SharePackages
import it.michele.diapason.library.SongDocument
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.SongRequests
import it.michele.diapason.library.Take
import it.michele.diapason.library.TrimRange
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.LibraryCutter
import it.michele.diapason.ui.components.OutgoingAudio
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.prepareAudio
import it.michele.diapason.library.removedParts
import it.michele.diapason.audio.player.CutSkipper
import it.michele.diapason.library.cleanTitle
import it.michele.diapason.library.titleKey
import it.michele.diapason.library.groupKey
import it.michele.diapason.library.mainTitle
import it.michele.diapason.library.versionPart
import it.michele.diapason.ui.components.TitleSuggestion
import it.michele.diapason.ui.library.ListPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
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
    /** The song it belongs to (see [groupKey]): "Song - bridge" goes with "Song". */
    val group: String = "",
    /** The song's name without the part ("Song" for "Song - bridge"). */
    val mainTitle: String = title,
    /** What the title adds to the song's name ("bridge", "full band"…), shown after the date. */
    val part: String? = null,
) {
    /** The parts skipped while playing (soft cuts). */
    val removed: List<TrimRange> get() = (recording ?: take)?.removedParts(durationMs).orEmpty()
}

/** All the entries of one song (same [titleKey]), newest first. */
data class VoiceGroup(val title: String, val artist: String, val entries: List<VoiceEntry>)

/** Recording in the Voice tab, and the list of recordings and their playback (with the notes), there and in the Library. */
class RecordingsViewModel(app: Application) : AndroidViewModel(app) {

    val engine = RecorderEngine.get(app)
    private val studio = StudioRecorder.get(app)
    private val repository = LibraryRepository.get(app)
    private val songPlayer = PlayerEngine.get(app)
    private val takes = TakeController.get(app)

    val state: StateFlow<RecorderState> = engine.state

    val library: StateFlow<Library> = repository.library

    /** Free recordings and takes, newest first (null until they are ready). */
    val entries: StateFlow<List<VoiceEntry>?> = repository.library
        .map { lib -> entriesOf(lib) }
        .flowOn(Dispatchers.IO) // reads file sizes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The same entries, grouped by song; the group sung most recently first. */
    val groups: StateFlow<List<VoiceGroup>> = entries
        .map { list -> groupsOf(list.orEmpty()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun entriesOf(lib: Library): List<VoiceEntry> {
        // "Song - bridge" joins "Song" when a song or a recording is called "Song".
        val keys = (lib.songs.map { it.title } + lib.recordings.map { it.title }).mapTo(HashSet(), ::titleKey)
        fun grouped(e: VoiceEntry) = e.copy(group = groupKey(e.title, keys), mainTitle = mainTitle(e.title, keys), part = versionPart(e.title, keys))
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
        return (lib.recordings.map(::entryOf) + takes).map(::grouped).sortedByDescending { it.date }
    }

    private fun entryOf(r: Recording) = VoiceEntry(
        id = r.id,
        title = r.title,
        artist = r.artist,
        date = r.date,
        durationMs = r.durationMs,
        file = repository.recordingFile(r),
        sizeBytes = r.sizeBytes,
        recording = r,
    )

    private fun groupsOf(list: List<VoiceEntry>): List<VoiceGroup> =
        list.groupBy { it.group }.map { (key, entries) ->
            // A title the user typed reads better than a file name like "23062026-Song-v4".
            val typed = entries.firstOrNull { it.recording != null && titleKey(it.title) == key }?.title
            val title = if (key.isEmpty()) "" else typed ?: cleanTitle(entries.first().mainTitle)
            VoiceGroup(title, entries.firstNotNullOfOrNull { e -> e.artist.ifBlank { null } }.orEmpty(), entries)
        }

    private val _page = MutableStateFlow<VoicePage>(VoicePage.Live)
    val page: StateFlow<VoicePage> = _page.asStateFlow()

    /** Where the Voice tab's list was left, to find it the same after listening to one of its entries. */
    val listPlace = ListPlace()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    // --- playback ---

    private val player = ExoPlayer.Builder(app).build()
    /** The parts cut from the open recording are skipped. */
    private val cuts: CutSkipper = CutSkipper(player, onEnd = { player.pause(); player.seekTo(startOfSound()) })
    /** The entry in the player: the one whose page is open, here or in the Library. */
    private var loadedId: String? = null
    private var loadedFile: File? = null
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /** Notes of the open recording (null while loading or if it has no sound). */
    private val _track = MutableStateFlow<PitchTrack?>(null)
    val track: StateFlow<PitchTrack?> = _track.asStateFlow()
    private val _analysing = MutableStateFlow(false)
    val analysing: StateFlow<Boolean> = _analysing.asStateFlow()

    /** Key and tuning of songs (for takes), and the tuning of free recordings. */
    val coach = SingingCoach.get(app)

    /** Tuning of the instruments in the open free recording (null while measured, or for a take). */
    private val _tuning = MutableStateFlow<Tuning?>(null)
    val tuning: StateFlow<Tuning?> = _tuning.asStateFlow()
    private val _measuringTuning = MutableStateFlow(false)
    val measuringTuning: StateFlow<Boolean> = _measuringTuning.asStateFlow()
    private var loading: Job? = null

    val playPositionMs: Long get() = player.currentPosition

    /** The open recording is playing (not paused). */
    val playing: Boolean get() = player.isPlaying

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    player.seekTo(startOfSound())
                    player.pause()
                }
            }
        })
        // One thing plays at a time: the song of the Library, a take, or a recording (see [play]).
        viewModelScope.launch {
            combine(songPlayer.state, takes.state) { song, take -> song.isPlaying || take.playingTakeId != null }
                .distinctUntilChanged()
                .collect { otherPlaying -> if (otherPlaying) player.pause() }
        }
    }

    // --- navigation inside the tab ---

    fun showLive() {
        stopPlayback()
        clearSelection()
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
        SongRequests.open(song.id, entry.take?.id)
        MainActivity.pendingTab.value = Tab.LIBRARY
    }

    /** From the Library: the Voice tab where recordings are made. */
    fun openRecorder() {
        showLive()
        MainActivity.pendingTab.value = Tab.VOICE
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
        val songs = lib.songs.map { it.lastUsedAt to TitleSuggestion(cleanTitle(it.title), it.artist) }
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

    /** Gets [entry] ready to play, unless it is already. After a new cut: the new file, or the new parts to skip. */
    fun load(entry: VoiceEntry) {
        if (loadedId == entry.id && loadedFile == entry.file) {
            cuts.set(entry.removed)
            return
        }
        loadedId = entry.id
        loadedFile = entry.file
        // It waits for the play button, also when the one before was playing.
        player.pause()
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(entry.file)))
        player.prepare()
        cuts.set(entry.removed)
        player.seekTo(startOfSound())
        _track.value = null
        _tuning.value = null
        loading?.cancel()
        loading = viewModelScope.launch {
            val audio = entry.file
            val saved = PitchTrack.load(PitchTrack.fileFor(audio))
            val track = saved ?: run {
                // Recordings made before notes were saved: analyse once and keep the result.
                _analysing.value = true
                try {
                    PitchTrack.analyze(audio)?.also { it.save(PitchTrack.fileFor(audio)) }
                } finally {
                    _analysing.value = false
                }
            }
            _track.value = track
            // A free recording is compared with the instruments heard in it (a rehearsal), if any.
            val recording = entry.recording ?: return@launch
            _measuringTuning.value = true
            try {
                _tuning.value = coach.recordingTuning(recording)
            } finally {
                _measuringTuning.value = false
            }
        }
    }

    fun togglePlay() = if (player.isPlaying) player.pause() else play()

    fun play() {
        // A take being sung over a song ends here, and is kept: as when another song is opened.
        if (takes.state.value.isRecording) takes.stopRecording()
        takes.stopPlayback()
        songPlayer.pause()
        player.play()
    }

    fun pause() = player.pause()

    fun recordingFile(recording: Recording): File = repository.recordingFile(recording)

    /** Where the kept sound starts (after a cut start). */
    private fun startOfSound(): Long = cuts.startFrom(0)

    /** Moves to [ms]; inside a part cut away, to where the sound goes on. */
    fun seek(ms: Long) = player.seekTo(cuts.startFrom(ms.coerceAtLeast(0)))

    fun seekBy(deltaMs: Long) = seek(player.currentPosition + deltaMs)

    /** The page of a recording was closed. */
    fun stopPlayback() {
        player.stop()
        loadedId = null
        loadedFile = null
    }

    // --- choosing several, to send them ---

    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    fun toggleSelection(entry: VoiceEntry) {
        _selection.value = if (entry.id in _selection.value) _selection.value - entry.id else _selection.value + entry.id
    }

    /** Selects all of [entries] too, or none when they all are selected already. */
    fun selectAll(entries: List<VoiceEntry>) {
        val all = entries.map { it.id }.toSet()
        _selection.value = if (_selection.value.containsAll(all)) emptySet() else _selection.value + all
    }

    fun clearSelection() {
        _selection.value = emptySet()
    }

    private val _preparing = MutableStateFlow(false)
    /** Files are being made ready to send. */
    val preparing: StateFlow<Boolean> = _preparing.asStateFlow()

    /**
     * The audio files of [chosen], as they sound in the app (parts cut softly are left out), named
     * "Song - Take 1" or "Song - 23 Jun 2026", handed to [onReady] for the share sheet.
     */
    fun prepareToSend(chosen: List<VoiceEntry>, onReady: (List<File>) -> Unit) {
        if (chosen.isEmpty()) return
        val untitled = getApplication<Application>().getString(R.string.recordings_untitled)
        viewModelScope.launch {
            _preparing.value = true
            try {
                onReady(prepareAudio(getApplication(), chosen.map { OutgoingAudio(it.file, sendName(it, untitled), it.removed, it.durationMs) }))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = getApplication<Application>().getString(R.string.share_failed)
            } finally {
                _preparing.value = false
            }
        }
    }

    /** The same for one recording. */
    fun prepareToSend(recording: Recording, onReady: (List<File>) -> Unit) = prepareToSend(listOf(entryOf(recording)), onReady)

    // --- cutting recordings (soft, for good, into pieces) ---

    private val cutter = LibraryCutter(repository)

    private val _cutting = MutableStateFlow(false)
    val cutting: StateFlow<Boolean> = _cutting.asStateFlow()

    fun cutWaveformCache(recording: Recording) = File(repository.waveformDir, "rec-${recording.id}.detail.bin")

    /** Saves a soft cut: [removed] is skipped while playing. */
    fun setCut(recording: Recording, removed: List<TrimRange>, durationMs: Long) {
        val soft = Cuts.asSoftCut(removed, durationMs)
        viewModelScope.launch {
            repository.updateRecording(recording.id) { it.copy(trimStartMs = soft.trimStartMs, trimEndMs = soft.trimEndMs, cuts = soft.middle) }
            if (loadedId == recording.id) cuts.set(Cuts.normalize(removed, durationMs))
        }
    }

    /** Takes [removed] out of the recording's file for good. */
    fun cutForGood(recording: Recording, removed: List<TrimRange>, durationMs: Long, onDone: () -> Unit) {
        viewModelScope.launch {
            _cutting.value = true
            if (loadedId == recording.id) player.pause()
            try {
                cutter.cutRecording(recording.id, removed, durationMs)
                _message.value = getApplication<Application>().getString(R.string.cut_done, formatTime(Cuts.length(Cuts.normalize(removed, durationMs))))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("Cut", "Cutting recording ${recording.id} failed", e)
                _message.value = getApplication<Application>().getString(R.string.cut_failed)
            } finally {
                _cutting.value = false
                onDone()
            }
        }
    }

    /** New recordings from the pieces between [splits] (see [LibraryCutter.splitRecording]). */
    fun split(recording: Recording, removed: List<TrimRange>, splits: List<Long>, titles: List<String>, deleteOriginal: Boolean, durationMs: Long, onDone: () -> Unit) {
        viewModelScope.launch {
            _cutting.value = true
            if (loadedId == recording.id) player.pause()
            try {
                val made = cutter.splitRecording(recording.id, removed, splits, titles, durationMs, deleteOriginal)
                _message.value = getApplication<Application>().resources.getQuantityString(R.plurals.cut_done_split_recordings, made.size, made.size)
                if (deleteOriginal) closePage(recording.id)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("Cut", "Splitting recording ${recording.id} failed", e)
                _message.value = getApplication<Application>().getString(R.string.cut_failed)
            } finally {
                _cutting.value = false
                onDone()
            }
        }
    }

    fun delete(recording: Recording) {
        closePage(recording.id)
        viewModelScope.launch { repository.deleteRecording(recording.id) }
    }

    /** What was open is no longer there. */
    private fun closePage(id: String) {
        if (loadedId == id) stopPlayback()
        if ((_page.value as? VoicePage.Player)?.entryId == id) _page.value = VoicePage.List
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

    fun setZoom(document: SongDocument, zoom: Float, left: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(zoom = zoom, left = left) } }
    }

    fun consumeMessage() {
        _message.value = null
    }

    override fun onCleared() {
        player.release()
    }
}

/** The name a sent file gets: "Song - Take 1" for a take, "Song - 23 Jun 2026" for a recording. */
fun sendName(entry: VoiceEntry, untitled: String): String {
    val title = entry.title.ifBlank { untitled }
    return entry.take?.let { "$title - ${it.label}" } ?: "$title - ${formatDay(entry.date)}"
}
