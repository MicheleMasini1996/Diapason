package it.michele.diapason

import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryChoice
import it.michele.diapason.library.Song
import it.michele.diapason.library.VersionChoice
import it.michele.diapason.library.groupKey
import it.michele.diapason.library.mainTitle
import it.michele.diapason.library.versionPart
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** "Black and White - bridge" is a version of "Black and White"; what tells versions apart. */
class VersionGroupsTest {

    private val keys = setOf("blackandwhite", "onceuponalove")

    @Test
    fun aPartAfterADashJoinsAnExistingSong() {
        assertEquals("blackandwhite", groupKey("Black and White - bridge", keys))
        assertEquals("blackandwhite", groupKey("Black and White – intro solo", keys))
        assertEquals("Black and White", mainTitle("Black and White - bridge", keys))
        // Without a song called "Radiohead", this is just a title.
        assertEquals("radioheadcreep", groupKey("Radiohead - Creep", keys))
        // A dash inside a file name is not a part.
        assertEquals("blackandwhite", groupKey("23062026-Black-and-White-full-band", keys))
        assertEquals("blackandwhitebridge", groupKey("Black and White bridge", keys))
    }

    @Test
    fun whatTellsAVersionApart() {
        assertEquals("bridge", versionPart("Black and White - bridge", keys))
        assertEquals("full band", versionPart("23062026-Black-and-White-full-band", keys))
        assertEquals("senza voce v4", versionPart("Once upon a love senza voce v4", keys))
        assertEquals("live", versionPart("Creep (live)", keys))
        assertEquals("Instrumental", versionPart("Karma Police - Instrumental", keys))
        assertNull(versionPart("Black and White", keys))
        assertNull(versionPart("23062026-Black-and-White", keys))
    }

    private fun song(id: String, title: String, date: Long) = Song(id = id, title = title, fileName = "$id.mp3", addedAt = 1, date = date)

    private val library = Library(
        songs = listOf(
            song("bw", "Black and White", 100),
            song("bwb", "Black and White - bridge", 300),
            song("bwf", "23062026-Black-and-White-full-band", 200),
            song("oul", "Once upon a love", 50),
            song("k", "Karma Police", 10),
        ),
        folders = listOf(Folder("f", "Etherphonics", listOf("bw", "oul"))),
    )

    @Test
    fun theLibraryGroupsPartsWithTheSong() {
        assertEquals(listOf("bw", "bwb", "bwf"), library.songsTitled("Black and White").map { it.id })
        assertEquals(listOf("bw", "bwb", "bwf"), library.songsTitled("Black and White - bridge").map { it.id })
        // Named after the main title, even when the newest version is the bridge.
        assertEquals("Black and White", library.groupTitle(library.songsTitled("Black and White").sortedByDescending { it.date }))
        assertEquals("bridge", library.partOf(library.song("bwb")!!))
    }

    @Test
    fun theSavedLibraryHasNoWorkedOutFields() {
        library.songsTitled("Black and White") // works out the keys
        val text = Json.encodeToString(Library.serializer(), library)
        assertFalse(text, "titleKeys" in text || "groupKeys" in text)
        assertEquals(library, Json.decodeFromString(Library.serializer(), text))
    }

    @Test
    fun aSharedFolderSendsAllNewestOrChosenVersions() {
        fun ids(choice: LibraryChoice) = choice.songs(library).map { it.id }
        val all = LibraryChoice(setOf("f"), unfiled = false, takes = false, recordings = false, stems = false)
        assertEquals(listOf("bw", "bwb", "bwf", "oul"), ids(all))
        assertEquals(listOf("bwb", "oul"), ids(all.copy(versions = VersionChoice.NEWEST)))
        assertEquals(listOf("bw", "bwb", "oul"), ids(all.copy(versions = VersionChoice.CHOSEN, leftOut = setOf("bwf"))))
        // Karma Police is in no folder.
        assertEquals(listOf("k"), ids(all.copy(folderIds = emptySet(), unfiled = true)))
    }
}
