package it.michele.diapason

import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.library.SongFilter
import it.michele.diapason.ui.library.SongGroup
import it.michele.diapason.ui.library.SortOrder
import it.michele.diapason.ui.library.entriesOf
import it.michele.diapason.ui.library.groupsOf
import it.michele.diapason.ui.library.songList
import it.michele.diapason.ui.library.titleOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** The list of songs: one row for each song, and the version of it that a tap opens. */
class SongListTest {

    private fun song(
        id: String, title: String, date: Long, used: Long = 0, added: Long = 1, artist: String = "", notes: String = "",
        loops: Int = 0, takes: Int = 0, separated: Boolean = false,
    ) = Song(
        id = id, title = title, artist = artist, fileName = "$id.mp3", addedAt = added, date = date, lastPlayedAt = used, notes = notes,
        loops = List(loops) { SavedLoop("$id-$it", "Loop $it", 0, 1_000) },
        takes = List(takes) { Take("$id-take-$it", "Take $it", "$id-$it.flac", createdAt = 1) },
        stemsFileName = if (separated) "$id.stems.flac" else null,
    )

    // "Black and White" has three versions; the bridge is the newest, the first one was used last.
    private val library = Library(
        songs = listOf(
            song("bw1", "Black and White", date = 100, used = 900, artist = "The Greys", loops = 2),
            song("bw2", "23062026-Black-and-White-full-band", date = 200, used = 300, takes = 1),
            song("bw3", "Black and White - bridge", date = 300, used = 500, added = 40),
            song("karma", "Karma Police", date = 50, used = 700, notes = "Capo on 2", separated = true),
            song("àncora", "Àncora", date = 60, added = 80),
            song("zoo", "Zoo", date = 70, added = 90, loops = 1, takes = 1),
        ),
        folders = listOf(Folder("f", "May concert", listOf("zoo", "bw2", "deleted"))),
    )

    private fun list(query: String = "", vararg filters: SongFilter, sort: SortOrder = SortOrder.RECENT): List<SongGroup> =
        library.songList(query, filters.toSet(), sort, String.CASE_INSENSITIVE_ORDER).groups

    private fun titles(groups: List<SongGroup>) = groups.map { it.title }

    @Test
    fun oneRowForEachSong() {
        val songs = list()
        assertEquals(listOf("Black and White", "Karma Police", "Zoo", "Àncora"), titles(songs))
        assertEquals(listOf("bw3", "bw2", "bw1"), songs[0].versions.map { it.id }) // newest first
    }

    @Test
    fun aTapOpensTheVersionUsedLastOrTheOneInThePlayer() {
        val song = list()[0]
        assertEquals("bw1", song.shown(playing = null).id)
        assertEquals("bw2", song.shown(playing = "bw2").id)
        assertEquals("bw1", song.shown(playing = "karma").id)
    }

    @Test
    fun orders() {
        assertEquals(listOf("Zoo", "Àncora", "Black and White", "Karma Police"), titles(list(sort = SortOrder.ADDED)))
        // By the name in the row, not by a file name that starts with a date.
        assertEquals(listOf("Black and White", "Karma Police", "Zoo", "Àncora"), titles(list(sort = SortOrder.TITLE)))
    }

    @Test
    fun searchFindsSongsArtistsNotesAndVersions() {
        assertEquals(listOf("Karma Police"), titles(list("  police ")))
        assertEquals(listOf("Karma Police"), titles(list("capo on")))
        assertEquals(listOf("Black and White"), titles(list("greys")))
        assertEquals(emptyList<String>(), titles(list("nothing like this")))
        // The name in the row finds all the versions, also the one whose file name has dashes.
        assertEquals(3, list("black and white").single().found.size)
        // What only one version says opens that one; the row still counts them all.
        val bridge = list("bridge").single()
        assertEquals("bw3", bridge.shown(playing = null).id)
        assertEquals(3, bridge.versions.size)
    }

    @Test
    fun filtersAreAboutTheSongAndOpenTheVersionThatHasIt() {
        assertEquals(listOf("Black and White", "Zoo"), titles(list("", SongFilter.LOOPS)))
        assertEquals(listOf("Karma Police"), titles(list("", SongFilter.STEMS)))
        val sung = list("", SongFilter.TAKES)
        assertEquals(listOf("Zoo", "Black and White"), titles(sung).sortedDescending())
        assertEquals("bw2", sung.first { it.title == "Black and White" }.shown(playing = null).id)
        // Loops on one version and takes on another: the song has both.
        val both = list("", SongFilter.LOOPS, SongFilter.TAKES).first { it.title == "Black and White" }
        assertEquals("bw1", both.shown(playing = null).id)
        assertEquals(emptyList<String>(), titles(list("karma", SongFilter.LOOPS)))
    }

    @Test
    fun aFolderHasOnePlaceForEachSongWithAllItsVersions() {
        val places = library.entriesOf(library.folders.single())
        assertEquals(listOf("zoo", "bw2"), places.map { it.songId })
        assertEquals(listOf("Zoo", "Black and White"), places.map { it.group.title })
        // The same version as from the list, whichever was put in the folder.
        assertEquals("bw1", places[1].group.shown(playing = null).id)
    }

    @Test
    fun selectedFilesAreCountedAsSongs() {
        val files = library.songs.filter { it.id != "bw1" && it.id != "zoo" }
        assertEquals(listOf("Black and White", "Karma Police", "Àncora"), library.groupsOf(files).map { it.title })
        assertEquals(listOf("bw3", "bw2"), library.groupsOf(files)[0].versions.map { it.id })
    }

    @Test
    fun aSongIsNamedTheSameWhicheverItsVersion() {
        assertEquals("Black and White", library.titleOf(library.song("bw3")!!))
        assertEquals("Black and White", library.titleOf(library.song("bw2")!!))
        assertEquals("Karma Police", library.titleOf(library.song("karma")!!))
    }
}
