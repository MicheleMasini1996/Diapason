package it.michele.diapason.ui.library

import android.app.Application
import android.net.Uri
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import it.michele.diapason.R
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.Waveform
import it.michele.diapason.audio.recorder.TakeController
import it.michele.diapason.audio.separation.SeparationManager
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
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

enum class SortOrder(@StringRes val label: Int) {
    RECENT(R.string.library_sort_recent),
    TITLE(R.string.library_sort_title),
    ADDED(R.string.library_sort_added),
}

/** Quick filters of the song list. */
enum class SongFilter(@StringRes val label: Int) {
    LOOPS(R.string.library_filter_loops),
    TAKES(R.string.library_filter_takes),
    STEMS(R.string.library_filter_stems),
}

enum class LibrarySection { SONGS, FOLDERS }

data class ImportProgress(val done: Int, val total: Int, val failed: Int)

/** A short notice at the bottom of the screen, optionally with a button. */
data class LibraryMessage(
    val text: String,
    val putInFolder: List<String> = emptyList(),
    val undo: (() -> Unit)? = null,
)

/** Library list, folders and the open song's page. Playback itself lives in [PlayerEngine]. */
class LibraryViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {

    val repository = LibraryRepository.get(app)
    val engine = PlayerEngine.get(app)
    val takes = TakeController.get(app)
    val separation = SeparationManager.get(app)

    val library: StateFlow<Library> = repository.library
    val loaded: StateFlow<Boolean> = repository.loaded

    /** The song whose page is open (null = a list is shown). */
    val openSongId: StateFlow<String?> = saved.getStateFlow(KEY_OPEN, null)
    /** The folder whose page is open. */
    val folderId: StateFlow<String?> = saved.getStateFlow(KEY_FOLDER, null)
    val section: StateFlow<LibrarySection> = saved.getStateFlow(KEY_SECTION, LibrarySection.SONGS)
    val sortOrder: StateFlow<SortOrder> = saved.getStateFlow(KEY_SORT, SortOrder.RECENT)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _filters = MutableStateFlow<Set<SongFilter>>(emptySet())
    val filters: StateFlow<Set<SongFilter>> = _filters.asStateFlow()

    /** Songs selected with a long press (bulk actions). */
    private val _selection = MutableStateFlow<Set<String>>(emptySet())
    val selection: StateFlow<Set<String>> = _selection.asStateFlow()

    private val _import = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _import.asStateFlow()

    private val _message = MutableStateFlow<LibraryMessage?>(null)
    val message: StateFlow<LibraryMessage?> = _message.asStateFlow()

    private val collator = Collator.getInstance(Locale.getDefault()).apply { strength = Collator.PRIMARY }

