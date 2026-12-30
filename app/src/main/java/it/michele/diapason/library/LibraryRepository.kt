package it.michele.diapason.library

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.webkit.MimeTypeMap
import it.michele.diapason.R
import it.michele.diapason.audio.mic.PitchTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Stores the library: a JSON index plus private copies of the audio files and recordings.
 *
 * Layout inside the app's private storage:
 *   library/library.json   the index (songs, folders, loops, takes)
 *   library/audio/         imported songs
 *   library/takes/         the user's recordings over songs
 *   library/recordings/    free recordings from the recorder screen
 *   library/documents/     PDFs and pictures attached to songs (lyrics, chords)
 *   library/waveforms/     cached waveform pictures of songs
 */
class LibraryRepository private constructor(context: Context, rootDir: File? = null) {

    private val appContext = context.applicationContext
    private val root = rootDir ?: File(appContext.filesDir, "library")
    val audioDir = File(root, "audio")
    val takesDir = File(root, "takes")
    val waveformDir = File(root, "waveforms")
    val recordingsDir = File(root, "recordings")
    val documentsDir = File(root, "documents")
    /** Key of each song, worked out once (see SingingCoach). */
    val analysisDir = File(root, "analysis")
    private val indexFile = File(root, "library.json")

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _library = MutableStateFlow(Library())
    val library: StateFlow<Library> = _library.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    init {
        listOf(audioDir, takesDir, waveformDir, recordingsDir, documentsDir, analysisDir).forEach { it.mkdirs() }
        scope.launch {
            mutex.withLock {
                _library.value = readIndex()
                _loaded.value = true
            }
            fillVersionDates()
        }
    }

    /** Songs imported before versions had a date get one, once. */
    private suspend fun fillVersionDates() {
        val missing = _library.value.songs.filter { it.date == 0L }
        if (missing.isEmpty()) return
        val dates = missing.associate { song ->
            song.id to versionDate(listOf(song.originalName, song.title), readTags(songFile(song)).recordedAt, song.addedAt)
        }
        edit { lib ->
            lib.copy(songs = lib.songs.map { s -> dates[s.id]?.takeIf { s.date == 0L }?.let { s.copy(date = it) } ?: s })
        }
    }

    fun songFile(song: Song) = File(audioDir, song.fileName)
    fun takeFile(take: Take) = File(takesDir, take.fileName)
    fun recordingFile(recording: Recording) = File(recordingsDir, recording.fileName)
    fun documentFile(document: SongDocument) = File(documentsDir, document.fileName)

    /**
     * Applies [transform] to the library and saves it. All changes go through here; versions of
     * a song that end up in the same folder become one entry (see [withMergedFolders]).
     */
    suspend fun edit(transform: (Library) -> Library) {
        mutex.withLock {
            val updated = transform(_library.value).withMergedFolders()
            if (updated == _library.value) return
            _library.value = updated
            withContext(Dispatchers.IO) { writeIndex(updated) }
        }
    }

    suspend fun updateSong(id: String, transform: (Song) -> Song) = edit { lib ->
        lib.copy(songs = lib.songs.map { if (it.id == id) transform(it) else it })
    }

    /** Fire-and-forget variant, for callers without a coroutine (e.g. player callbacks). */
    fun updateSongAsync(id: String, transform: (Song) -> Song) {
        scope.launch { updateSong(id, transform) }
    }

