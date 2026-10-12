package it.michele.diapason.ui.library

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.Waveform
import it.michele.diapason.audio.recorder.TakeController
import it.michele.diapason.audio.separation.SeparationManager
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.audio.mic.PitchTrack
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.text.Collator
import java.util.Locale

enum class SortOrder(val label: String) {
    RECENT("Esercitati di recente"),
    ADDED("Aggiunti di recente"),
    TITLE("Titolo"),
}

data class ImportProgress(val done: Int, val total: Int, val failed: Int)

/** Library list + the open song's page. Playback itself lives in [PlayerEngine]. */
class LibraryViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {

    val repository = LibraryRepository.get(app)
    val engine = PlayerEngine.get(app)
    val takes = TakeController.get(app)
    val separation = SeparationManager.get(app)

    val library: StateFlow<Library> = repository.library
    val loaded: StateFlow<Boolean> = repository.loaded

    /** The song whose page is open (null = the list is shown). */
    val openSongId: StateFlow<String?> = saved.getStateFlow(KEY_OPEN, null)
    val folderId: StateFlow<String?> = saved.getStateFlow(KEY_FOLDER, null)
    val sortOrder: StateFlow<SortOrder> = saved.getStateFlow(KEY_SORT, SortOrder.RECENT)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _import = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _import.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val collator = Collator.getInstance(Locale.ITALIAN).apply { strength = Collator.PRIMARY }

    /** Songs shown in the list, after folder, search and sort. */
    val visibleSongs: StateFlow<List<Song>> =
        combine(library, folderId, sortOrder, query) { lib, folder, sort, q ->
            val folderObj = lib.folders.firstOrNull { it.id == folder }
            var songs = if (folderObj != null) folderObj.songIds.mapNotNull { lib.song(it) } else lib.songs
            if (q.isNotBlank()) {
                val needle = q.trim().lowercase()
                songs = songs.filter {
                    it.title.lowercase().contains(needle) || it.artist.lowercase().contains(needle) ||
                        it.notes.lowercase().contains(needle)
                }
            }
            // Inside a folder the user's order is the order (it is a setlist).
            if (folderObj == null) {
                songs = when (sort) {
                    SortOrder.RECENT -> songs.sortedWith(compareByDescending<Song> { it.lastPlayedAt }.thenByDescending { it.addedAt })
                    SortOrder.ADDED -> songs.sortedByDescending { it.addedAt }
                    SortOrder.TITLE -> songs.sortedWith { a, b -> collator.compare(a.title, b.title) }
                }
            }
            songs
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setQuery(q: String) {
        _query.value = q
    }

    fun selectFolder(id: String?) {
        saved[KEY_FOLDER] = id
    }

    fun setSort(order: SortOrder) {
        saved[KEY_SORT] = order
    }

    fun consumeMessage() {
        _message.value = null
    }

    // --- songs ---

    fun openSong(song: Song) {
        engine.open(song)
        saved[KEY_OPEN] = song.id
    }

    fun closeSong() {
        saved[KEY_OPEN] = null
    }

    private var importJob: Job? = null

    /** Copies the chosen files into the library; opens the song when only one was added. */
    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val previous = importJob
        importJob = viewModelScope.launch {
            previous?.join()
            var failed = 0
            var last: Song? = null
            val folder = folderId.value
            uris.forEachIndexed { i, uri ->
                _import.value = ImportProgress(i, uris.size, failed)
                val song = repository.importAudio(uri, folder)
                if (song == null) failed++ else last = song
            }
            _import.value = null
            when {
                failed > 0 -> _message.value =
                    if (failed == uris.size) "Non sono riuscito a leggere il file." else "$failed file non importati."
                uris.size == 1 -> last?.let { openSong(it) }
                else -> _message.value = "${uris.size} brani aggiunti."
            }
        }
    }

    fun editSongInfo(song: Song, title: String, artist: String) {
        viewModelScope.launch {
            repository.updateSong(song.id) { it.copy(title = title, artist = artist) }
            if (engine.state.value.songId == song.id) engine.open(song.copy(title = title, artist = artist))
        }
    }

