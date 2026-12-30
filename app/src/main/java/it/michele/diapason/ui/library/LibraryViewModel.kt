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
import it.michele.diapason.audio.recorder.SyncCorrections
import it.michele.diapason.audio.recorder.TakeController
import it.michele.diapason.audio.separation.SeparationManager
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryCutter
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Folder
import it.michele.diapason.library.day
import it.michele.diapason.library.recentFirst
import it.michele.diapason.library.versionIndex
import it.michele.diapason.library.versionsOf
import it.michele.diapason.library.TrimRange
import it.michele.diapason.library.removedParts
import it.michele.diapason.ui.components.OutgoingAudio
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.prepareAudio
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
import it.michele.diapason.library.PackageManifest
import it.michele.diapason.library.PackageResult
import it.michele.diapason.library.ShareChoice
import it.michele.diapason.library.SharePackages
import it.michele.diapason.library.Take
import it.michele.diapason.library.cleanTitle
import it.michele.diapason.library.titleKey
import it.michele.diapason.ui.components.TitleSuggestion
import it.michele.diapason.audio.analysis.SingingCoach
import it.michele.diapason.audio.mic.PitchTrack
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** The parts of a song's page, one at a time above the player. */
enum class SongTab(@StringRes val label: Int) {
    LISTEN(R.string.song_tab_listen),
    VOICES(R.string.song_tab_voices),
    RECORD(R.string.song_tab_record),
    TEXT(R.string.song_tab_text),
}

data class ImportProgress(val done: Int, val total: Int, val failed: Int)

/** A short notice at the bottom of the screen, optionally with a button. */
data class LibraryMessage(
    val text: String,
    val putInFolder: List<String> = emptyList(),
    val undo: (() -> Unit)? = null,
)

/** A package received from a friend, with what it holds. */
data class IncomingPackage(val uri: Uri, val manifest: PackageManifest)

/** One song in the list, with all its versions (files with the same title), newest first. */
data class SongGroup(val key: String, val title: String, val artist: String, val versions: List<Song>)

/** A place in a folder: the song put there ([songId]) and all its versions. */
data class FolderEntry(val songId: String, val group: SongGroup)

/** Library list, folders and the open song's page. Playback itself lives in [PlayerEngine]. */
class LibraryViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {

    val repository = LibraryRepository.get(app)
    val engine = PlayerEngine.get(app)
    val takes = TakeController.get(app)
    val separation = SeparationManager.get(app)
    private val settings = SettingsRepository.get(app)

    val library: StateFlow<Library> = repository.library
    val loaded: StateFlow<Boolean> = repository.loaded

    /** The song whose page is open (null = a list is shown). */
    val openSongId: StateFlow<String?> = saved.getStateFlow(KEY_OPEN, null)
    /** The part of the song's page in view: kept while the user is elsewhere (a PDF, another tab of the app). */
    val songTab: StateFlow<SongTab> = saved.getStateFlow(KEY_SONG_TAB, SongTab.LISTEN)
    /** The take whose card is open on the song's page. */
    val openTakeId: StateFlow<String?> = saved.getStateFlow(KEY_TAKE, null)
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

