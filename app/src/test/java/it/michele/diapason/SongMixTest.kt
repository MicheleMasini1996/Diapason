package it.michele.diapason

import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.audio.player.SongMix
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.library.stepCents
import it.michele.diapason.ui.library.stepSpeed
import it.michele.diapason.ui.library.voicesInView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What is heard on a song's page: the voices with their volumes, the base, the voice followed. */
class SongMixTest {

    private val original = Song.ORIGINAL_VOICE

    private fun take(id: String) = Take(id = id, name = id, fileName = "$id.flac", createdAt = 0, withBase = true)

    private val song = Song(id = "s", title = "Luna storta", fileName = "s.flac", addedAt = 0, takes = listOf(take("one"), take("two")))

    private val both = PlayerUiState(hasStems = true, voices = listOf(original, "one"))

    @Test
    fun anOlderSongSoundsAsItWasLeft() {
        // Before 2.9: all the voices at 50 %, and among them one at half.
        val old = song.copy(voiceVolume = 0.5f, voiceBalance = mapOf("one" to 0.5f))
        assertEquals(mapOf(original to 0.5f, "one" to 0.25f, "two" to 0.5f), old.ownVoiceVolumes)
        // At full, or with only the base heard, there is nothing to share out.
        assertEquals(mapOf("one" to 0.5f), old.copy(voiceVolume = 1f).ownVoiceVolumes)
        assertEquals(mapOf("one" to 0.5f), old.copy(voiceVolume = 0f).ownVoiceVolumes)
    }

    @Test
    fun theMixSaysWhatIsHeard() {
        assertEquals(SongMix.ALL, both.mix)
        assertEquals(SongMix.BASE_ONLY, both.copy(voiceVolume = 0f).mix)
        assertEquals(SongMix.VOICES_ONLY, both.copy(baseVolume = 0f).mix)
        // No voice on, or every one at 0 %: only the base is heard, whatever was chosen.
        assertEquals(SongMix.BASE_ONLY, both.copy(voices = emptyList()).mix)
        assertEquals(SongMix.BASE_ONLY, both.copy(voiceBalance = mapOf(original to 0f, "one" to 0f)).mix)
        // In a song in one piece the original voice is not a voice of its own.
        assertEquals(SongMix.BASE_ONLY, both.copy(hasStems = false, voices = listOf(original)).mix)
    }

    @Test
    fun everyMixAskedForIsTheOneHeard() {
        val states = listOf(
            both,
            both.copy(voiceVolume = 0f),
            both.copy(baseVolume = 0f),
            both.copy(voiceBalance = mapOf(original to 0f, "one" to 0f)),
            both.copy(voiceVolume = 0f, baseVolume = 0f),
        )
        for (state in states) for (mix in SongMix.entries) assertEquals(mix, state.withMix(mix).mix)
    }

    @Test
    fun allBringsBackTheSameVoicesAndTheBaseAsItWas() {
        val quietBase = both.copy(baseVolume = 0.4f, voiceBalance = mapOf("one" to 0.7f))
        assertEquals(quietBase, quietBase.withMix(SongMix.BASE_ONLY).withMix(SongMix.ALL))
        assertEquals(quietBase, quietBase.withMix(SongMix.VOICES_ONLY).withMix(SongMix.ALL, base = 0.4f))
    }

    @Test
    fun aVoiceTurnedOnIsAlwaysHeard() {
        // It was at 0 %.
        val silent = both.copy(voices = listOf(original), voiceBalance = mapOf("one" to 0f)).withVoice("one", true)
        assertEquals(listOf(original, "one"), silent.audibleVoices)
        assertEquals(1f, silent.balanceOf("one"))
        // Only the base was heard: this voice comes on, not the ones whose ticks looked off.
        val alone = both.copy(voiceVolume = 0f).withVoice("two", true)
        assertEquals(listOf("two"), alone.audibleVoices)
        assertEquals(SongMix.ALL, alone.mix)
        // Its own volume stays.
        assertEquals(0.3f, both.copy(voiceBalance = mapOf("two" to 0.3f)).withVoice("two", true).balanceOf("two"))
    }

    @Test
    fun aVoiceTurnedOnTurnsOffTheOnesItExcludes() {
        assertEquals(listOf("one"), both.withVoice("one", true, excluded = setOf(original)).voices)
        assertEquals(listOf(original), both.withVoice("one", false).voices)
    }

    @Test
    fun theVoicePickedIsFollowedAlsoWhenItIsOff() {
        assertEquals("one", both.focusVoice)
        val picked = both.copy(followed = "two")
        assertEquals("two", picked.focusVoice)
        // Turning a voice on is also a way to pick it; turning off the one picked lets it go.
        assertEquals("one", picked.withVoice("one", true).focusVoice)
        assertEquals("one", picked.withVoice("two", false).focusVoice)
        assertEquals("two", picked.withVoice("one", false).focusVoice)
        // The original voice is not there any more once the separation is deleted.
        assertEquals("one", both.copy(hasStems = false, followed = original).focusVoice)
        assertNull(PlayerUiState(hasStems = true, voices = emptyList()).focusVoice)
    }

    @Test
    fun theGuideOfARecordingIsHeardAsInThePlayer() {
        val state = both.copy(voiceBalance = mapOf(original to 0.6f, "one" to 0.3f, "two" to 0f))
        val guide = listOf(original, "one")
        // One volume for the guide, and the voices against each other: together, the same sound.
        assertEquals(0.6f, state.guideVolume(guide))
        assertEquals(1f, state.guideBalance(guide).getValue(original))
        assertEquals(0.5f, state.guideBalance(guide).getValue("one"), 1e-6f)
        // A voice at 0 % picked as the guide is heard.
        assertEquals(1f, state.guideVolume(listOf("two")))
        assertEquals(mapOf("two" to 1f), state.guideBalance(listOf("two")))
        assertEquals(1f, state.guideVolume(emptyList()))
    }

    @Test
    fun withManyTakesTheOnesHeardAndTheNewestAreInView() {
        val voices = listOf(original) + (9 downTo 1).map { "t$it" }
        assertEquals(listOf(original, "t9", "t8", "t7", "t6", "t2"), voicesInView(voices, always = setOf(original, "t2")))
        // All those heard stay in view, even when they are more than the rows.
        val heard = voices.toSet() - "t9"
        assertEquals(voices - "t9", voicesInView(voices, always = heard))
        assertEquals(voices.take(6), voicesInView(voices.take(6), always = emptySet()))
    }

    @Test
    fun theStepsGoToRoundNumbers() {
        assertEquals(0.75, stepSpeed(0.73, +1), 0.0)
        assertEquals(0.70, stepSpeed(0.73, -1), 0.0)
        assertEquals(0.80, stepSpeed(0.75, +1), 0.0)
        assertEquals(listOf(5, 5, 0, 0, -5), listOf(0, 3, -3, -5, -8).map { stepCents(it, +1) })
        assertEquals(listOf(-5, 0, -5, 0, 5), listOf(0, 3, -3, 5, 8).map { stepCents(it, -1) })
        assertEquals(50, stepCents(50, +1))
        assertEquals(-50, stepCents(-50, -1))
    }
}
