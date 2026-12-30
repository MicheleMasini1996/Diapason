package it.michele.diapason.library

import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.pow

/** Everything the user organises: songs and folders. Saved as one JSON file. */
@Serializable
data class Library(
    val songs: List<Song> = emptyList(),
    val folders: List<Folder> = emptyList(),
    /** Free recordings made in the "Registra" screen. */
    val recordings: List<Recording> = emptyList(),
    /** The original voice was turned back on where version 1.6 had left it off (done once). */
    val originalVoiceRestored: Boolean = false,
    /** Takes made as the song's own singer tracks were marked as such (done once, see [Take.looksLikeSongTrack]). */
    val songSingersFound: Boolean = false,
    /** Takes that version 1.8 placed with their headphones' usual delay are back to their own (done once). */
    val takeSyncRestored: Boolean = false,
) {
    fun song(id: String?): Song? = songs.firstOrNull { it.id == id }

    // Worked out once per version of the library (not saved: delegated properties are skipped).
    private val titleKeys: Set<String> by lazy { songs.mapTo(HashSet()) { titleKey(it.title) } }
    private val groupKeys: Map<String, String> by lazy { songs.associate { it.id to groupKey(it.title, titleKeys).ifEmpty { it.id } } }

    /** The group of versions [song] is in (see [groupKey]); a song without a title is alone. */
    fun groupOf(song: Song): String = groupKeys[song.id] ?: groupKey(song.title, titleKeys).ifEmpty { song.id }

    /** The group of versions of a song called [title] (empty for no title). */
    fun groupOf(title: String): String = groupKey(title, titleKeys)

    /** What tells [song] apart from the other versions ("bridge", "full band"…), if anything. */
    fun partOf(song: Song): String? = versionPart(song.title, titleKeys)

    /**
     * Songs that are versions of [title] (same group, see [groupKey]): the original, the
     * instrumental, "Title - bridge"…
     */
    fun songsTitled(title: String): List<Song> {
        val key = groupOf(title)
        return if (key.isEmpty()) emptyList() else songs.filter { groupOf(it) == key }
    }

    /** The name of a group of versions: its main title (not "… - bridge"), from the newest such version. */
    fun groupTitle(versions: List<Song>): String {
        val first = versions.firstOrNull() ?: return ""
        val key = groupOf(first)
        val main = versions.filter { titleKey(it.title) == key }.maxByOrNull { it.date.takeIf { d -> d > 0 } ?: it.addedAt }
        return cleanTitle(main?.title ?: mainTitle(first.title, titleKeys))
    }

    /**
     * Lyrics and chords for [title]: the documents of every song with the same title, so a PDF
     * added to one version shows on all of them (and on recordings of that song).
     */
    fun documentsFor(title: String): List<SongDocument> =
        songsTitled(title).flatMap { it.documents }.distinctBy { it.id }.sortedBy { it.addedAt }

    fun documentsFor(song: Song): List<SongDocument> =
        (song.documents + documentsFor(song.title)).distinctBy { it.id }.sortedBy { it.addedAt }

    /**
     * The version whose notes are shown with [song] and change when they are edited there: itself,
     * or, while it has none, the newest version that has some. So notes written on one version are
     * found on the others too, and where two versions have their own, each keeps them.
     */
    fun notesOwner(song: Song): Song =
        if (song.notes.isNotBlank()) song else versionsOf(song).firstOrNull { it.notes.isNotBlank() } ?: song

    /** The song a document was added to. */
    fun ownerOf(documentId: String): Song? = songs.firstOrNull { s -> s.documents.any { it.id == documentId } }
}