    /**
     * Copies the audio at [uri] into the library and returns the new song, or null if the file
     * could not be read. Title, artist and duration come from the file tags when present.
     */
    suspend fun importAudio(uri: Uri, folderId: String? = null): Song? = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: appContext.getString(R.string.song_untitled)
        val extension = displayName.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 }
            ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(resolver.getType(uri))
            ?: "audio"
        val id = UUID.randomUUID().toString()
        val target = File(audioDir, "$id.$extension")
        try {
            resolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { input.copyTo(it, bufferSize = 256 * 1024) }
            } ?: return@withContext null
        } catch (e: Exception) {
            Log.w(TAG, "Import failed for $uri", e)
            target.delete()
            return@withContext null
        }

        val tags = readTags(target)
        val now = System.currentTimeMillis()
        val song = Song(
            id = id,
            title = tags.title ?: displayName.substringBeforeLast('.').ifBlank { displayName },
            artist = tags.artist.orEmpty(),
            fileName = target.name,
            originalName = displayName,
            durationMs = tags.durationMs,
            addedAt = now,
            date = versionDate(listOf(displayName), tags.recordedAt, now),
        )
        edit { lib ->
            val withSong = lib.copy(songs = lib.songs + song)
            if (folderId == null) withSong else withSong.copy(folders = withSong.folders.map { if (it.id == folderId) withSong.addedTo(it, id) else it })
        }
        song
    }

    suspend fun deleteSong(id: String) {
        val song = _library.value.song(id) ?: return
        // Another version of the song (same title) keeps the lyrics and chords, and the notes if it
        // has none of its own.
        val heir = _library.value.songsTitled(song.title).firstOrNull { it.id != id }
        // In folders, the newest other version takes its place: the song stays in the setlist.
        val replacement = _library.value.replacementFor(song)
        edit { lib ->
            lib.copy(
                songs = lib.songs.filterNot { it.id == id }.map {
                    if (it.id == heir?.id) it.copy(documents = it.documents + song.documents, notes = it.notes.ifBlank { song.notes }) else it
                },
                folders = lib.folders.map { f ->
                    when {
                        id !in f.songIds -> f
                        replacement != null && replacement.id !in f.songIds -> f.copy(songIds = f.songIds.map { if (it == id) replacement.id else it })
                        else -> f.copy(songIds = f.songIds - id)
                    }
                },
            )
        }
        withContext(Dispatchers.IO) {
            songFile(song).delete()
            song.stemsFileName?.let {
                File(audioDir, it).delete()
                PitchTrack.fileFor(File(audioDir, it)).delete()
            }
            File(waveformDir, "${song.id}.bin").delete()
            File(analysisDir, "${song.id}.key.json").delete()
            if (heir == null) song.documents.forEach { documentFile(it).delete() }
            song.takes.forEach {
                takeFile(it).delete()
                PitchTrack.fileFor(takeFile(it)).delete()
                File(waveformDir, "take-${it.id}.bin").delete()
            }
        }
    }

    fun stemsFile(song: Song): File? = song.stemsFileName?.let { File(audioDir, it) }?.takeIf { it.exists() }

    /** Deletes the separated voice/base file to free space; the song itself stays. */
    suspend fun deleteStems(songId: String) {
        val file = _library.value.song(songId)?.let(::stemsFile)
        updateSong(songId) { it.copy(stemsFileName = null, voiceScore = null) }
        withContext(Dispatchers.IO) {
            file?.delete()
            file?.let { PitchTrack.fileFor(it).delete() }
        }
    }

    suspend fun deleteTake(songId: String, takeId: String) {
        val take = _library.value.song(songId)?.takes?.firstOrNull { it.id == takeId } ?: return
        updateSong(songId) { s ->
            s.copy(takes = s.takes.filterNot { it.id == takeId }, voices = s.voices - takeId, voiceBalance = s.voiceBalance - takeId)
        }
        withContext(Dispatchers.IO) {
            takeFile(take).delete()
            PitchTrack.fileFor(takeFile(take)).delete()
            File(waveformDir, "take-${take.id}.bin").delete()
        }
    }

    // --- documents (lyrics, chords) ---

    /** Copies a PDF or picture into the library and attaches it to the song. Null if unreadable. */
    suspend fun addDocument(songId: String, uri: Uri): SongDocument? = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        val mime = resolver.getType(uri).orEmpty()
        val displayName = queryDisplayName(uri) ?: uri.lastPathSegment ?: "document"
        val isPdf = mime == "application/pdf" || displayName.endsWith(".pdf", ignoreCase = true)
        if (!isPdf && !mime.startsWith("image/")) return@withContext null
        val extension = if (isPdf) "pdf" else MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
        val id = UUID.randomUUID().toString()
        val target = File(documentsDir, "$id.$extension")
        try {
            resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } } ?: return@withContext null
        } catch (e: Exception) {
            Log.w(TAG, "Cannot import document $uri", e)
            target.delete()
            return@withContext null
        }
        val document = SongDocument(
            id = id,
            name = displayName.substringBeforeLast('.').ifBlank { displayName },
            fileName = target.name,
            isPdf = isPdf,
            addedAt = System.currentTimeMillis(),
        )
        updateSong(songId) { it.copy(documents = it.documents + document) }
        document
    }

    // A document is stored on the song it was added to; songs with the same title only show it.
    // So changes go to that song, whichever version of the song the user is looking at.

    suspend fun updateDocument(documentId: String, transform: (SongDocument) -> SongDocument) {
        val owner = _library.value.ownerOf(documentId) ?: return
        updateSong(owner.id) { s -> s.copy(documents = s.documents.map { if (it.id == documentId) transform(it) else it }) }
    }

    suspend fun deleteDocument(documentId: String) {
        val owner = _library.value.ownerOf(documentId) ?: return
        val document = owner.documents.first { it.id == documentId }
        updateSong(owner.id) { s -> s.copy(documents = s.documents.filterNot { it.id == documentId }) }
        withContext(Dispatchers.IO) { documentFile(document).delete() }
    }

    // --- free recordings ---

    suspend fun addRecording(recording: Recording) = edit { it.copy(recordings = it.recordings + recording) }

    suspend fun updateRecording(id: String, transform: (Recording) -> Recording) = edit { lib ->
        lib.copy(recordings = lib.recordings.map { if (it.id == id) transform(it) else it })
    }

    suspend fun deleteRecording(id: String) {
        val recording = _library.value.recordings.firstOrNull { it.id == id } ?: return
        edit { lib -> lib.copy(recordings = lib.recordings.filterNot { it.id == id }) }
        withContext(Dispatchers.IO) {
            recordingFile(recording).delete()
            PitchTrack.fileFor(recordingFile(recording)).delete()
            File(analysisDir, "rec-${recording.id}.tuning.json").delete()
        }
    }

    /** Copies a recording into the library as a song, to practise on it (speed, loops…). */
    suspend fun recordingToSong(recording: Recording): Song = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val ext = recording.fileName.substringAfterLast('.', "flac")
        val target = File(audioDir, "$id.$ext")
        recordingFile(recording).copyTo(target, overwrite = true)
        val song = Song(
            id = id,
            title = recording.title.ifBlank { appContext.getString(R.string.recordings_untitled) },
            artist = recording.artist,
            fileName = target.name,
            originalName = recording.fileName,
            durationMs = recording.durationMs,
            addedAt = System.currentTimeMillis(),
            date = recording.date,
        )
        edit { it.copy(songs = it.songs + song) }
        song
    }

    // --- folders ---

    suspend fun createFolder(name: String): String {
        val id = UUID.randomUUID().toString()
        edit { it.copy(folders = it.folders + Folder(id, name.trim())) }
        return id
    }

    suspend fun renameFolder(id: String, name: String) = editFolder(id) { it.copy(name = name.trim()) }

    suspend fun deleteFolder(id: String) = edit { lib -> lib.copy(folders = lib.folders.filterNot { it.id == id }) }

    /** Puts a song in a folder (in place of another version of it) or takes it out. */
    suspend fun setSongInFolder(folderId: String, songId: String, inFolder: Boolean) = edit { lib ->
        lib.copy(
            folders = lib.folders.map { f ->
                when {
                    f.id != folderId -> f
                    inFolder -> lib.addedTo(f, songId)
                    else -> f.copy(songIds = f.songIds - songId)
                }
            },
        )
    }

    /**
     * Adds several songs at the end of a folder. Songs already in it keep their place; a new
     * version of a song in it takes the place of the old one.
     */
    suspend fun addSongsToFolder(folderId: String, songIds: Collection<String>) = edit { lib ->
        lib.copy(folders = lib.folders.map { f -> if (f.id == folderId) songIds.fold(f) { acc, id -> lib.addedTo(acc, id) } else f })
    }

    /** Puts back an earlier list of songs (undo of a removal). */
    suspend fun restoreFolder(folderId: String, songIds: List<String>) = editFolder(folderId) { it.copy(songIds = songIds) }

    /** Saves a new order for a folder (after the user dragged songs around). */
    suspend fun setFolderOrder(folderId: String, songIds: List<String>) = editFolder(folderId) { f ->
        if (songIds.toSet() == f.songIds.toSet()) f.copy(songIds = songIds) else f
    }

    private suspend fun editFolder(id: String, transform: (Folder) -> Folder) = edit { lib ->
        lib.copy(folders = lib.folders.map { if (it.id == id) transform(it) else it })
    }

    // --- storage ---

    private fun readIndex(): Library = try {
        if (indexFile.exists()) json.decodeFromString(Library.serializer(), indexFile.readText()).migrated().withMergedFolders() else Library().migrated()
    } catch (e: Exception) {
        // Never lose the user's data silently: keep the unreadable file aside.
        Log.e(TAG, "Library index unreadable, keeping a backup", e)
        indexFile.copyTo(File(root, "library.broken.${System.currentTimeMillis()}.json"), overwrite = true)
        Library()
    }

    private fun writeIndex(library: Library) {
        // Write to a temporary file first, so a crash mid-write cannot corrupt the index.
        val tmp = File(root, "library.json.tmp")
        tmp.writeText(json.encodeToString(Library.serializer(), library))
        if (!tmp.renameTo(indexFile)) {
            indexFile.delete()
            tmp.renameTo(indexFile)
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: uri.takeIf { it.scheme == "file" }?.lastPathSegment

    private class Tags(val title: String?, val artist: String?, val durationMs: Long, val recordedAt: Long? = null)

    private fun readTags(file: File): Tags {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            Tags(
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() },
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() },
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
                recordedAt = dateInTag(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)),
            )
        } catch (e: Exception) {
            // Formats Android cannot read (e.g. APE, WMA) still play through FFmpeg.
            Tags(null, null, 0)
        } finally {
            retriever.release()
        }
    }

    companion object {
        private const val TAG = "Library"

        @Volatile private var instance: LibraryRepository? = null

        fun get(context: Context): LibraryRepository =
            instance ?: synchronized(this) {
                instance ?: LibraryRepository(context).also { instance = it }
            }

        fun newId(): String = UUID.randomUUID().toString()

        /** A separate library in [dir], for tests (never the user's own). */
        @androidx.annotation.VisibleForTesting
        fun forTests(context: Context, dir: File): LibraryRepository = LibraryRepository(context, dir)
    }
}
