package it.michele.diapason

import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.addedTo
import it.michele.diapason.library.replacementFor
import it.michele.diapason.library.withMergedFolders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FolderVersionsTest {

    private fun song(id: String, title: String, date: Long) = Song(id = id, title = title, fileName = "$id.mp3", addedAt = 1, date = date)

    private val library = Library(
        songs = listOf(
            song("bw1", "Black and White", 100),
            song("oul1", "Once upon a love", 500),
            song("bw2", "23062026-Black-and-White-full-band", 300),
            song("oul2", "Once Upon a Love (live)", 200),
            song("other", "Karma Police", 50),
        ),
    )

    @Test
    fun versionsInAFolderBecomeOneEntryWithTheNewest() {
        val lib = library.copy(folders = listOf(Folder("f", "Etherphonics - exercises", listOf("other", "bw1", "oul1", "bw2", "oul2"))))
        assertEquals(listOf("other", "bw2", "oul1"), lib.withMergedFolders().folders.single().songIds)
    }

    @Test
    fun aFolderWithoutVersionsIsLeftAlone() {
        val lib = library.copy(folders = listOf(Folder("f", "Set", listOf("bw1", "oul1"))))
        assertSame(lib, lib.withMergedFolders())
    }

    @Test
    fun anAddedVersionTakesThePlaceOfTheOldOne() {
        val folder = Folder("f", "Set", listOf("other", "bw1", "oul1"))
        assertEquals(listOf("other", "bw2", "oul1"), library.addedTo(folder, "bw2").songIds)
        assertEquals(listOf("bw1", "oul1", "other"), library.addedTo(Folder("f", "Set", listOf("bw1", "oul1")), "other").songIds)
        assertSame(folder, library.addedTo(folder, "bw1"))
    }

    @Test
    fun aDeletedVersionIsReplacedByTheNewestOther() {
        assertEquals("bw2", library.replacementFor(library.song("bw1")!!)?.id)
        assertEquals(null, library.replacementFor(library.song("other")!!))
    }
}