    /** Texts of the messages, in the app's language. */
    private fun text(@StringRes id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun plural(@PluralsRes id: Int, count: Int): String =
        getApplication<Application>().resources.getQuantityString(id, count, count)

    /** All songs after search, filters and sort. */
    val visibleSongs: StateFlow<List<Song>> =
        combine(library, sortOrder, query, filters) { lib, sort, q, f ->
            var songs = lib.songs
            if (q.isNotBlank()) {
                val needle = q.trim().lowercase()
                songs = songs.filter {
                    it.title.lowercase().contains(needle) || it.artist.lowercase().contains(needle) ||
                        it.notes.lowercase().contains(needle)
                }
            }
            if (SongFilter.LOOPS in f) songs = songs.filter { it.loops.isNotEmpty() }
            if (SongFilter.TAKES in f) songs = songs.filter { it.takes.isNotEmpty() }
            if (SongFilter.STEMS in f) songs = songs.filter { it.stemsFileName != null }
            when (sort) {
                SortOrder.RECENT -> songs.sortedWith(compareByDescending<Song> { it.lastPlayedAt }.thenByDescending { it.addedAt })
                SortOrder.ADDED -> songs.sortedByDescending { it.addedAt }
                SortOrder.TITLE -> songs.sortedWith { a, b -> collator.compare(a.title, b.title) }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setQuery(q: String) {
        _query.value = q
    }

    fun toggleFilter(filter: SongFilter) {
        _filters.value = if (filter in _filters.value) _filters.value - filter else _filters.value + filter
    }

    fun setSection(value: LibrarySection) {
        saved[KEY_SECTION] = value
        clearSelection()
    }

    fun openFolder(id: String?) {
        saved[KEY_FOLDER] = id
        clearSelection()
    }

    fun setSort(order: SortOrder) {
        saved[KEY_SORT] = order
    }

    fun consumeMessage() {
        _message.value = null
    }

    // --- selection ---

    fun toggleSelection(song: Song) {
        _selection.value = if (song.id in _selection.value) _selection.value - song.id else _selection.value + song.id
    }

    fun clearSelection() {
        _selection.value = emptySet()
    }

    fun deleteSelection() {
        val ids = _selection.value
        clearSelection()
        viewModelScope.launch {
            if (engine.state.value.songId in ids) engine.close()
            ids.forEach { repository.deleteSong(it) }
            _message.value = LibraryMessage(plural(R.plurals.library_songs_deleted, ids.size))
        }
    }

    /** Adds [songIds] to the chosen folders (from the selection or after an import). */
    fun addToFolders(songIds: Collection<String>, folderIds: Set<String>) {
        viewModelScope.launch {
            folderIds.forEach { repository.addSongsToFolder(it, songIds) }
            if (folderIds.isNotEmpty()) _message.value = LibraryMessage(text(R.string.library_msg_added_to_folder))
        }
        clearSelection()
    }

    fun setFolderOrder(folderId: String, songIds: List<String>) {
        viewModelScope.launch { repository.setFolderOrder(folderId, songIds) }
    }

    // --- songs ---

    fun openSong(song: Song) {
        engine.open(song)
        saved[KEY_OPEN] = song.id
    }

    fun closeSong() {
        saved[KEY_OPEN] = null
        saved[KEY_DOCUMENT] = null
    }

    // --- lyrics and chords (PDFs, photos) ---

    /** The document shown full screen, or null. */
    val openDocumentId: StateFlow<String?> = saved.getStateFlow(KEY_DOCUMENT, null)

    fun openDocument(document: SongDocument?) {
        saved[KEY_DOCUMENT] = document?.id
    }

    fun addDocuments(song: Song, uris: List<Uri>) {
        viewModelScope.launch {
            val failed = uris.count { repository.addDocument(song.id, it) == null }
            if (failed > 0) _message.value = LibraryMessage(text(R.string.docs_import_failed))
        }
    }

    /** A PDF shared from another app, attached to the song the user picked. */
    fun attachDocument(song: Song, uri: Uri) {
        viewModelScope.launch {
            _message.value = LibraryMessage(
                if (repository.addDocument(song.id, uri) != null) text(R.string.docs_attached, song.title) else text(R.string.docs_import_failed),
            )
        }
    }

    fun renameDocument(song: Song, document: SongDocument, name: String) {
        viewModelScope.launch { repository.updateDocument(song.id, document.id) { it.copy(name = name) } }
    }

    fun setScrollSpeed(song: Song, document: SongDocument, speed: Float) {
        viewModelScope.launch { repository.updateDocument(song.id, document.id) { it.copy(scrollSpeed = speed) } }
    }

    fun deleteDocument(song: Song, document: SongDocument) {
        viewModelScope.launch { repository.deleteDocument(song.id, document.id) }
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
            val added = ArrayList<String>()
            val folder = folderId.value
            uris.forEachIndexed { i, uri ->
                _import.value = ImportProgress(i, uris.size, failed)
                val song = repository.importAudio(uri, folder)
                if (song == null) failed++ else {
                    last = song
                    added.add(song.id)
                }
            }
            _import.value = null
            when {
                failed > 0 -> _message.value = LibraryMessage(
                    if (failed == uris.size) text(R.string.library_msg_read_failed) else plural(R.plurals.library_files_not_imported, failed),
                )
                uris.size == 1 && folder == null -> last?.let { openSong(it) }
                folder != null -> _message.value = LibraryMessage(plural(R.plurals.library_songs_added_to_folder, added.size))
                else -> _message.value = LibraryMessage(plural(R.plurals.library_songs_added, added.size), putInFolder = added)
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
            if (thenAddSong != null) repository.setSongInFolder(id, thenAddSong.id, true) else openFolder(id)
        }
    }

    /** New folder that already contains [songIds] (from a selection or an import). */
    fun createFolderWith(name: String, songIds: List<String>) {
        viewModelScope.launch {
            val id = repository.createFolder(name)
            repository.addSongsToFolder(id, songIds)
            _message.value = LibraryMessage(text(R.string.library_msg_folder_created, name.trim()))
        }
        clearSelection()
    }

    fun renameFolder(id: String, name: String) {
        viewModelScope.launch { repository.renameFolder(id, name) }
    }

    fun deleteFolder(id: String) {
        viewModelScope.launch {
            if (folderId.value == id) openFolder(null)
            repository.deleteFolder(id)
        }
    }

    fun setSongFolders(song: Song, folderIds: Set<String>) {
        viewModelScope.launch {
            library.value.folders.forEach { f -> repository.setSongInFolder(f.id, song.id, f.id in folderIds) }
        }
    }

    fun removeFromFolder(folderId: String, song: Song) {
        val folder = library.value.folders.firstOrNull { it.id == folderId } ?: return
        val before = folder.songIds
        viewModelScope.launch {
            repository.setSongInFolder(folderId, song.id, false)
            _message.value = LibraryMessage(
                text(R.string.library_msg_removed_from_folder, song.title, folder.name),
                undo = { viewModelScope.launch { repository.restoreFolder(folderId, before) } },
            )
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
        const val KEY_DOCUMENT = "open_document"
        const val KEY_FOLDER = "folder"
        const val KEY_SORT = "sort"
        const val KEY_SECTION = "section"
    }
}