    fun deleteSong(song: Song) {
        viewModelScope.launch {
            if (engine.state.value.songId == song.id) engine.close()
            if (openSongId.value == song.id) closeSong()
            repository.deleteSong(song.id)
        }
    }

    fun saveNotes(song: Song, notes: String) {
        viewModelScope.launch {
            repository.updateSong(song.id) { it.copy(notes = notes) }
        }
    }

    // --- folders ---

    fun createFolder(name: String, thenAddSong: Song? = null) {
        viewModelScope.launch {
            val id = repository.createFolder(name)
            if (thenAddSong != null) repository.setSongInFolder(id, thenAddSong.id, true) else selectFolder(id)
        }
    }

    fun renameFolder(id: String, name: String) {
        viewModelScope.launch { repository.renameFolder(id, name) }
    }

    fun deleteFolder(id: String) {
        viewModelScope.launch {
            if (folderId.value == id) selectFolder(null)
            repository.deleteFolder(id)
        }
    }

    fun setSongFolders(song: Song, folderIds: Set<String>) {
        viewModelScope.launch {
            library.value.folders.forEach { f -> repository.setSongInFolder(f.id, song.id, f.id in folderIds) }
        }
    }

    fun removeFromFolder(folderId: String, song: Song) {
        viewModelScope.launch {
            repository.setSongInFolder(folderId, song.id, false)
        }
    }

    fun move(folderId: String, song: Song, delta: Int) {
        viewModelScope.launch {
            repository.moveInFolder(folderId, song.id, delta)
        }
    }

    // --- loops ---

    fun saveLoop(song: Song, name: String, range: LoopRange) {
        viewModelScope.launch {
            val loop = SavedLoop(LibraryRepository.newId(), name, range.startMs, range.endMs)
            repository.updateSong(song.id) { s -> s.copy(loops = (s.loops + loop).sortedBy { it.startMs }) }
        }
    }

    fun renameLoop(song: Song, loop: SavedLoop, name: String) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s -> s.copy(loops = s.loops.map { if (it.id == loop.id) it.copy(name = name) else it }) }
        }
    }

    fun deleteLoop(song: Song, loop: SavedLoop) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s -> s.copy(loops = s.loops.filterNot { it.id == loop.id }) }
        }
    }

    // --- takes ---

    fun renameTake(song: Song, takeId: String, name: String) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s -> s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(name = name) else it }) }
        }
    }

    fun adjustTakeSync(song: Song, takeId: String, deltaMs: Long) {
        viewModelScope.launch {
            if (takes.state.value.playingTakeId == takeId) takes.nudgeSync(deltaMs)
            repository.updateSong(song.id) { s ->
                s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(syncOffsetMs = (it.syncOffsetMs + deltaMs).coerceIn(0, 2_000)) else it })
            }
        }
    }

    fun deleteTake(song: Song, takeId: String) {
        viewModelScope.launch {
            if (takes.state.value.playingTakeId == takeId) takes.stopPlayback()
            repository.deleteTake(song.id, takeId)
        }
    }

    // --- voice / base separation ---

    fun startSeparation(song: Song) = separation.start(song)

    fun cancelSeparation() = separation.cancel()

    fun deleteStems(song: Song) {
        viewModelScope.launch {
            repository.deleteStems(song.id)
            engine.refreshStems(song.copy(stemsFileName = null))
        }
    }

    fun stemsSizeBytes(song: Song): Long = repository.stemsFile(song)?.length() ?: 0L

    /** Notes of a take: saved while recording, or analysed once for older takes. */
    suspend fun takeTrack(take: Take): PitchTrack? {
        val audio = repository.takeFile(take)
        return PitchTrack.load(PitchTrack.fileFor(audio)) ?: PitchTrack.analyze(audio)?.also { it.save(PitchTrack.fileFor(audio)) }
    }

    suspend fun waveform(song: Song): FloatArray? =
        Waveform.load(repository.songFile(song), File(repository.waveformDir, "${song.id}.bin"))

    private companion object {
        const val KEY_OPEN = "open_song"
        const val KEY_FOLDER = "folder"
        const val KEY_SORT = "sort"
    }
}
