package it.michele.diapason

import it.michele.diapason.library.Library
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
}
