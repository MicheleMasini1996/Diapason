package it.michele.diapason.library

import android.content.Context
import android.net.Uri
import it.michele.diapason.audio.mic.PitchTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/**
 * The contents of a package sent to a friend: one zip file with "diapason.json" (this) first,
 * then the audio, takes, documents and note tracks it lists.
 */
@Serializable
data class PackageManifest(
    val format: Int = FORMAT,
    val sender: String = "",
    val createdAt: Long = 0,
    /** One song shared from its page (format 1). */
    val song: PackageSong? = null,
    /** A whole library: all the songs, in the order of the folders below (format 2). */
    val songs: List<PackageSong> = emptyList(),
    val folders: List<PackageFolder> = emptyList(),
    val recordings: List<PackageRecording> = emptyList(),
) {
    /** All the songs, whatever the kind of package. */
    val allSongs: List<PackageSong> get() = listOfNotNull(song) + songs

    /** How many files follow the manifest (for progress). */
    val fileCount: Int
        get() = allSongs.sumOf { s ->
            (if (s.audio != null) 1 else 0) + (if (s.stems != null) 1 else 0) + s.documents.size + s.takes.sumOf { 1 + (if (it.pitch != null) 1 else 0) }
        } + recordings.sumOf { 1 + (if (it.pitch != null) 1 else 0) }

    companion object {
        const val FORMAT = 2
        const val NAME = "diapason.json"
    }
}

/** A folder (setlist) of a shared library: its name and its songs, by position in [PackageManifest.songs]. */
@Serializable
data class PackageFolder(val name: String, val songs: List<Int>)

@Serializable
data class PackageSong(
    val title: String,
    val artist: String = "",
    val date: Long = 0,
    val durationMs: Long = 0,
    /** Fingerprint of the song's audio file: the friend's copy of the same file is recognised. */
    val audioHash: String,
    /** The audio file in the package (null when the base was left out). */
    val audio: String? = null,
    /** The separated voice/base file, if included. */
    val stems: String? = null,
    val voiceScore: SingingScore? = null,
    val notes: String = "",
    val loops: List<SavedLoop> = emptyList(),
    val documents: List<PackageDocument> = emptyList(),
    val takes: List<PackageTake> = emptyList(),
    /** The useful part of the song (talk before or after cut away). */
    val trimStartMs: Long = 0,
    val trimEndMs: Long = 0,
    /** Talk in the middle, skipped (older versions of the app ignore it). */
    val cuts: List<TrimRange> = emptyList(),
)

@Serializable
data class PackageDocument(val name: String, val path: String, val isPdf: Boolean, val hash: String)

@Serializable
data class PackageTake(val take: Take, val path: String, val pitch: String? = null)

@Serializable
data class PackageRecording(val recording: Recording, val path: String, val pitch: String? = null)

/** What the user chose to send with a song. */
data class ShareChoice(
    val takeIds: Set<String>,
    val documents: Boolean,
    val base: Boolean,
    val stems: Boolean,
    val loopsAndNotes: Boolean,
)

/** Which versions of each song go into a library package. */
enum class VersionChoice { ALL, NEWEST, CHOSEN }

/** What the user chose to send of the library: some folders, or [only] some songs. */
data class LibraryChoice(
    /** The folders sent, each with its songs. */
    val folderIds: Set<String>,
    /** Also the songs that are in no folder. */
    val unfiled: Boolean,
    val takes: Boolean,
    /** The recordings of the Voice tab. */
    val recordings: Boolean,
    val stems: Boolean,
    val versions: VersionChoice = VersionChoice.ALL,
    /** With [VersionChoice.CHOSEN]: the versions the user unticked. */
    val leftOut: Set<String> = emptySet(),
    /** Songs picked one by one, whatever their folders (null: the songs are those of the folders). */
    val only: Set<String>? = null,
) {
    /**
     * The songs sent, in library order: the versions of the songs in the chosen folders (a
     * folder shows every version of its songs) and, if wanted, of the songs in no folder, or of
     * the songs picked; all of them, the newest of each song, or the ones ticked, as [versions] says.
     */
    fun songs(library: Library): List<Song> {
        val candidates = candidates(library)
        return when (versions) {
            VersionChoice.ALL -> candidates
            VersionChoice.NEWEST -> {
                val newest = candidates.groupBy { library.groupOf(it) }.values.mapTo(HashSet()) { same -> same.maxBy { it.day }.id }
                candidates.filter { it.id in newest }
            }
            VersionChoice.CHOSEN -> candidates.filter { it.id !in leftOut }
        }
    }

    /** Every version that could be sent (before choosing among versions). */
    fun candidates(library: Library): List<Song> {
        fun groupsOf(ids: Collection<String>) = ids.mapNotNull { library.song(it) }.mapTo(HashSet()) { library.groupOf(it) }
        if (only != null) return groupsOf(only).let { picked -> library.songs.filter { library.groupOf(it) in picked } }
        val chosen = groupsOf(library.folders.filter { it.id in folderIds }.flatMap { it.songIds })
        val filed = groupsOf(library.folders.flatMap { it.songIds })
        return library.songs.filter { val g = library.groupOf(it); g in chosen || (unfiled && g !in filed) }
    }

    companion object {
        fun everything(library: Library, stems: Boolean = false) =
            LibraryChoice(library.folders.map { it.id }.toSet(), unfiled = true, takes = true, recordings = true, stems = stems)
    }
}