/** A practice track. Its audio file is a private copy inside the app. */
@Serializable
data class Song(
    val id: String,
    val title: String,
    val artist: String = "",
    /** File name inside the library audio folder. */
    val fileName: String,
    /** Name of the file the user imported, shown when there is no title. */
    val originalName: String = "",
    override val durationMs: Long = 0,
    val addedAt: Long,
    /**
     * Day this version was recorded or played: from the file name ("23062026-…") or the file
     * itself, else the import day; editable. 0 until it is worked out for older songs.
     */
    val date: Long = 0,
    val lastPlayedAt: Long = 0,
    val lastPositionMs: Long = 0,
    /** Total time spent playing this song, in seconds. */
    val practiceSeconds: Long = 0,
    /** Preferred settings, re-applied when the song is opened. */
    val speed: Double = 1.0,
    val semitones: Int = 0,
    val cents: Int = 0,
    val notes: String = "",
    val loops: List<SavedLoop> = emptyList(),
    val takes: List<Take> = emptyList(),
    /** Voice and base separated by the AI model (4-channel file), if done. */
    val stemsFileName: String? = null,
    /**
     * Mixer volumes (0..1): the voices, 0 while only the base is heard (see [ownVoiceVolumes]),
     * and the base (the whole song when not separated).
     */
    val voiceVolume: Float = 1f,
    val baseVolume: Float = 1f,
    /**
     * The voices heard over the base, in the order they were turned on: [ORIGINAL_VOICE] (the
     * separated voice) and takes by id. Several together build up a harmony.
     */
    val voices: List<String> = listOf(ORIGINAL_VOICE),
    /** Each voice's own volume (0..1), by [voices] id; missing = full. */
    val voiceBalance: Map<String, Float> = emptyMap(),
    /** Before version 1.6: the one take heard instead of the original voice (read into [voices]). */
    val voiceTakeId: String? = null,
    /** The useful part (e.g. without the chatter before a rehearsal); 0 = from the start / to the end. */
    override val trimStartMs: Long = 0,
    override val trimEndMs: Long = 0,
    /** Talk in the middle, skipped while playing (see [Cuttable]). */
    override val cuts: List<TrimRange> = emptyList(),
    /** Start/end the app suggests cutting at, until the user accepts or dismisses it. */
    val trimSuggestion: TrimRange? = null,
    /** The suggestion was looked for (and answered, if there was one): do not ask again. */
    val trimReviewed: Boolean = false,
    /** How in tune the original (separated) voice is, for comparison with the takes. */
    val voiceScore: SingingScore? = null,
    /** Lyrics, chords, scores: PDFs or photos attached to the song. */
    val documents: List<SongDocument> = emptyList(),
) : Cuttable {
    val pitchScale: Double get() = pitchScale(semitones, cents)

    /**
     * Each voice's own volume. Before version 2.9 one more volume moved all the voices together:
     * it goes into theirs, so an older song sounds as it was left.
     */
    val ownVoiceVolumes: Map<String, Float>
        get() = if (voiceVolume <= 0f || voiceVolume >= 1f) {
            voiceBalance
        } else {
            (listOf(ORIGINAL_VOICE) + takes.map { it.id }).associateWith { (voiceBalance[it] ?: 1f) * voiceVolume }
        }

    /**
     * When the user last did something with the song: played it or added it. A song just imported
     * was never played, but it is the one the user is looking for.
     */
    val lastUsedAt: Long get() = maxOf(lastPlayedAt, addedAt)

    /**
     * The voices that go off when [voice] comes on: the original voice holds all the song's
     * singers ([Take.songSinger]), so it is never heard together with one of them.
     */
    fun voicesExcludedBy(voice: String): Set<String> = when {
        voice == ORIGINAL_VOICE -> takes.filter { it.songSinger }.map { it.id }.toSet()
        takes.any { it.id == voice && it.songSinger } -> setOf(ORIGINAL_VOICE)
        else -> emptySet()
    }

    companion object {
        /** The separated voice of the song itself, among [voices]. */
        const val ORIGINAL_VOICE = "original"
    }
}

/** The songs played or added last come first (see [Song.lastUsedAt]). */
fun List<Song>.recentFirst(): List<Song> =
    sortedWith(compareByDescending<Song> { it.lastUsedAt }.thenByDescending { it.addedAt })

/** A named section to repeat, e.g. "Ritornello". */
@Serializable
data class SavedLoop(
    val id: String,
    val name: String,
    val startMs: Long,
    val endMs: Long,
)

/**
 * The name proposed for one more take or loop besides those called [taken]: "Take 4" after three of
 * them. After a deletion the count alone would repeat a name already there: then the next one free.
 */
inline fun nextName(taken: List<String>, named: (Int) -> String): String {
    var number = taken.size + 1
    while (true) {
        val name = named(number++)
        if (name !in taken) return name
    }
}

