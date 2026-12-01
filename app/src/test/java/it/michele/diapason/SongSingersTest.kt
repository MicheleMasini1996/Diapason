package it.michele.diapason

import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import org.junit.Assert.assertEquals
import org.junit.Test

/** The song's own singers on tracks of their own, and the original voice that holds them all. */
class SongSingersTest {

    private fun take(id: String, singer: Boolean) = Take(id = id, name = id, fileName = "$id.flac", createdAt = 0, withBase = true, songSinger = singer)

    private val song = Song(
        id = "s", title = "Black and White", fileName = "s.flac", addedAt = 0,
        takes = listOf(take("man", true), take("woman", true), take("me", false)),
    )

    @Test
    fun theOriginalVoiceAndTheSingersExcludeEachOther() {
        assertEquals(setOf("man", "woman"), song.voicesExcludedBy(Song.ORIGINAL_VOICE))
        assertEquals(setOf(Song.ORIGINAL_VOICE), song.voicesExcludedBy("man"))
        // The user's own take is sung over the song: it goes with anything.
        assertEquals(emptySet<String>(), song.voicesExcludedBy("me"))
    }

    @Test
    fun aSongWithoutSingersExcludesNothing() {
        val plain = song.copy(takes = song.takes.map { it.copy(songSinger = false) })
        assertEquals(emptySet<String>(), plain.voicesExcludedBy(Song.ORIGINAL_VOICE))
        assertEquals(emptySet<String>(), plain.voicesExcludedBy("man"))
    }

    @Test
    fun theFocusSkipsAVoiceTurnedDownToZero() {
        val both = PlayerUiState(hasStems = true, voices = listOf("woman", "man"))
        assertEquals("man", both.focusVoice)
        assertEquals("woman", both.copy(voiceBalance = mapOf("man" to 0f)).focusVoice)
        // All silent: still the last one, so the graph has something to show.
        assertEquals("man", both.copy(voiceBalance = mapOf("man" to 0f, "woman" to 0f)).focusVoice)
    }
}