/** What an imported package added, for the message shown afterwards. */
data class PackageResult(
    val sender: String,
    /** The song the takes went to (new or existing), if any. */
    val songId: String? = null,
    val songTitle: String = "",
    val newSong: Boolean = false,
    val takes: Int = 0,
    val documents: Int = 0,
    val recordings: Int = 0,
    /** Takes that came without a base the user has: kept as recordings in the Voice tab. */
    val takesAsRecordings: Int = 0,
    /** For a whole library: songs added and folders created or filled. */
    val songs: Int = 0,
    val folders: Int = 0,
)

/**
 * Packages to send songs, takes and recordings to a friend who also has Diapason, and opens the
 * packages received. A song the friend already has (same audio file) gets the new takes and
 * documents; otherwise it arrives as a new song (or, without its base, the takes arrive as
 * recordings).
 */
class SharePackages(context: Context, private val library: LibraryRepository) {

    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val shareDir = File(appContext.cacheDir, "shared")
    private val incomingDir = File(appContext.cacheDir, "incoming")

    // --- sending ---

    /** Builds the package for [song]; returns the zip file, ready for the share sheet. */
    suspend fun exportSong(song: Song, choice: ShareChoice, sender: String): File = withContext(Dispatchers.IO) {
        val files = LinkedHashMap<String, File>()
        val lib = library.library.value
        val documents = if (choice.documents) lib.documentsFor(song) else emptyList()
        // Like the documents, the notes shown with the song may be written on another version of it.
        val packSong = packSong(song.copy(notes = lib.notesOwner(song).notes), choice, documents, "", files)
        write(PackageManifest(sender = sender.trim(), createdAt = System.currentTimeMillis(), song = packSong), files, song.title)
    }

    /**
     * Builds a package with the library, or the part [choice] says: the songs with their audio,
     * documents, loops, notes (and takes), the folders in their order, and the recordings of the
     * Voice tab.
     */
    suspend fun exportLibrary(choice: LibraryChoice, sender: String, title: String): File = withContext(Dispatchers.IO) {
        val lib = library.library.value
        val files = LinkedHashMap<String, File>()
        val chosen = choice.songs(lib)
        val songs = chosen.mapIndexed { i, song ->
            val takeIds = if (choice.takes) song.takes.map { it.id }.toSet() else emptySet()
            val songChoice = ShareChoice(takeIds, documents = true, base = true, stems = choice.stems, loopsAndNotes = true)
            // Each song's own documents: one shared by versions of a song is sent once.
            packSong(song, songChoice, song.documents, "songs/$i/", files)
        }
        val index = chosen.withIndex().associate { (i, s) -> s.id to i }
        // Each place of a folder brings the versions sent of its song.
        val byGroup = chosen.groupBy { lib.groupOf(it) }
        val folders = lib.folders.filter { it.id in choice.folderIds }.map { f ->
            PackageFolder(f.name, f.songIds.mapNotNull { lib.song(it) }.flatMap { byGroup[lib.groupOf(it)].orEmpty() }.mapNotNull { index[it.id] }.distinct())
        }
        val recordings = if (choice.recordings) lib.recordings.mapIndexed { i, r -> packRecording(r, "recordings/$i", files) } else emptyList()
        val manifest = PackageManifest(
            sender = sender.trim(),
            createdAt = System.currentTimeMillis(),
            songs = songs,
            folders = folders,
            recordings = recordings,
        )
        write(manifest, files, title)
    }

