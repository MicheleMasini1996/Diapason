package it.michele.diapason

import it.michele.diapason.library.Recording
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.library.answers
import it.michele.diapason.ui.library.recordingsAlike
import it.michele.diapason.ui.voice.VoiceEntry
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.ZoneOffset

/** The library's list of what was sung: its search, and what tells its rows apart. */
class RecordingListTest {

    private fun recording(id: String, title: String, artist: String = "", from: String = "") = VoiceEntry(
        id = id, title = title, artist = artist, date = 1, durationMs = 1_000, file = File("$id.flac"), sizeBytes = 1,
        recording = Recording(id = id, title = title, artist = artist, fileName = "$id.flac", createdAt = 1, sharedBy = from),
    )

    private fun take(id: String, song: String, name: String, from: String = "") = VoiceEntry(
        id = id, title = song, artist = "", date = 1, durationMs = 1_000, file = File("$id.flac"), sizeBytes = 1,
        song = Song(id = "song-$id", title = song, fileName = "$id.mp3", addedAt = 1),
        take = Take(id = id, name = name, fileName = "$id.flac", createdAt = 1, sharedBy = from),
    )

    private val all = listOf(
        recording("r1", "Karma Police", artist = "Radiohead"),
        recording("r2", "", from = "Anna"),
        take("t1", "Black and White", "Second voice"),
        take("t2", "Karma Police", "Take 1", from = "Anna"),
    )

    private fun found(words: String) = all.filter { it.answers(words) }.map { it.id }

    @Test
    fun byTitleArtistTakeOrFriend() {
        assertEquals(listOf("r1", "t2"), found("karma"))
        assertEquals(listOf("r1"), found("radiohead"))
        assertEquals(listOf("t1"), found("second voice"))
        assertEquals(listOf("r2", "t2"), found("anna"))
        assertEquals(emptyList<String>(), found("nothing like this"))
    }

    @Test
    fun noWordsFindEverything() = assertEquals(all.map { it.id }, found(""))

    /** One song sung again in an evening: only the time tells its recordings apart. */
    @Test
    fun timeShownOnlyWhereItIsNeeded() {
        val hour = 3_600_000L
        val list = listOf(
            recording("again1", "Once").copy(date = 20 * hour),
            recording("again2", "once ").copy(date = 21 * hour),
            recording("nextDay", "Once").copy(date = 25 * hour),
            recording("other", "Karma Police").copy(date = 20 * hour),
            recording("untitled", "").copy(date = 20 * hour),
        )
        assertEquals(setOf("again1", "again2", "untitled"), recordingsAlike(list, ZoneOffset.UTC))
    }
}
