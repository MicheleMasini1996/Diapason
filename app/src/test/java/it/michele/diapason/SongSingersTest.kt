package it.michele.diapason

import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Song
import it.michele.diapason.library.Library
import it.michele.diapason.library.Take
import it.michele.diapason.library.migrated
import it.michele.diapason.library.withSongSingersFound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    /** A track made to line up with the song (as in the band's "Black and White" package). */
    private fun track(id: String) = Take(
        id = id, name = id, fileName = "$id.flac", createdAt = 0, durationMs = 287_287,
        withBase = true, songPositionMs = 0, syncOffsetMs = 0,
    )

    /** A take sung on the phone: it starts where the user was, with a measured delay. */
    private fun sung(id: String) = Take(
        id = id, name = id, fileName = "$id.flac", createdAt = 0, durationMs = 200_000,
        withBase = true, songPositionMs = 30_000, syncOffsetMs = 180, measuredSyncMs = 180,
    )

    private val shared = Song(
        id = "bw", title = "Black and White", fileName = "bw.flac", addedAt = 0, durationMs = 287_287,
        takes = listOf(track("man"), track("woman"), sung("me")),
        voices = listOf(Song.ORIGINAL_VOICE, "man", "woman"),
    )

    @Test
    fun singerTracksAreRecognisedButNotTakesSungOnThePhone() {
        assertTrue(track("man").looksLikeSongTrack(287_287))
        assertFalse(sung("me").looksLikeSongTrack(287_287))
        // Even a whole-song take sung from the start has a delay.
        assertFalse(sung("me").copy(songPositionMs = 0, durationMs = 287_287).looksLikeSongTrack(287_287))
        // A track of another length is not this song's.
        assertFalse(track("man").looksLikeSongTrack(200_000))
    }

    @Test
    fun foundSingersTurnTheOriginalVoiceOff() {
        val found = shared.withSongSingersFound()
        assertEquals(listOf("man", "woman"), found.takes.filter { it.songSinger }.map { it.id })
        assertEquals(listOf("man", "woman"), found.voices)
    }

    @Test
    fun theLibraryLooksForSingersOnlyOnceSoAnUntickStays() {
        val first = Library(songs = listOf(shared)).migrated()
        assertTrue(first.songs[0].takes.first { it.id == "man" }.songSinger)
        val unticked = first.copy(songs = listOf(first.songs[0].copy(takes = first.songs[0].takes.map { it.copy(songSinger = false) })))
        assertFalse(unticked.migrated().songs[0].takes.any { it.songSinger })
    }
}
