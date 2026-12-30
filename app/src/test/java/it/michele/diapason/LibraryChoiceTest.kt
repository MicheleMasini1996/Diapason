package it.michele.diapason

import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.LibraryChoice
import it.michele.diapason.library.Song
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which songs go into a library package. */
class LibraryChoiceTest {

    private fun song(id: String) = Song(id = id, title = id, fileName = "$id.flac", durationMs = 1_000, addedAt = 1)

    // "x" is in both folders, "loose" in none.
    private val library = Library(
        songs = listOf(song("ex1"), song("x"), song("eth1"), song("rock"), song("loose")),
        folders = listOf(
            Folder("exercises", "Vocal exercises", listOf("ex1", "x")),
            Folder("ether", "Etherphonics", listOf("eth1", "x")),
            Folder("band", "Band", listOf("rock")),
        ),
    )

    private fun ids(choice: LibraryChoice) = choice.songs(library).map { it.id }

    @Test
    fun onlyTheChosenFoldersInLibraryOrder() {
        val choice = LibraryChoice(setOf("ether", "exercises"), unfiled = false, takes = false, recordings = false, stems = false)
        assertEquals(listOf("ex1", "x", "eth1"), ids(choice)) // "x" once
    }

    @Test
    fun songsInNoFolderOnlyWhenAsked() {
        val choice = LibraryChoice(emptySet(), unfiled = true, takes = false, recordings = false, stems = false)
        assertEquals(listOf("loose"), ids(choice))
        assertEquals(library.songs.map { it.id }, ids(LibraryChoice.everything(library)))
    }

    @Test
    fun songsPickedOneByOneWhateverTheirFolders() {
        val choice = LibraryChoice(emptySet(), unfiled = false, takes = true, recordings = false, stems = false, only = setOf("rock", "ex1", "gone"))
        assertEquals(listOf("ex1", "rock"), ids(choice))
    }

    @Test
    fun aSongPickedBringsItsOtherVersions() {
        val versions = Library(songs = listOf(song("a"), song("b"), song("a (live)")))
        val choice = LibraryChoice(emptySet(), unfiled = false, takes = true, recordings = false, stems = false, only = setOf("a"))
        assertEquals(listOf("a", "a (live)"), choice.songs(versions).map { it.id })
    }
}