/** A recording of the user, optionally made while the song was playing. */
@Serializable
data class Take(
    val id: String,
    val name: String,
    val fileName: String,
    val createdAt: Long,
    override val durationMs: Long = 0,
    /** True when the song played during the recording: the take can be heard over it again. */
    val withBase: Boolean = false,
    /** Where the song was when the recording started. */
    val songPositionMs: Long = 0,
    /** Song speed and transposition used while recording. */
    val speed: Double = 1.0,
    val semitones: Int = 0,
    val cents: Int = 0,
    /** How much of the take start to skip so the voice lines up with the song (audio latency). */
    val syncOffsetMs: Long = DEFAULT_SYNC_OFFSET_MS,
    /** That delay as measured while recording, before the user's correction (null: not measured). */
    val measuredSyncMs: Long? = null,
    /**
     * Version 1.8 only: the headphones' usual delay the take was placed with instead of its own
     * measurement (read once to put it back, see [migrated]).
     */
    val usedSyncMs: Long? = null,
    /** Headphones or speaker the song played through while recording (see AudioOutputs). */
    val output: String = "",
    /** The part that counts, in the take's own time (talking before singing is cut); 0 = whole. */
    override val trimStartMs: Long = 0,
    override val trimEndMs: Long = 0,
    /** Pieces skipped in the middle, in the take's own time. */
    override val cuts: List<TrimRange> = emptyList(),
    /** Suggested cut (where the singing starts and ends), until accepted or dismissed. */
    val trimSuggestion: TrimRange? = null,
    val trimReviewed: Boolean = false,
    val score: SingingScore? = null,
    /** Who sang it, when it came from a friend (empty = the user). */
    val sharedBy: String = "",
    /**
     * One of the song's own singers on a track of their own (e.g. the band's studio vocals), not
     * someone singing over the song. The original voice holds all the singers together, so it
     * is never heard with one of these: muting a singer would leave them in the original.
     */
    val songSinger: Boolean = false,
) : Cuttable {
    /**
     * True when the take was made to line up with the song exactly, as a track of its own (e.g.
     * a singer's studio vocals): it starts at the song's start, lasts as long, and has no
     * measured delay. A take sung on a phone always has a delay and starts where the user was.
     */
    fun looksLikeSongTrack(songDurationMs: Long): Boolean =
        withBase && songPositionMs == 0L && syncOffsetMs == 0L && measuredSyncMs == null &&
            speed == 1.0 && semitones == 0 && cents == 0 &&
            songDurationMs > 0 && abs(durationMs - songDurationMs) <= 1_000

    /** "Presa 1", or "Presa 1 · Marco" for a friend's take. */
    val label: String get() = if (sharedBy.isBlank()) name else "$name · $sharedBy"

    companion object {
        /**
         * Typical microphone + headphone delay on Android phones with wired headphones: used for
         * old takes, and when the delay could not be measured.
         */
        const val DEFAULT_SYNC_OFFSET_MS = 150L
        const val MAX_SYNC_OFFSET_MS = 2_000L

        /** The song can reach the ears before the microphone starts (fast Bluetooth, slow microphone). */
        const val MIN_SYNC_OFFSET_MS = -500L
    }
}

/** A part of a recording, in milliseconds. */
@Serializable
data class TrimRange(val startMs: Long, val endMs: Long)

/**
 * How in tune a sung voice is: [score] 0-100, from how much of the singing is on notes of the
 * key of the moment ([inScalePercent]) and how close to the centre of the note ([centsOff],
 * typical distance in cents). [weakSpots] are the passages to practise, in song time.
 */
@Serializable
data class SingingScore(
    val score: Int,
    val inScalePercent: Int,
    val centsOff: Int,
    val weakSpots: List<TrimRange> = emptyList(),
    /** Seconds of singing that were judged. */
    val sungSeconds: Int = 0,
    /** The A (Hz) the notes were compared with: when it changes, the score is computed again. */
    val tuningA4: Double = 0.0,
    /** Method used; 0 in scores saved before it was recorded. Set explicitly: defaults are not saved. */
    val version: Int = 0,
) {
    companion object {
        /** Raised when the method changes, so older scores are computed again. */
        const val VERSION = 3
    }
}

