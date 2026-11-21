package it.michele.diapason

import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.piano.KeyboardLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which key a finger touches on the piano. */
class KeyboardLayoutTest {

    @Test
    fun aFullPianoHas52WhiteKeysFromA0ToC8() {
        assertEquals(52, KeyboardLayout.whiteCount)
        assertEquals(21, KeyboardLayout.whiteKeys.first())
        assertEquals(108, KeyboardLayout.whiteKeys.last())
        assertEquals(23f, KeyboardLayout.middleC)
    }

    @Test
    fun theFrontOfTheKeysIsAlwaysWhite() {
        assertEquals(60, KeyboardLayout.keyAt(23.5f, 0.9f)) // C4
        assertEquals(62, KeyboardLayout.keyAt(24.0f, 0.9f)) // D4, even under where C♯ is
        assertEquals(21, KeyboardLayout.keyAt(0.1f, 0.9f)) // A0
        assertEquals(108, KeyboardLayout.keyAt(51.9f, 0.9f)) // C8
    }

    @Test
    fun theBackHasTheBlackKeys() {
        assertEquals(61, KeyboardLayout.keyAt(24.0f, 0.3f)) // C♯4
        assertEquals(60, KeyboardLayout.keyAt(23.3f, 0.3f)) // C4, left of C♯4
        assertEquals(65, KeyboardLayout.keyAt(26.0f, 0.3f)) // between E and F there is no black key
        for (midi in KeyboardLayout.LOWEST..KeyboardLayout.HIGHEST) {
            if (NoteMath.isBlackKey(midi)) assertEquals(midi, KeyboardLayout.keyAt(KeyboardLayout.blackCenter(midi), 0.3f))
        }
    }

    @Test
    fun outsideTheKeyboardThereIsNoKey() {
        assertNull(KeyboardLayout.keyAt(-0.1f, 0.5f))
        assertNull(KeyboardLayout.keyAt(52f, 0.5f))
    }

    @Test
    fun theVisiblePartStaysWithinTheKeyboard() {
        assertEquals(4f, KeyboardLayout.clampCenter(0f, 8f))
        assertEquals(48f, KeyboardLayout.clampCenter(60f, 8f))
        assertEquals(27f, KeyboardLayout.clampCenter(27f, 8f))
        assertEquals(26f, KeyboardLayout.clampCenter(10f, 80f)) // wider than the piano: centred
    }
}
