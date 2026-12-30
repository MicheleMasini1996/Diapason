package it.michele.diapason.library

import it.michele.diapason.audio.edit.AudioCutter
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.player.LoopRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToLong

/**
 * Cuts for good and splits: the removed parts are taken out of the files, and everything that
 * points at a time in them follows (loops, takes over the song, saved notes, last position).
 * New files are written first; the library changes only when they are all ready, and the old
 * files are deleted last, so a failure leaves everything as it was.
 */
class LibraryCutter(private val library: LibraryRepository) {

    /** Takes [removed] out of a song of [durationMs]: its file, its separated file, loops and takes. */
    suspend fun cutSong(songId: String, removed: List<TrimRange>, durationMs: Long): Song = withContext(Dispatchers.IO) {
        val song = library.library.value.song(songId) ?: throw IOException("Song not found")
        val parts = Cuts.normalize(removed, durationMs)
        val kept = Cuts.kept(parts, durationMs)
        if (kept.isEmpty()) throw IOException("Nothing left")
        val stamp = System.currentTimeMillis()
        val created = ArrayList<File>()
        val newTakes: Map<String, Take>
        val audio: File
        val stems: File?
        try {
            audio = AudioCutter.cut(library.songFile(song), kept, File(library.audioDir, "${song.id}-$stamp")).also { created += it }
            stems = library.stemsFile(song)?.let { old ->
                AudioCutter.cut(old, kept, File(library.audioDir, "${song.id}-$stamp.stems")).also { new ->
                    created += new
                    cutPitch(old, new, kept)
                }
            }
            // Takes sung over the song are cut at the same moments, so they stay in time.
            newTakes = song.takes.filter { it.withBase }.associate { it.id to takeAlongSong(it, parts, stamp, created) }
        } catch (e: Throwable) {
            created.forEach { it.delete(); PitchTrack.fileFor(it).delete() }
            throw e
        }
        library.edit { lib ->
            lib.copy(
                songs = lib.songs.map { s ->
                    if (s.id != songId) s else s.copy(
                        fileName = audio.name,
                        stemsFileName = stems?.name ?: s.stemsFileName,
                        durationMs = Cuts.length(kept),
                        trimStartMs = 0,
                        trimEndMs = 0,
                        cuts = emptyList(),
                        trimSuggestion = null,
                        trimReviewed = true,
                        lastPositionMs = Cuts.map(s.lastPositionMs, parts),
                        loops = s.loops.mapNotNull { l -> moved(l.startMs, l.endMs, parts)?.let { (a, b) -> l.copy(startMs = a, endMs = b) } },
                        // The song changed: every score is worked out again.
                        voiceScore = null,
                        takes = s.takes.map { t -> (newTakes[t.id] ?: t).copy(score = null) },
                    )
                },
            )
        }
        // The old files, last.
        val old = listOfNotNull(library.songFile(song), song.stemsFileName?.let { File(library.audioDir, it) }) +
            song.takes.filter { t -> newTakes[t.id]?.fileName.let { it != null && it != t.fileName } }.map { library.takeFile(it) }
        old.forEach { it.delete(); PitchTrack.fileFor(it).delete() }
        forgetPictures(song.id)
        song.takes.forEach { File(library.waveformDir, "take-${it.id}.bin").delete(); File(library.waveformDir, "take-${it.id}.detail.bin").delete() }
        library.library.value.song(songId)!!
    }

    /**
     * A take over the song when the song loses [songRemoved]: the same moments are cut from the
     * take, and its place against the song is worked out again.
     */
    private suspend fun takeAlongSong(take: Take, songRemoved: List<TrimRange>, stamp: Long, created: MutableList<File>): Take {
        val speed = take.speed
        fun takeTime(songMs: Long) = (take.syncOffsetMs + (songMs - take.songPositionMs) / speed).roundToLong()
        fun songTime(takeMs: Long) = (take.songPositionMs + (takeMs - take.syncOffsetMs) * speed).roundToLong()
        val duration = take.durationMs.takeIf { it > 0 } ?: return take
        val inTake = Cuts.normalize(songRemoved.map { TrimRange(takeTime(it.startMs), takeTime(it.endMs)) }, duration)
        val kept = Cuts.kept(inTake, duration)
        // Entirely over removed music: the take is left as it is.
        val first = kept.firstOrNull()?.startMs ?: return take
        // The first kept moment stays against the same music; the rest follows (same cuts on both sides).
        val newPosition = (Cuts.map(songTime(first), songRemoved) - (Cuts.map(first, inTake) - take.syncOffsetMs) * speed).roundToLong()
        if (inTake.isEmpty()) return take.copy(songPositionMs = newPosition)
        val source = library.takeFile(take)
        val file = AudioCutter.cut(source, kept, File(library.takesDir, "${take.id}-$stamp")).also { created += it }
        cutPitch(source, file, kept)
        val newDuration = Cuts.length(kept)
        val soft = Cuts.asSoftCut(
            Cuts.normalize(take.removedParts(duration).map { TrimRange(Cuts.map(it.startMs, inTake), Cuts.map(it.endMs, inTake)) }, newDuration),
            newDuration,
        )
        return take.copy(
            fileName = file.name,
            durationMs = newDuration,
            songPositionMs = newPosition,
            trimStartMs = soft.trimStartMs,
            trimEndMs = soft.trimEndMs,
            cuts = soft.middle,
            trimSuggestion = null,
            trimReviewed = true,
        )
    }