/** A PDF or a picture attached to a song (private copy, like the audio). */
@Serializable
data class SongDocument(
    val id: String,
    val name: String,
    val fileName: String,
    val isPdf: Boolean,
    val addedAt: Long,
    /** Auto-scroll speed last used for this document, in screen heights per minute. */
    val scrollSpeed: Float = 1f,
    /** How enlarged it was last read (1 = as wide as the screen), and from where across the page (0..1). */
    val zoom: Float = 1f,
    val left: Float = 0f,
)

/** A recording made in the Voice tab. */
@Serializable
data class Recording(
    val id: String,
    /** Title of the song sung; empty until the user gives one. */
    val title: String = "",
    val artist: String = "",
    /** When it was sung: the recording time, unless the user changed it. */
    val date: Long = 0,
    /** Free name from before titles existed; [migrated] moves it into [title]. */
    val name: String = "",
    val fileName: String,
    val createdAt: Long,
    override val durationMs: Long = 0,
    val sampleRate: Int = 0,
    val channels: Int = 0,
    val sizeBytes: Long = 0,
    /** Who sang it, when it came from a friend (empty = the user). */
    val sharedBy: String = "",
    /** Parts skipped while playing (talk before, between or after the singing); 0 = whole. */
    override val trimStartMs: Long = 0,
    override val trimEndMs: Long = 0,
    override val cuts: List<TrimRange> = emptyList(),
) : Cuttable

/** A folder of songs. Its order is kept, so it also works as a setlist (scaletta). */
@Serializable
data class Folder(
    val id: String,
    val name: String,
    val songIds: List<String> = emptyList(),
)

/** Brings a library saved by an older version up to date. */
fun Library.migrated(): Library = copy(
    // Before 1.6 one take was heard instead of the original voice; now takes go on top of it.
    songs = songs.map { s ->
        when {
            s.voiceTakeId != null -> s.copy(voices = listOf(Song.ORIGINAL_VOICE, s.voiceTakeId), voiceTakeId = null)
            // Version 1.6 left the original voice off in those songs: turn it back on, once.
            !originalVoiceRestored && Song.ORIGINAL_VOICE !in s.voices -> s.copy(voices = listOf(Song.ORIGINAL_VOICE) + s.voices)
            else -> s
        }
    },
    originalVoiceRestored = true,
    recordings = recordings.map { r ->
        r.copy(
            title = r.title.ifEmpty { r.name },
            name = "",
            date = if (r.date > 0) r.date else r.createdAt,
        )
    },
).let { if (it.takeSyncRestored) it else it.withTakeSyncRestored() }
    .let { if (it.songSingersFound) it else it.withSongSingersFound() }

/**
 * Version 1.8 placed takes whose delay measurement looked off with their headphones' usual
 * delay instead; but with some Bluetooth earbuds the delay really changes from take to take, so
 * those takes go back to their own measurement, or to the old guess when there was none. Takes
 * the user moved by ear since then are left where they are.
 */
private fun Library.withTakeSyncRestored(): Library {
    fun Take.restored(): Take {
        val used = usedSyncMs ?: return this
        if (syncOffsetMs != used) return copy(usedSyncMs = null)
        return copy(syncOffsetMs = measuredSyncMs ?: Take.DEFAULT_SYNC_OFFSET_MS, usedSyncMs = null)
    }
    return copy(songs = songs.map { s -> s.copy(takes = s.takes.map { it.restored() }) }, takeSyncRestored = true)
}

/**
 * Takes made as the song's own singer tracks (shared before they could be marked) become singers
 * of the song; where one of them is heard, the original voice, which holds them all, goes off.
 */
private fun Library.withSongSingersFound(): Library = copy(
    songs = songs.map { it.withSongSingersFound() },
    songSingersFound = true,
)

/** Marks the takes that look like the song's own singer tracks, and turns the original voice off where one is heard. */
fun Song.withSongSingersFound(): Song {
    if (takes.none { !it.songSinger && it.looksLikeSongTrack(durationMs) }) return this
    val marked = takes.map { if (it.looksLikeSongTrack(durationMs)) it.copy(songSinger = true) else it }
    val singerHeard = marked.any { it.songSinger && it.id in voices }
    return copy(takes = marked, voices = if (singerHeard) voices - Song.ORIGINAL_VOICE else voices)
}

fun pitchScale(semitones: Int, cents: Int): Double = 2.0.pow((semitones + cents / 100.0) / 12.0)