    private fun packSong(song: Song, choice: ShareChoice, documents: List<SongDocument>, prefix: String, files: MutableMap<String, File>): PackageSong {
        val audio = library.songFile(song)
        val stems = library.stemsFile(song).takeIf { choice.stems }
        val takes = song.takes.filter { it.id in choice.takeIds }
        return PackageSong(
            title = song.title,
            artist = song.artist,
            date = song.date,
            durationMs = song.durationMs,
            audioHash = sha1(audio),
            audio = if (choice.base) "${prefix}audio/song.${audio.extension}".also { files[it] = audio } else null,
            stems = stems?.let { "${prefix}audio/stems.flac".also { p -> files[p] = it } },
            voiceScore = song.voiceScore.takeIf { stems != null },
            notes = if (choice.loopsAndNotes) song.notes else "",
            loops = if (choice.loopsAndNotes) song.loops else emptyList(),
            documents = documents.mapIndexed { i, d ->
                val file = library.documentFile(d)
                val path = "${prefix}documents/$i.${file.extension}"
                files[path] = file
                PackageDocument(d.name, path, d.isPdf, sha1(file))
            },
            takes = takes.mapIndexed { i, t ->
                val file = library.takeFile(t)
                val path = "${prefix}takes/$i.${file.extension}"
                files[path] = file
                val pitch = PitchTrack.fileFor(file).takeIf { it.exists() }?.let { "${prefix}takes/$i.pitch".also { p -> files[p] = it } }
                PackageTake(t, path, pitch)
            },
            trimStartMs = song.trimStartMs,
            trimEndMs = song.trimEndMs,
            cuts = song.cuts,
        )
    }

    private fun packRecording(recording: Recording, path: String, files: MutableMap<String, File>): PackageRecording {
        val file = library.recordingFile(recording)
        val audioPath = "$path.${file.extension}"
        files[audioPath] = file
        val pitch = PitchTrack.fileFor(file).takeIf { it.exists() }?.let { "$path.pitch".also { p -> files[p] = it } }
        return PackageRecording(recording, audioPath, pitch)
    }

    /** Builds a package with one recording of the Voice tab. */
    suspend fun exportRecording(recording: Recording, sender: String): File = withContext(Dispatchers.IO) {
        val files = LinkedHashMap<String, File>()
        val manifest = PackageManifest(
            sender = sender.trim(),
            createdAt = System.currentTimeMillis(),
            recordings = listOf(packRecording(recording, "recordings/0", files)),
        )
        write(manifest, files, recording.title.ifBlank { "Diapason" })
    }

