package it.michele.diapason.audio.analysis

import android.content.Context
import android.util.Log
import it.michele.diapason.audio.decodeAudio
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.library.LibraryRepository
import it.michele.diapason.library.Recording
import it.michele.diapason.library.SingingScore
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.TrimRange
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.removedParts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Works out, in the background, what a song needs for practising: the key and tuning of its
 * base, where the useful part starts and ends (talk before a rehearsal), and how in tune the
 * original voice and each take are. Results are saved in the library; [refresh] only does what
 * is missing. Also measures the tuning of free recordings ([recordingTuning]).
 */
class SingingCoach private constructor(context: Context) {

    private val library = LibraryRepository.get(context.applicationContext)
    private val settings = SettingsRepository.get(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** One analysis at a time: they are heavy for a phone. */
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val keys = java.util.concurrent.ConcurrentHashMap<String, Pair<String, KeyTrack>>()

    private val _working = MutableStateFlow<Set<String>>(emptySet())

    /** Songs being analysed right now. */
    val working: StateFlow<Set<String>> = _working.asStateFlow()

    fun refresh(songId: String) {
        scope.launch {
            mutex.withLock {
                try {
                    analyse(songId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Analysis of $songId failed", e)
                } finally {
                    _working.update { it - songId }
                }
            }
        }
    }

    private suspend fun analyse(songId: String) {
        val song = library.library.value.song(songId) ?: return
        val a4 = settings.settings.first().a4
        // A score is also redone when the A to compare with changed (e.g. the Settings' one).
        val known = knownKey(song)?.let { TuningReference.ofBase(it, a4) }
        fun stale(score: SingingScore?) = score == null || score.version != SingingScore.VERSION ||
            (known != null && abs(score.tuningA4 - known.a4) > 0.05)
        val songTrim = !song.trimReviewed && song.trimSuggestion == null
        val original = song.stemsFileName != null && stale(song.voiceScore)
        val takes = song.takes.filter { it.withBase && (stale(it.score) || (!it.trimReviewed && it.trimSuggestion == null)) }
        if (!songTrim && !original && takes.isEmpty()) return
        _working.update { it + songId }
        val key = keyTrack(song) ?: return
        val reference = TuningReference.ofBase(key, a4)
        if (songTrim) suggestSongTrim(song, key)
        if (original) scoreOriginalVoice(songId, key, reference)
        for (take in takes) scoreTake(songId, take.id, key, reference)
    }

    /** The key of [song] if it was already worked out (this never starts the work). */
    suspend fun knownKey(song: Song): KeyTrack? = withContext(Dispatchers.IO) {
        val source = library.stemsFile(song) ?: library.songFile(song)
        keys[song.id]?.let { (name, track) -> if (name == source.name) return@withContext track }
        runCatching { json.decodeFromString(SavedKey.serializer(), File(library.analysisDir, "${song.id}.key.json").readText()) }.getOrNull()
            ?.takeIf { it.source == source.name && it.version == KeyTrack.VERSION }
            ?.track
            ?.also { keys[song.id] = source.name to it }
    }

    // --- the key of the base ---

    @Serializable
    private class SavedKey(val source: String, val version: Int, val track: KeyTrack)

    private suspend fun keyTrack(song: Song): KeyTrack? {
        val source = library.stemsFile(song) ?: library.songFile(song)
        keys[song.id]?.let { (name, track) -> if (name == source.name) return track }
        val cache = File(library.analysisDir, "${song.id}.key.json")
        runCatching { json.decodeFromString(SavedKey.serializer(), cache.readText()) }.getOrNull()
            ?.takeIf { it.source == source.name && it.version == KeyTrack.VERSION }
            ?.let {
                keys[song.id] = source.name to it.track
                return it.track
            }
        var analyzer: KeyAnalyzer? = null
        var base = FloatArray(0)
        decodeAudio(source) { samples, frames, channels, rate ->
            val a = analyzer ?: KeyAnalyzer(rate).also { analyzer = it }
            if (channels == 4) {
                // A separated song: only the base, so neither the voice nor talk count.
                if (base.size < frames * 2) base = FloatArray(frames * 2)
                for (f in 0 until frames) {
                    base[f * 2] = samples[f * 4]
                    base[f * 2 + 1] = samples[f * 4 + 1]
                }
                a.add(base, frames, 2)
            } else {
                a.add(samples, frames, channels)
            }
        }
        val track = analyzer?.finish() ?: return null
        keys[song.id] = source.name to track
        runCatching { cache.writeText(json.encodeToString(SavedKey.serializer(), SavedKey(source.name, KeyTrack.VERSION, track))) }
        return track
    }

    // --- where the music is ---

    /** Suggests cutting talk at the start or end: where the music is clearly quieter. */
    private suspend fun suggestSongTrim(song: Song, key: KeyTrack) {
        val loud = key.loudness
        val suggestion = musicSpan(loud, key.hopSeconds)?.let { (start, end) ->
            val total = loud.size * key.hopSeconds
            val startMs = if (start >= 4.0) (start * 1000).roundToLong() else 0L
            val endMs = if (end <= total - 4.0) (end * 1000).roundToLong() else 0L
            TrimRange(startMs, endMs).takeIf { startMs > 0 || endMs > 0 }
        }
        library.updateSong(song.id) {
            if (it.trimReviewed) it else it.copy(trimSuggestion = suggestion, trimReviewed = suggestion == null)
        }
    }

    // --- scores ---

    private suspend fun scoreOriginalVoice(songId: String, key: KeyTrack, reference: TuningReference) {
        val song = library.library.value.song(songId) ?: return
        val stems = library.stemsFile(song) ?: return
        val track = PitchTrack.load(PitchTrack.fileFor(stems))
            ?: PitchTrack.analyze(stems, only = 2..3)?.also { it.save(PitchTrack.fileFor(stems)) }
            ?: return
        val notes = sungNotes(track.hz, track.hopSeconds).filter { kept(it, song.removedParts()) }
        val score = scoreSinging(notes, key, reference) ?: notEnough(reference)
        library.updateSong(songId) { it.copy(voiceScore = score) }
    }

    private suspend fun scoreTake(songId: String, takeId: String, key: KeyTrack, reference: TuningReference) {
        val song = library.library.value.song(songId) ?: return
        val take = song.takes.firstOrNull { it.id == takeId } ?: return
        val audio = library.takeFile(take)
        val track = PitchTrack.load(PitchTrack.fileFor(audio))
            ?: PitchTrack.analyze(audio)?.also { it.save(PitchTrack.fileFor(audio)) }
            ?: return
        val notes = sungNotes(track.hz, track.hopSeconds)
        var suggestion: TrimRange? = take.trimSuggestion
        var reviewed = take.trimReviewed
        if (!reviewed && suggestion == null) {
            suggestion = singingSpan(notes, track.durationSeconds)?.let { (start, end) ->
                TrimRange((start * 1000).roundToLong(), if (end < track.durationSeconds - 1) (end * 1000).roundToLong() else 0L)
            }
            reviewed = suggestion == null
        }
        val takeRemoved = take.removedParts()
        val songRemoved = song.removedParts()
        val kept = notes.filter { kept(it, takeRemoved) }.map { toSong(it, take) }
            .filter { kept(it, songRemoved) }
        val score = scoreSinging(kept, key, reference) ?: notEnough(reference)
        library.updateSong(songId) { s ->
            s.copy(takes = s.takes.map { if (it.id == takeId) it.copy(score = score, trimSuggestion = suggestion, trimReviewed = reviewed) else it })
        }
    }

    // --- the tuning of a free recording ---

    @Serializable
    private class SavedTuning(val source: String, val version: Int, val tuning: Tuning)

    /**
     * The tuning of the instruments heard in [recording] (or a voice alone: see
     * [Tuning.instruments]). Worked out once (about a second per minute) and kept; null if the
     * file is unreadable.
     */
    suspend fun recordingTuning(recording: Recording): Tuning? = withContext(Dispatchers.Default) {
        val audio = library.recordingFile(recording)
        val cache = File(library.analysisDir, "rec-${recording.id}.tuning.json")
        runCatching { json.decodeFromString(SavedTuning.serializer(), cache.readText()) }.getOrNull()
            ?.takeIf { it.source == audio.name && it.version == Tuning.VERSION }
            ?.let { return@withContext it.tuning }
        var analyzer: TuningAnalyzer? = null
        try {
            decodeAudio(audio) { samples, frames, channels, rate ->
                (analyzer ?: TuningAnalyzer(rate).also { analyzer = it }).add(samples, frames, channels)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Cannot measure the tuning of ${audio.name}", e)
            return@withContext null
        }
        val tuning = analyzer?.finish() ?: return@withContext null
        runCatching { cache.writeText(json.encodeToString(SavedTuning.serializer(), SavedTuning(audio.name, Tuning.VERSION, tuning))) }
        tuning
    }

    companion object {
        private const val TAG = "SingingCoach"

        /** A take with too little singing to be judged. */
        private fun notEnough(reference: TuningReference) =
            SingingScore(score = -1, inScalePercent = 0, centsOff = 0, tuningA4 = reference.a4, version = SingingScore.VERSION)

        /** A take's note in song time and in the song's original key. */
        fun toSong(note: SungNote, take: Take): SungNote {
            fun time(t: Double) = take.songPositionMs / 1000.0 + (t - take.syncOffsetMs / 1000.0) * take.speed
            return SungNote(time(note.start), time(note.end), note.midi - (take.semitones + take.cents / 100.0))
        }

        /** The middle of [note] is not in a part cut away. */
        private fun kept(note: SungNote, removed: List<TrimRange>): Boolean =
            !Cuts.isRemoved(((note.start + note.end) / 2 * 1000).toLong(), removed)

        @Volatile private var instance: SingingCoach? = null

        fun get(context: Context): SingingCoach =
            instance ?: synchronized(this) {
                instance ?: SingingCoach(context).also { instance = it }
            }
    }
}

/**
 * Where the band plays, from the loudness of each window: the first and last stretch (three
 * windows in a row) no quieter than 8 dB below the typical level. Null if there is no music.
 */
fun musicSpan(loudness: FloatArray, hopSeconds: Double): Pair<Double, Double>? {
    if (loudness.size < 3) return null
    val typical = loudness.sorted()[loudness.size / 2]
    val loud = BooleanArray(loudness.size) { loudness[it] >= typical - 8 }
    val first = (0..loudness.size - 3).firstOrNull { loud[it] && loud[it + 1] && loud[it + 2] } ?: return null
    val last = (loudness.size - 1 downTo 2).first { loud[it] && loud[it - 1] && loud[it - 2] }
    return first * hopSeconds to (last + 1) * hopSeconds
}
