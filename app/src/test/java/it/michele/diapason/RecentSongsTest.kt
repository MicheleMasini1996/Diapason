package it.michele.diapason

import it.michele.diapason.library.Song
import it.michele.diapason.library.recentFirst
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "Recent" order of the song list: played or added last, first. */
class RecentSongsTest {

    private fun song(id: String, addedAt: Long, lastPlayedAt: Long = 0) =
        Song(id = id, title = id, fileName = "$id.mp3", addedAt = addedAt, lastPlayedAt = lastPlayedAt)

    private fun order(vararg songs: Song) = songs.sortedWith(recentFirst).map { it.id }

    @Test
    fun aSongJustImportedComesFirst() {
        assertEquals(
            listOf("new", "played", "older"),
            order(song("older", addedAt = 1, lastPlayedAt = 50), song("played", addedAt = 2, lastPlayedAt = 90), song("new", addedAt = 100)),
        )
    }

    @Test
    fun playingASongBringsItBackToTheTop() {
        assertEquals(listOf("old", "new"), order(song("new", addedAt = 100), song("old", addedAt = 1, lastPlayedAt = 200)))
    }

    @Test
    fun songsNeverPlayedAreInTheOrderTheyWereAdded() {
        assertEquals(listOf("c", "b", "a"), order(song("a", addedAt = 1), song("c", addedAt = 3), song("b", addedAt = 2)))
    }
}