    private fun write(manifest: PackageManifest, files: Map<String, File>, title: String): File {
        shareDir.mkdirs()
        shareDir.listFiles()?.forEach { it.delete() } // only the latest share is kept
        val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "Diapason" }
        val zip = File(shareDir, "$safe · Diapason.zip")
        ZipOutputStream(zip.outputStream().buffered(256 * 1024)).use { out ->
            out.setLevel(Deflater.BEST_SPEED)
            out.putNextEntry(ZipEntry(PackageManifest.NAME))
            out.write(json.encodeToString(PackageManifest.serializer(), manifest).toByteArray())
            out.closeEntry()
            // Audio is already compressed: store it as it is, which is much faster.
            out.setLevel(Deflater.NO_COMPRESSION)
            for ((path, file) in files) {
                out.putNextEntry(ZipEntry(path))
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
                out.closeEntry()
            }
        }
        return zip
    }

    // --- receiving ---

    /** The manifest of the package at [uri], or null if it is not a Diapason package. */
    suspend fun inspect(uri: Uri): PackageManifest? = withContext(Dispatchers.IO) {
        try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                val zip = ZipInputStream(input.buffered())
                val first = zip.nextEntry ?: return@use null
                if (first.name != PackageManifest.NAME) return@use null
                json.decodeFromString(PackageManifest.serializer(), zip.readBytes().decodeToString())
                    .takeIf { it.format <= PackageManifest.FORMAT }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Adds the contents of the package at [uri] to the library. [onProgress] gets the files
     * unpacked so far and how many there are (a whole library takes a while).
     */
    suspend fun import(uri: Uri, onProgress: (Int, Int) -> Unit = { _, _ -> }): PackageResult = withContext(Dispatchers.IO) {
        val dir = File(incomingDir, LibraryRepository.newId())
        try {
            val manifest = appContext.contentResolver.openInputStream(uri)?.use { extract(it, dir, onProgress) }
                ?: throw IOException("Cannot read the package")
            var result = PackageResult(sender = manifest.sender)
            manifest.song?.let { result = importSong(it, manifest.sender, dir, result) }
            if (manifest.songs.isNotEmpty()) result = importLibrary(manifest, dir, result)
            for (r in manifest.recordings) {
                if (importRecording(r.recording, File(dir, r.path), r.pitch?.let { File(dir, it) }, manifest.sender)) {
                    result = result.copy(recordings = result.recordings + 1)
                }
            }
            result
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Unzips into [dir], refusing names that would escape it. Returns the manifest. */
    private fun extract(input: InputStream, dir: File, onProgress: (Int, Int) -> Unit): PackageManifest {
        dir.mkdirs()
        var manifest: PackageManifest? = null
        val root = dir.canonicalPath + File.separator
        var done = 0
        ZipInputStream(input.buffered(256 * 1024)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name == PackageManifest.NAME) {
                    manifest = json.decodeFromString(PackageManifest.serializer(), zip.readBytes().decodeToString())
                    continue
                }
                manifest?.let { onProgress(done++, it.fileCount) }
                val target = File(dir, entry.name)
                if (!target.canonicalPath.startsWith(root)) throw IOException("Bad entry ${entry.name}")
                target.parentFile?.mkdirs()
                target.outputStream().use { zip.copyTo(it, 256 * 1024) }
            }
        }
        return manifest?.takeIf { it.format <= PackageManifest.FORMAT } ?: throw IOException("Not a Diapason package")
    }

    /** A whole library: every song (those the user has already are recognised), then the folders. */
    private suspend fun importLibrary(manifest: PackageManifest, dir: File, start: PackageResult): PackageResult {
        var result = start
        val ids = ArrayList<String?>()
        var newSongs = 0
        for (pack in manifest.songs) {
            val r = importSong(pack, manifest.sender, dir, PackageResult(sender = manifest.sender))
            ids += r.songId
            if (r.newSong) newSongs++
            result = result.copy(
                takes = result.takes + r.takes,
                documents = result.documents + r.documents,
                takesAsRecordings = result.takesAsRecordings + r.takesAsRecordings,
            )
        }
        var folders = 0
        for (f in manifest.folders) {
            val songIds = f.songs.mapNotNull { ids.getOrNull(it) }
            if (songIds.isEmpty()) continue
            val existing = library.library.value.folders.firstOrNull { it.name.equals(f.name, ignoreCase = true) }
            val folderId = existing?.id ?: library.createFolder(f.name)
            val before = library.library.value.folders.first { it.id == folderId }.songIds
            library.addSongsToFolder(folderId, songIds)
            if (library.library.value.folders.first { it.id == folderId }.songIds != before) folders++
        }
        return result.copy(songs = newSongs, folders = folders)
    }

    private suspend fun importSong(pack: PackageSong, sender: String, dir: File, start: PackageResult): PackageResult {
        var result = start
        var song = findSameAudio(pack)
        if (song == null && pack.audio != null) {
            // A new song (or a new version of one the friend has: same title, other file).
            val audio = File(dir, pack.audio)
            val id = LibraryRepository.newId()
            val target = File(library.audioDir, "$id.${audio.extension}")
            moveFile(audio, target)
            val now = System.currentTimeMillis()
            val created = Song(
                id = id,
                title = pack.title,
                artist = pack.artist,
                fileName = target.name,
                originalName = target.name,
                durationMs = pack.durationMs,
                addedAt = now,
                date = pack.date.takeIf { it > 0 } ?: now,
                trimStartMs = pack.trimStartMs,
                trimEndMs = pack.trimEndMs,
                cuts = pack.cuts,
                trimReviewed = true,
            )
            library.edit { it.copy(songs = it.songs + created) }
            song = created
            result = result.copy(newSong = true)
        }
        if (song == null) {
            // Without the base, takes cannot be heard over it: they become recordings.
            var n = 0
            for (t in pack.takes) {
                val rec = Recording(
                    id = t.take.id,
                    title = pack.title,
                    artist = pack.artist,
                    date = t.take.createdAt,
                    fileName = "",
                    createdAt = t.take.createdAt,
                    durationMs = t.take.durationMs,
                    sharedBy = t.take.sharedBy,
                )
                if (importRecording(rec, File(dir, t.path), t.pitch?.let { File(dir, it) }, sender)) n++
            }
            // Documents go to a song with the same title, if the friend has one.
            val sameTitle = library.library.value.songsTitled(pack.title).firstOrNull()
            val docs = if (sameTitle != null) addDocuments(sameTitle, pack.documents, dir) else 0
            return result.copy(songTitle = pack.title, takesAsRecordings = n, documents = docs, songId = sameTitle?.id)
        }
        val songId = song.id
        // Separated voice/base, if the friend's copy has none yet.
        pack.stems?.let { path ->
            if (library.library.value.song(songId)?.stemsFileName == null) {
                val target = File(library.audioDir, "$songId.stems.flac")
                moveFile(File(dir, path), target)
                library.updateSong(songId) { it.copy(stemsFileName = target.name, voiceScore = pack.voiceScore) }
            }
        }
        // Takes, keeping their ids so a package opened twice adds nothing twice.
        var takes = 0
        for (t in pack.takes) {
            if (library.library.value.song(songId)?.takes?.any { it.id == t.take.id } == true) continue
            val source = File(dir, t.path)
            val target = File(library.takesDir, "${LibraryRepository.newId()}.${source.extension}")
            moveFile(source, target)
            t.pitch?.let { moveFile(File(dir, it), PitchTrack.fileFor(target)) }
            val take = t.take.copy(fileName = target.name, sharedBy = t.take.sharedBy.ifBlank { sender })
            library.updateSong(songId) { it.copy(takes = it.takes + take) }
            takes++
        }
        // The song's own singer tracks (e.g. a band's studio vocals): marked, and the original
        // voice, which holds them all, goes off.
        if (takes > 0) library.updateSong(songId) { it.withSongSingersFound() }
        // Loops not there yet.
        library.updateSong(songId) { s ->
            val newLoops = pack.loops.filter { l -> s.loops.none { abs(it.startMs - l.startMs) < 100 && abs(it.endMs - l.endMs) < 100 } }
            s.copy(loops = s.loops + newLoops.map { it.copy(id = LibraryRepository.newId()) })
        }
        // The friend's notes go below those already shown with the song; a new song keeps its own.
        val notesOf = if (result.newSong) songId else library.library.value.let { lib -> lib.notesOwner(lib.song(songId)!!).id }
        library.updateSong(notesOf) { s ->
            val notes = when {
                pack.notes.isBlank() || s.notes.contains(pack.notes.trim()) -> s.notes
                s.notes.isBlank() -> pack.notes
                else -> s.notes.trimEnd() + "\n\n— " + sender.ifBlank { "?" } + ":\n" + pack.notes.trim()
            }
            s.copy(notes = notes)
        }
        val docs = addDocuments(library.library.value.song(songId)!!, pack.documents, dir)
        return result.copy(songId = songId, songTitle = library.library.value.song(songId)?.title ?: pack.title, takes = takes, documents = docs)
    }

    /** The friend's own copy of the same audio file (same length, same fingerprint), if any. */
    private fun findSameAudio(pack: PackageSong): Song? =
        library.library.value.songs
            .filter { pack.durationMs == 0L || it.durationMs == 0L || abs(it.durationMs - pack.durationMs) < 1_500 }
            .firstOrNull { runCatching { sha1(library.songFile(it)) == pack.audioHash }.getOrDefault(false) }

    /** Adds the documents [song] does not show yet (same content = same document). */
    private suspend fun addDocuments(song: Song, documents: List<PackageDocument>, dir: File): Int {
        val have = library.library.value.documentsFor(song).mapNotNull { runCatching { sha1(library.documentFile(it)) }.getOrNull() }.toMutableSet()
        var added = 0
        for (d in documents) {
            if (d.hash in have) continue
            val source = File(dir, d.path)
            val id = LibraryRepository.newId()
            val target = File(library.documentsDir, "$id.${source.extension}")
            moveFile(source, target)
            val doc = SongDocument(id = id, name = d.name, fileName = target.name, isPdf = d.isPdf, addedAt = System.currentTimeMillis())
            library.updateSong(song.id) { it.copy(documents = it.documents + doc) }
            have += d.hash
            added++
        }
        return added
    }

    private suspend fun importRecording(recording: Recording, source: File, pitch: File?, sender: String): Boolean {
        if (library.library.value.recordings.any { it.id == recording.id } || !source.exists()) return false
        val target = File(library.recordingsDir, "${LibraryRepository.newId()}.${source.extension}")
        moveFile(source, target)
        pitch?.takeIf { it.exists() }?.let { moveFile(it, PitchTrack.fileFor(target)) }
        library.addRecording(
            recording.copy(
                fileName = target.name,
                sizeBytes = target.length(),
                date = recording.date.takeIf { it > 0 } ?: recording.createdAt,
                sharedBy = recording.sharedBy.ifBlank { sender },
            ),
        )
        return true
    }

    private fun moveFile(from: File, to: File) {
        if (!from.renameTo(to)) {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
    }

    companion object {
        fun sha1(file: File): String {
            val digest = MessageDigest.getInstance("SHA-1")
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