    private val _justImported = MutableStateFlow<String?>(null)
    /** The last song of an import that just ended, until the list has brought it into view. */
    val justImported: StateFlow<String?> = _justImported.asStateFlow()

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
                SortOrder.RECENT -> songs.recentFirst()
                SortOrder.ADDED -> songs.sortedByDescending { it.addedAt }
                SortOrder.TITLE -> songs.sortedWith { a, b -> collator.compare(a.title, b.title) }
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * The visible songs with the versions of one song (same group, see [Library.groupOf])
     * together, in the order of the list. A group with one song is shown as a plain row.
     */
    val visibleGroups: StateFlow<List<SongGroup>> = combine(visibleSongs, library) { songs, lib ->
        songs.groupBy { lib.groupOf(it) }.map { (key, versions) -> group(lib, key, versions) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun group(lib: Library, key: String, versions: List<Song>): SongGroup {
        val newestFirst = versions.sortedByDescending { it.day }
        return SongGroup(
            key = key,
            title = if (versions.size == 1) versions[0].title else lib.groupTitle(newestFirst),
            artist = versions.firstNotNullOfOrNull { it.artist.ifBlank { null } }.orEmpty(),
            versions = newestFirst,
        )
    }

    /** The places of a folder, each with every version of its song in the library (like the Songs list). */
    fun folderGroups(lib: Library, folder: Folder): List<FolderEntry> =
        folder.songIds.mapNotNull { id ->
            val song = lib.song(id) ?: return@mapNotNull null
            FolderEntry(id, group(lib, lib.groupOf(song), lib.versionsOf(song)))
        }

    /** Groups opened to show their versions (by [SongGroup.key]). */
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    val expanded: StateFlow<Set<String>> = _expanded.asStateFlow()

    fun toggleExpanded(group: SongGroup) {
        _expanded.value = if (group.key in _expanded.value) _expanded.value - group.key else _expanded.value + group.key
    }

    /** All versions of [song] in the library (itself included), newest first. */
    fun versionsOf(lib: Library, song: Song): List<Song> = lib.versionsOf(song)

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

    fun consumeJustImported() {
        _justImported.value = null
    }

    fun consumeMessage() {
        _message.value = null
    }

    // --- selection ---

    fun toggleSelection(song: Song) {
        _selection.value = if (song.id in _selection.value) _selection.value - song.id else _selection.value + song.id
    }

    /** Selects all [songs], or none of them when they all are selected already. */
    fun toggleSelection(songs: List<Song>) {
        val ids = songs.map { it.id }.toSet()
        _selection.value = if (_selection.value.containsAll(ids)) _selection.value - ids else _selection.value + ids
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

    /** Selects these songs (e.g. all of a folder), or none when they all are selected. */
    fun selectAll(songs: List<Song>) {
        val ids = songs.map { it.id }.toSet()
        _selection.value = if (_selection.value.containsAll(ids)) emptySet() else ids
    }

    // --- sending audio files ---

    private val _preparingAudio = MutableStateFlow(false)
    /** Files are being made ready to send (cut where the songs have soft cuts). */
    val preparingAudio: StateFlow<Boolean> = _preparingAudio.asStateFlow()

    /**
     * The audio files of [songs], as they sound in the app (parts skipped by a soft cut are left
     * out), named after the songs, handed to [onReady] for the share sheet.
     */
    fun prepareSongsToSend(songs: List<Song>, onReady: (List<File>) -> Unit) =
        prepareToSend(songs.map { OutgoingAudio(repository.songFile(it), it.title, it.removedParts(), it.durationMs) }, onReady)

    /** The same for a take sung on [song]: "Song - Presa 1". */
    fun prepareTakeToSend(song: Song, take: Take, onReady: (List<File>) -> Unit) =
        prepareToSend(listOf(OutgoingAudio(repository.takeFile(take), "${song.title} - ${take.label}", take.removedParts(), take.durationMs)), onReady)

    private fun prepareToSend(items: List<OutgoingAudio>, onReady: (List<File>) -> Unit) {
        if (items.isEmpty()) return
        viewModelScope.launch {
            _preparingAudio.value = true
            try {
                onReady(prepareAudio(getApplication(), items))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = LibraryMessage(text(R.string.share_failed))
            } finally {
                _preparingAudio.value = false
            }
        }
    }

    // --- songs ---

    /** Opens [song]'s page at its first part. */
    fun openSong(song: Song) {
        setSongTab(SongTab.LISTEN)
        openTake(null)
        showSong(song)
    }

    /** Shows [song]'s page at the part last in view: back from the small player, or another version of the song. */
    fun showSong(song: Song) {
        // One song is loaded at a time: a take being sung over another one ends here, and is kept.
        if (takes.state.value.let { it.isRecording && it.recordingSongId != song.id }) takes.stopRecording()
        engine.open(song)
        saved[KEY_OPEN] = song.id
    }

    /** Opens the page of [song] where its takes are, with the card of [takeId] open. */
    fun openTakeOf(song: Song, takeId: String?) {
        showSong(song)
        setSongTab(SongTab.RECORD)
        openTake(takeId)
    }

    fun setSongTab(tab: SongTab) {
        saved[KEY_SONG_TAB] = tab
    }

    /** Opens the card of a take on the song's page (null: closes it). */
    fun openTake(id: String?) {
        saved[KEY_TAKE] = id
        _takeToShow.value = id
    }

    // Also the one that was open when Android closed the app: the page starts from its top again.
    private val _takeToShow = MutableStateFlow(saved.get<String>(KEY_TAKE))

    /** The take just opened, until its card has been brought into view (among many it may be far down). */
    val takeToShow: StateFlow<String?> = _takeToShow.asStateFlow()

    fun takeShown() {
        _takeToShow.value = null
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

    fun renameDocument(document: SongDocument, name: String) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(name = name) } }
    }

    fun setScrollSpeed(document: SongDocument, speed: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(scrollSpeed = speed) } }
    }

    fun setZoom(document: SongDocument, zoom: Float, left: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(zoom = zoom, left = left) } }
    }

    fun deleteDocument(document: SongDocument) {
        viewModelScope.launch { repository.deleteDocument(document.id) }
    }

    private var importJob: Job? = null

    /** Copies the chosen files into the library; opens the song when only one was added. */
    fun import(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            // Packages from a friend are opened apart (after a confirmation); the rest is audio.
            val audio = ArrayList<Uri>()
            for (uri in uris) {
                val manifest = packages.inspect(uri)
                if (manifest != null) _incomingPackages.value += IncomingPackage(uri, manifest) else audio += uri
            }
            importAudioFiles(audio)
        }
    }

    // --- sharing with a friend ---

    val packages = SharePackages(app, repository)

    /** The name friends see on what the user shares. */
    val shareName: StateFlow<String> = settings.settings.map { it.shareName }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    private val _sharing = MutableStateFlow(false)
    val sharing: StateFlow<Boolean> = _sharing.asStateFlow()

    /** Builds the package of [song] and hands it to [onReady] (to open the share sheet). */
    fun shareSong(song: Song, choice: ShareChoice, name: String, onReady: (File) -> Unit) {
        viewModelScope.launch {
            settings.update { it.copy(shareName = name.trim()) }
            _sharing.value = true
            try {
                onReady(packages.exportSong(song, choice, name))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _message.value = LibraryMessage(text(R.string.share_failed))
            } finally {
                _sharing.value = false
            }
        }
    }

    private val _incomingPackages = MutableStateFlow<List<IncomingPackage>>(emptyList())

    /** Packages received, waiting for the user to add them. */
    val incomingPackages: StateFlow<List<IncomingPackage>> = _incomingPackages.asStateFlow()

    fun dismissPackage(pack: IncomingPackage) {
        _incomingPackages.value -= pack
    }

    fun acceptPackage(pack: IncomingPackage) {
        _incomingPackages.value -= pack
        val previous = importJob
        importJob = viewModelScope.launch {
            previous?.join()
            _import.value = ImportProgress(0, pack.manifest.fileCount.coerceAtLeast(1), 0)
            val result = try {
                packages.import(pack.uri) { done, total -> _import.value = ImportProgress(done, total.coerceAtLeast(1), 0) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            } finally {
                _import.value = null
            }
            _message.value = LibraryMessage(if (result == null) text(R.string.package_failed) else describe(result))
            result?.songId?.let { library.value.song(it) }?.takeIf { result.takes > 0 || result.newSong }?.let(::openSong)
            if (result != null && result.folders > 0) setSection(LibrarySection.FOLDERS)
        }
    }

    private fun describe(r: PackageResult): String {
        if (r.songs > 0 || r.folders > 0) {
            // A whole library.
            val parts = listOfNotNull(
                r.songs.takeIf { it > 0 }?.let { plural(R.plurals.package_songs, it) },
                r.folders.takeIf { it > 0 }?.let { plural(R.plurals.package_folders, it) },
                r.documents.takeIf { it > 0 }?.let { plural(R.plurals.package_documents, it) },
                r.takes.takeIf { it > 0 }?.let { plural(R.plurals.package_takes, it) },
                r.recordings.takeIf { it > 0 }?.let { plural(R.plurals.package_recordings, it) },
            )
            return text(R.string.package_library_added, parts.joinToString(", "))
        }
        val parts = listOfNotNull(
            r.takes.takeIf { it > 0 }?.let { plural(R.plurals.package_takes, it) },
            r.documents.takeIf { it > 0 }?.let { plural(R.plurals.package_documents, it) },
            r.recordings.takeIf { it > 0 }?.let { plural(R.plurals.package_recordings, it) },
            r.takesAsRecordings.takeIf { it > 0 }?.let { plural(R.plurals.package_as_recordings, it) },
        )
        return when {
            r.newSong -> text(R.string.package_added_new, r.songTitle, parts.joinToString(", ").ifEmpty { "✓" })
            parts.isEmpty() -> text(R.string.package_nothing_new)
            r.songId != null -> text(R.string.package_added_song, r.songTitle, parts.joinToString(", "))
            else -> parts.joinToString(", ").replaceFirstChar { it.uppercase() } + "."
        }
    }

    private fun importAudioFiles(uris: List<Uri>) {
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
            _justImported.value = last?.id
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

    fun editSongInfo(song: Song, title: String, artist: String, date: Long) {
        viewModelScope.launch {
            repository.updateSong(song.id) { it.copy(title = title, artist = artist, date = date) }
            if (engine.state.value.songId == song.id) engine.open(song.copy(title = title, artist = artist, date = date))
        }
    }

    /** Titles to offer when renaming a song: the other songs, so versions can be matched. */
    fun titleSuggestions(query: String, exceptId: String, limit: Int = 4): List<TitleSuggestion> {
        val wanted = query.trim().lowercase()
        return library.value.songs.asSequence()
            .filter { it.id != exceptId }
            .map { TitleSuggestion(cleanTitle(it.title), it.artist) }
            .distinctBy { titleKey(it.title) }
            .filter { wanted.isEmpty() || wanted in it.title.lowercase() || wanted in it.artist.lowercase() }
            .filterNot { it.title.lowercase() == wanted }
            .take(limit)
            .toList()
    }

    fun deleteSong(song: Song) {
        viewModelScope.launch {
            if (engine.state.value.songId == song.id) engine.close()
            if (openSongId.value == song.id) closeSong()
            repository.deleteSong(song.id)
        }
    }

    /** Saves the notes written on the page of a song: on [ownerId], see [Library.notesOwner]. */
    fun saveNotes(ownerId: String, notes: String) = repository.updateSongAsync(ownerId) { it.copy(notes = notes) }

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

    /** Puts [song] in these folders and takes it out of the others; a folder holds it through any of its versions. */
    fun setSongFolders(song: Song, folderIds: Set<String>) {
        viewModelScope.launch {
            val lib = library.value
            lib.folders.forEach { f ->
                val place = lib.versionIndex(f, song)
                when {
                    place < 0 && f.id in folderIds -> repository.setSongInFolder(f.id, song.id, true)
                    place >= 0 && f.id !in folderIds -> repository.setSongInFolder(f.id, f.songIds[place], false)
                }
            }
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

    /** Marks a take as one of the song's own singers (or not): see [Take.songSinger]. */
    fun setTakeSinger(song: Song, takeId: String, singer: Boolean) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s -> s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(songSinger = singer) else it }) }
            repository.library.value.song(song.id)?.let(engine::singerChanged)
        }
    }

    fun adjustTakeSync(song: Song, takeId: String, deltaMs: Long) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(syncOffsetMs = (it.syncOffsetMs + deltaMs).coerceIn(Take.MIN_SYNC_OFFSET_MS, Take.MAX_SYNC_OFFSET_MS)) else it })
            }
            val take = repository.library.value.song(song.id)?.takes?.firstOrNull { it.id == takeId } ?: return@launch
            engine.takeChanged(take)
            // The next takes recorded with the same headphones get the same correction.
            val measured = take.measuredSyncMs
            if (measured != null && take.sharedBy.isBlank()) SyncCorrections.set(getApplication<Application>(), take.output, take.syncOffsetMs - measured)
        }
    }

    fun deleteTake(song: Song, takeId: String) {
        viewModelScope.launch {
            if (takes.state.value.playingTakeId == takeId) takes.stopPlayback()
            engine.forgetTake(takeId)
            repository.deleteTake(song.id, takeId)
        }
    }

    // --- voices over the base, cuts and scores ---

    val coach = SingingCoach.get(app)

    /** Turns a voice over the base on or off: the original one ([Song.ORIGINAL_VOICE]) or a take's id. */
    fun setVoiceOn(song: Song, voice: String, on: Boolean) {
        engine.setVoiceOn(song, voice, on)
    }

    /** Keeps [startMs]..[endMs] of a take (0 = from the start / to the end); the score is redone. */
    fun setTakeTrim(song: Song, take: Take, startMs: Long, endMs: Long) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(
                    takes = s.takes.map {
                        if (it.id != take.id) it else it.copy(trimStartMs = startMs, trimEndMs = endMs, trimSuggestion = null, trimReviewed = true, score = null)
                    },
                )
            }
            repository.library.value.song(song.id)?.takes?.firstOrNull { it.id == take.id }?.let(engine::takeChanged)
            coach.refresh(song.id)
        }
    }

    fun dismissTakeTrim(song: Song, take: Take) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(takes = s.takes.map { if (it.id == take.id) it.copy(trimSuggestion = null, trimReviewed = true) else it })
            }
        }
    }

    /** Keeps [startMs]..[endMs] of the song (e.g. without talk); all scores are redone. */
    fun setSongTrim(song: Song, startMs: Long, endMs: Long) {
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(
                    trimStartMs = startMs, trimEndMs = endMs, trimSuggestion = null, trimReviewed = true,
                    voiceScore = null, takes = s.takes.map { it.copy(score = null) },
                )
            }
            engine.setTrim(song, startMs, endMs, song.cuts)
            coach.refresh(song.id)
        }
    }

    // --- the cut page: soft cuts, cuts for good, splitting ---

    private val cutter = LibraryCutter(repository)

    private val _cutting = MutableStateFlow(false)
    /** A cut for good or a split is being written. */
    val cutting: StateFlow<Boolean> = _cutting.asStateFlow()

    /** Where the cut page keeps the detailed waveform of a song or a take. */
    fun cutWaveformCache(song: Song) = File(repository.waveformDir, "${song.id}.detail.bin")
    fun cutWaveformCache(take: Take) = File(repository.waveformDir, "take-${take.id}.detail.bin")

    private fun separating(song: Song) = separation.state.value.let { it.songId == song.id && it.step != null }

    /** Saves a soft cut of the song ([removed] is skipped while playing); all scores are redone. */
    fun setSongCut(song: Song, removed: List<TrimRange>, durationMs: Long) {
        val soft = Cuts.asSoftCut(removed, durationMs)
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(
                    trimStartMs = soft.trimStartMs, trimEndMs = soft.trimEndMs, cuts = soft.middle,
                    trimSuggestion = null, trimReviewed = true,
                    voiceScore = null, takes = s.takes.map { it.copy(score = null) },
                )
            }
            engine.setTrim(song, soft.trimStartMs, soft.trimEndMs, soft.middle)
            coach.refresh(song.id)
        }
    }

    /** Takes [removed] out of the song's file for good (and out of what depends on it). */
    fun cutSongForGood(song: Song, removed: List<TrimRange>, durationMs: Long, onDone: () -> Unit) {
        if (separating(song)) {
            _message.value = LibraryMessage(text(R.string.cut_wait_separation))
            onDone()
            return
        }
        viewModelScope.launch {
            _cutting.value = true
            val wasOpen = engine.state.value.songId == song.id
            takes.stopPlayback()
            if (wasOpen) engine.close()
            try {
                val updated = cutter.cutSong(song.id, removed, durationMs)
                updated.takes.forEach(engine::reloadTake)
                _message.value = LibraryMessage(text(R.string.cut_done, formatTime(Cuts.length(Cuts.normalize(removed, durationMs)))))
                if (wasOpen) engine.open(updated)
                coach.refresh(song.id)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("Cut", "Cutting ${song.id} failed", e)
                _message.value = LibraryMessage(text(R.string.cut_failed))
                if (wasOpen) repository.library.value.song(song.id)?.let(engine::open)
            } finally {
                _cutting.value = false
                onDone()
            }
        }
    }

    /** New songs from the pieces of [song] (see [LibraryCutter.splitSong]); opens the first one. */
    fun splitSong(song: Song, removed: List<TrimRange>, splits: List<Long>, titles: List<String>, deleteOriginal: Boolean, durationMs: Long, onDone: () -> Unit) {
        if (separating(song)) {
            _message.value = LibraryMessage(text(R.string.cut_wait_separation))
            onDone()
            return
        }
        viewModelScope.launch {
            _cutting.value = true
            try {
                if (deleteOriginal && engine.state.value.songId == song.id) engine.close()
                val songs = cutter.splitSong(song.id, removed, splits, titles, durationMs, deleteOriginal)
                _message.value = LibraryMessage(plural(R.plurals.cut_done_split_songs, songs.size))
                if (openSongId.value == song.id) openSong(songs.first())
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("Cut", "Splitting ${song.id} failed", e)
                _message.value = LibraryMessage(text(R.string.cut_failed))
            } finally {
                _cutting.value = false
                onDone()
            }
        }
    }

    /** Saves a soft cut of a take: [removed] is not heard; its score is redone. */
    fun setTakeCut(song: Song, take: Take, removed: List<TrimRange>, durationMs: Long) {
        val soft = Cuts.asSoftCut(removed, durationMs)
        viewModelScope.launch {
            repository.updateSong(song.id) { s ->
                s.copy(
                    takes = s.takes.map {
                        if (it.id != take.id) it else it.copy(
                            trimStartMs = soft.trimStartMs, trimEndMs = soft.trimEndMs, cuts = soft.middle,
                            trimSuggestion = null, trimReviewed = true, score = null,
                        )
                    },
                )
            }
            repository.library.value.song(song.id)?.takes?.firstOrNull { it.id == take.id }?.let(engine::takeChanged)
            coach.refresh(song.id)
        }
    }

    /** Takes [removed] out of a take's file for good (see [LibraryCutter.cutTake]). */
    fun cutTakeForGood(song: Song, take: Take, removed: List<TrimRange>, durationMs: Long, onDone: () -> Unit) {
        viewModelScope.launch {
            _cutting.value = true
            takes.stopPlayback()
            try {
                val updated = cutter.cutTake(song.id, take.id, removed, durationMs)
                engine.reloadTake(updated)
                _message.value = LibraryMessage(text(R.string.cut_done, formatTime(Cuts.length(Cuts.normalize(removed, durationMs)))))
                coach.refresh(song.id)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w("Cut", "Cutting take ${take.id} failed", e)
                _message.value = LibraryMessage(text(R.string.cut_failed))
            } finally {
                _cutting.value = false
                onDone()
            }
        }
    }

    fun dismissSongTrim(song: Song) {
        viewModelScope.launch { repository.updateSong(song.id) { it.copy(trimSuggestion = null, trimReviewed = true) } }
    }

    // --- voice / base separation ---

    fun startSeparation(song: Song) = separation.start(song)

    fun cancelSeparation() = separation.cancel()

    fun deleteStems(song: Song) {
        repository.stemsFile(song)?.let { voiceNotes.remove(it.path) }
        viewModelScope.launch {
            repository.deleteStems(song.id)
            engine.refreshStems(song.copy(stemsFileName = null))
        }
    }

    /** Notes of the separated voice, by stems file; computed once, then read from disk. */
    private val voiceNotes = HashMap<String, Deferred<PitchTrack?>>()

    /**
     * The notes sung in the separated voice (channels 2 and 3 of the stems file). The first time
     * they are analysed (a few seconds per minute of music) and saved next to the file.
     */
    suspend fun voiceNotes(song: Song): PitchTrack? {
        val stems = repository.stemsFile(song) ?: return null
        val job = voiceNotes.getOrPut(stems.path) {
            viewModelScope.async {
                val saved = PitchTrack.fileFor(stems)
                PitchTrack.load(saved) ?: PitchTrack.analyze(stems, only = 2..3)?.also {
                    withContext(Dispatchers.IO) { it.save(saved) }
                }
            }
        }
        return job.await()
    }

    fun setShowVoiceNotes(show: Boolean) {
        viewModelScope.launch { settings.update { it.copy(showVoiceNotes = show) } }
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
        const val KEY_SONG_TAB = "song_tab"
        const val KEY_TAKE = "open_take"
        const val KEY_DOCUMENT = "open_document"
        const val KEY_FOLDER = "folder"
        const val KEY_SORT = "sort"
        const val KEY_SECTION = "section"
    }
}