    /**
     * Takes [removed] out of a take of [durationMs]. A take sung over the song only loses its
     * start and end: removing a piece in the middle would put the rest out of time with the
     * song, so those pieces stay skipped (silent) instead.
     */
    suspend fun cutTake(songId: String, takeId: String, removed: List<TrimRange>, durationMs: Long): Take = withContext(Dispatchers.IO) {
        val take = library.library.value.song(songId)?.takes?.firstOrNull { it.id == takeId } ?: throw IOException("Take not found")
        val parts = Cuts.normalize(removed, durationMs)
        val soft = Cuts.asSoftCut(parts, durationMs)
        val forGood = if (!take.withBase) parts else Cuts.removed(soft.trimStartMs, soft.trimEndMs, emptyList(), durationMs)
        val stay = if (!take.withBase) emptyList() else soft.middle
        val kept = Cuts.kept(forGood, durationMs)
        if (kept.isEmpty()) throw IOException("Nothing left")
        val source = library.takeFile(take)
        val file = AudioCutter.cut(source, kept, File(library.takesDir, "${take.id}-${System.currentTimeMillis()}"))
        try {
            cutPitch(source, file, kept)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        val newDuration = Cuts.length(kept)
        val head = soft.trimStartMs.takeIf { take.withBase } ?: 0L
        library.updateSong(songId) { s ->
            s.copy(
                takes = s.takes.map { t ->
                    if (t.id != takeId) t else t.copy(
                        fileName = file.name,
                        durationMs = newDuration,
                        // Without its start, the take begins later in the song.
                        songPositionMs = t.songPositionMs + (head * t.speed).roundToLong(),
                        trimStartMs = 0,
                        trimEndMs = 0,
                        cuts = Cuts.normalize(stay.map { TrimRange(Cuts.map(it.startMs, forGood), Cuts.map(it.endMs, forGood)) }, newDuration),
                        trimSuggestion = null,
                        trimReviewed = true,
                        score = null,
                    )
                },
            )
        }
        source.delete()
        PitchTrack.fileFor(source).delete()
        File(library.waveformDir, "take-${take.id}.bin").delete()
        File(library.waveformDir, "take-${take.id}.detail.bin").delete()
        library.library.value.song(songId)!!.takes.first { it.id == takeId }
    }

    /** Takes [removed] out of a recording of the Voice tab. */
    suspend fun cutRecording(recordingId: String, removed: List<TrimRange>, durationMs: Long): Recording = withContext(Dispatchers.IO) {
        val recording = library.library.value.recordings.firstOrNull { it.id == recordingId } ?: throw IOException("Recording not found")
        val kept = Cuts.kept(Cuts.normalize(removed, durationMs), durationMs)
        if (kept.isEmpty()) throw IOException("Nothing left")
        val source = library.recordingFile(recording)
        val file = AudioCutter.cut(source, kept, File(library.recordingsDir, "${recording.id}-${System.currentTimeMillis()}"))
        try {
            cutPitch(source, file, kept)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
        library.updateRecording(recordingId) {
            it.copy(fileName = file.name, durationMs = Cuts.length(kept), sizeBytes = file.length(), trimStartMs = 0, trimEndMs = 0, cuts = emptyList())
        }
        source.delete()
        PitchTrack.fileFor(source).delete()
        File(library.waveformDir, "rec-${recording.id}.detail.bin").delete()
        library.library.value.recordings.first { it.id == recordingId }
    }

    /**
     * New songs from the pieces of a song between [splits], each without its [removed] parts and
     * named [titles] (one per piece). They go right after the song in its folders. The song
     * itself stays, unless [deleteOriginal] (its lyrics and chords then go to the first piece).
     */
    suspend fun splitSong(
        songId: String,
        removed: List<TrimRange>,
        splits: List<Long>,
        titles: List<String>,
        durationMs: Long,
        deleteOriginal: Boolean,
    ): List<Song> = withContext(Dispatchers.IO) {
        val song = library.library.value.song(songId) ?: throw IOException("Song not found")
        val parts = Cuts.normalize(removed, durationMs)
        val now = System.currentTimeMillis()
        val created = ArrayList<File>()
        val songs = ArrayList<Song>()
        try {
            Cuts.pieces(splits, durationMs).forEachIndexed { i, piece ->
                val kept = Cuts.keptIn(piece, parts)
                if (kept.isEmpty()) return@forEachIndexed
                val inPiece = Cuts.removedIn(piece, parts)
                val id = LibraryRepository.newId()
                val audio = AudioCutter.cut(library.songFile(song), kept, File(library.audioDir, id)).also { created += it }
                val stems = library.stemsFile(song)?.let { old ->
                    AudioCutter.cut(old, kept, File(library.audioDir, "$id.stems")).also { new ->
                        created += new
                        cutPitch(old, new, kept)
                    }
                }
                songs += Song(
                    id = id,
                    title = titles.getOrNull(i)?.trim()?.ifBlank { null } ?: song.title,
                    artist = song.artist,
                    fileName = audio.name,
                    originalName = song.originalName,
                    durationMs = Cuts.length(kept),
                    addedAt = now,
                    date = song.date,
                    speed = song.speed,
                    semitones = song.semitones,
                    cents = song.cents,
                    notes = song.notes,
                    loops = song.loops
                        .filter { it.startMs >= piece.startMs && it.endMs <= piece.endMs }
                        .mapNotNull { l -> moved(l.startMs - piece.startMs, l.endMs - piece.startMs, inPiece)?.let { (a, b) -> l.copy(id = LibraryRepository.newId(), startMs = a, endMs = b) } },
                    stemsFileName = stems?.name,
                    voiceVolume = song.voiceVolume,
                    baseVolume = song.baseVolume,
                    voiceBalance = song.voiceBalance.filterKeys { it == Song.ORIGINAL_VOICE },
                    trimReviewed = true,
                )
            }
        } catch (e: Throwable) {
            created.forEach { it.delete(); PitchTrack.fileFor(it).delete() }
            throw e
        }
        if (songs.isEmpty()) throw IOException("Nothing left")
        val ids = songs.map { it.id }
        library.edit { lib ->
            lib.copy(
                songs = lib.songs.map { s -> if (deleteOriginal && s.id == songId) s.copy(documents = emptyList()) else s } +
                    songs.mapIndexed { i, s -> if (deleteOriginal && i == 0) s.copy(documents = song.documents) else s },
                folders = lib.folders.map { f ->
                    val at = f.songIds.indexOf(songId)
                    if (at < 0) f else f.copy(
                        songIds = f.songIds.take(at) + (if (deleteOriginal) emptyList() else listOf(songId)) + ids.filterNot { it in f.songIds } + f.songIds.drop(at + 1),
                    )
                },
            )
        }
        if (deleteOriginal) library.deleteSong(songId)
        songs
    }

    /** New recordings from the pieces of a recording between [splits] (see [splitSong]). */
    suspend fun splitRecording(
        recordingId: String,
        removed: List<TrimRange>,
        splits: List<Long>,
        titles: List<String>,
        durationMs: Long,
        deleteOriginal: Boolean,
    ): List<Recording> = withContext(Dispatchers.IO) {
        val recording = library.library.value.recordings.firstOrNull { it.id == recordingId } ?: throw IOException("Recording not found")
        val parts = Cuts.normalize(removed, durationMs)
        val source = library.recordingFile(recording)
        val created = ArrayList<File>()
        val recordings = ArrayList<Recording>()
        try {
            Cuts.pieces(splits, durationMs).forEachIndexed { i, piece ->
                val kept = Cuts.keptIn(piece, parts)
                if (kept.isEmpty()) return@forEachIndexed
                val id = LibraryRepository.newId()
                val file = AudioCutter.cut(source, kept, File(library.recordingsDir, id)).also { created += it }
                cutPitch(source, file, kept)
                recordings += recording.copy(
                    id = id,
                    title = titles.getOrNull(i)?.trim()?.ifBlank { null } ?: recording.title,
                    fileName = file.name,
                    durationMs = Cuts.length(kept),
                    sizeBytes = file.length(),
                    // The list shows the newest first: one millisecond apart keeps the pieces in order.
                    date = recording.date - i,
                    trimStartMs = 0,
                    trimEndMs = 0,
                    cuts = emptyList(),
                )
            }
        } catch (e: Throwable) {
            created.forEach { it.delete(); PitchTrack.fileFor(it).delete() }
            throw e
        }
        if (recordings.isEmpty()) throw IOException("Nothing left")
        library.edit { it.copy(recordings = it.recordings + recordings) }
        if (deleteOriginal) library.deleteRecording(recordingId)
        recordings
    }

    /** The notes saved next to [source], cut the same way and saved next to [target]. */
    private fun cutPitch(source: File, target: File, kept: List<TrimRange>) {
        PitchTrack.load(PitchTrack.fileFor(source))?.cut(kept)?.save(PitchTrack.fileFor(target))
    }

    /** Cached pictures and analysis of a song, made from its old file. */
    private fun forgetPictures(songId: String) {
        File(library.waveformDir, "$songId.bin").delete()
        File(library.waveformDir, "$songId.detail.bin").delete()
        File(library.analysisDir, "$songId.key.json").delete()
    }

    /** A loop [start, end) after the cut, or null if too little of it is left. */
    private fun moved(start: Long, end: Long, removed: List<TrimRange>): Pair<Long, Long>? {
        val a = Cuts.map(start, removed)
        val b = Cuts.map(end, removed)
        return if (b - a >= LoopRange.MIN_LOOP_MS) a to b else null
    }
}
