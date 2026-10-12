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
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryRepository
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

    /**
     * The visible songs with the versions of one song (same title, see [titleKey]) together, in
     * the order of the list. A group with one song is shown as a plain row.
     */
    val visibleGroups: StateFlow<List<SongGroup>> = visibleSongs
        .map { songs ->
            songs.groupBy { titleKey(it.title).ifEmpty { it.id } }.map { (key, versions) ->
                val newestFirst = versions.sortedByDescending { it.date }
                SongGroup(
                    key = key,
                    title = if (versions.size == 1) versions[0].title else cleanTitle(newestFirst[0].title),
                    artist = versions.firstNotNullOfOrNull { it.artist.ifBlank { null } }.orEmpty(),
                    versions = newestFirst,
                )
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Groups opened to show their versions (by [SongGroup.key]). */
    private val _expanded = MutableStateFlow<Set<String>>(emptySet())
    val expanded: StateFlow<Set<String>> = _expanded.asStateFlow()

    fun toggleExpanded(group: SongGroup) {
        _expanded.value = if (group.key in _expanded.value) _expanded.value - group.key else _expanded.value + group.key
    }

    /** All versions of [song] in the library (itself included), newest first. */
    fun versionsOf(lib: Library, song: Song): List<Song> =
        lib.songsTitled(song.title).ifEmpty { listOf(song) }.sortedByDescending { it.date }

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

    fun renameDocument(document: SongDocument, name: String) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(name = name) } }
    }

    fun setScrollSpeed(document: SongDocument, speed: Float) {
        viewModelScope.launch { repository.updateDocument(document.id) { it.copy(scrollSpeed = speed) } }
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
            repository.updateSong(song.id) { s ->
                s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(syncOffsetMs = (it.syncOffsetMs + deltaMs).coerceIn(0, Take.MAX_SYNC_OFFSET_MS)) else it })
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

    /** Hears [take] over the base instead of the original voice (null = original / none). */
    fun selectVoice(song: Song, take: Take?) = engine.selectVoice(song, take)

    /** Waveform of a take, for cutting it. */
    suspend fun takeWaveform(take: Take): FloatArray? =
        Waveform.load(repository.takeFile(take), File(repository.waveformDir, "take-${take.id}.bin"))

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
            engine.setTrim(song, startMs, endMs)
            coach.refresh(song.id)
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
        const val KEY_DOCUMENT = "open_document"
        const val KEY_FOLDER = "folder"
        const val KEY_SORT = "sort"
        const val KEY_SECTION = "section"
    }
}
