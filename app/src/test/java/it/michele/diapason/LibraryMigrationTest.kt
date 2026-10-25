package it.michele.diapason

import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.migrated
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryMigrationTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun oldRecordingNameBecomesTheTitleAndTheDateIsTheRecordingTime() {
        val old = """{"recordings":[{"id":"a","name":"Karma Police","fileName":"a.flac","createdAt":1760000000000}]}"""
        val r = json.decodeFromString(Library.serializer(), old).migrated().recordings.single()
        assertEquals("Karma Police", r.title)
        assertEquals("", r.name)
        assertEquals(1760000000000, r.date)
    }

    @Test
    fun newRecordingsAreLeftAsTheyAre() {
        val new = """{"recordings":[{"id":"a","title":"Creep","artist":"Radiohead","date":5,"fileName":"a.flac","createdAt":9}]}"""
        val r = json.decodeFromString(Library.serializer(), new).migrated().recordings.single()
        assertEquals("Creep", r.title)
        assertEquals("Radiohead", r.artist)
        assertEquals(5, r.date)
    }

    @Test
    fun theTakeHeardInsteadOfTheOriginalVoiceGoesOnTopOfIt() {
        val old = """{"songs":[{"id":"s","title":"Creep","fileName":"s.mp3","addedAt":1,"voiceTakeId":"t"}]}"""
        val s = json.decodeFromString(Library.serializer(), old).migrated().songs.single()
        assertEquals(listOf(Song.ORIGINAL_VOICE, "t"), s.voices)
        assertEquals(null, s.voiceTakeId)
    }

    @Test
    fun aSongWithTheOriginalVoiceKeepsItOn() {
        val old = """{"songs":[{"id":"s","title":"Creep","fileName":"s.mp3","addedAt":1}]}"""
        val s = json.decodeFromString(Library.serializer(), old).migrated().songs.single()
        assertEquals(listOf(Song.ORIGINAL_VOICE), s.voices)
    }

    @Test
    fun theOriginalVoiceLeftOffByVersion16IsTurnedBackOnOnlyOnce() {
        val saved16 = """{"songs":[{"id":"s","title":"Creep","fileName":"s.mp3","addedAt":1,"voices":["t"]}]}"""
        val repaired = json.decodeFromString(Library.serializer(), saved16).migrated()
        assertEquals(listOf(Song.ORIGINAL_VOICE, "t"), repaired.songs.single().voices)
        assertEquals(true, repaired.originalVoiceRestored)
        // Afterwards the original voice turned off by the user stays off.
        val savedLater = """{"songs":[{"id":"s","title":"Creep","fileName":"s.mp3","addedAt":1,"voices":["t"]}],"originalVoiceRestored":true}"""
        assertEquals(listOf("t"), json.decodeFromString(Library.serializer(), savedLater).migrated().songs.single().voices)
    }

    @Test
    fun takesVersion18PlacedWithTheUsualDelayGoBackToTheirOwnOnce() {
        fun take(id: String, sync: Long, measured: Long?, used: Long?) =
            """{"id":"$id","name":"$id","fileName":"$id","createdAt":1,"withBase":true,"output":"bt","syncOffsetMs":$sync""" +
                (measured?.let { ""","measuredSyncMs":$it""" } ?: "") + (used?.let { ""","usedSyncMs":$it""" } ?: "") + "}"
        val takes = listOf(
            take("a", 520, 520, null), // its own measurement: untouched
            take("b", 491, 202, 491), // measured 202, placed at the usual 491
            take("c", 491, null, 491), // not measured: placed at the usual 491
            take("d", 400, 87, 491), // placed at 491, then moved by ear
        )
        val old = """{"songs":[{"id":"s","title":"B","fileName":"s.mp3","addedAt":1,"takes":[${takes.joinToString(",")}]}]}"""
        val restored = json.decodeFromString(Library.serializer(), old).migrated()
        val sync = restored.songs.single().takes.associate { it.id to it.syncOffsetMs }
        assertEquals(mapOf("a" to 520L, "b" to 202L, "c" to 150L, "d" to 400L), sync)
        assertEquals(listOf(null, null, null, null), restored.songs.single().takes.map { it.usedSyncMs })
        assertEquals(true, restored.takeSyncRestored)
        // Done once: afterwards nothing moves.
        val later = old.replace("""{"songs"""", """{"takeSyncRestored":true,"songs"""")
        assertEquals(491L, json.decodeFromString(Library.serializer(), later).migrated().songs.single().takes.first { it.id == "b" }.syncOffsetMs)
    }
}
