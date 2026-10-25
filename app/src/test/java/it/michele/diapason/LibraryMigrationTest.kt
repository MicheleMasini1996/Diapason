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
    fun takesPlacedWithAnOffMeasurementGetTheirHeadphonesUsualDelayOnce() {
        fun take(id: String, sync: Long?, measured: Long?) =
            """{"id":"$id","name":"$id","fileName":"$id","createdAt":${id[0].code},"withBase":true,"output":"bt"""" +
                (sync?.let { ""","syncOffsetMs":$it""" } ?: "") + (measured?.let { ""","measuredSyncMs":$it""" } ?: "") + "}"
        val takes = listOf(
            take("a", 507, 507), take("b", 474, 474), take("c", 468, 468),
            take("d", 202, 202), // measured far too low
            take("e", null, null), // not measured: placed with the guess for wired headphones
            take("f", 277, 202), // measured too low, but then moved by ear
        )
        val old = """{"songs":[{"id":"s","title":"B","fileName":"s.mp3","addedAt":1,"takes":[${takes.joinToString(",")}]}]}"""
        val repaired = json.decodeFromString(Library.serializer(), old).migrated()
        // Measured: 202, 202, 468, 474, 507: usually 468 ms.
        val sync = repaired.songs.single().takes.associate { it.id to it.syncOffsetMs }
        assertEquals(mapOf("a" to 507L, "b" to 474L, "c" to 468L, "d" to 468L, "e" to 468L, "f" to 277L), sync)
        assertEquals(true, repaired.takeSyncRepaired)
        // Done once: afterwards a take placed by the user stays where it is.
        val later = old.replace("""{"songs"""", """{"takeSyncRepaired":true,"songs"""")
        assertEquals(202L, json.decodeFromString(Library.serializer(), later).migrated().songs.single().takes.first { it.id == "d" }.syncOffsetMs)
    }
}
