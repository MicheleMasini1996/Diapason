package it.michele.diapason

import it.michele.diapason.library.cleanTitle
import it.michele.diapason.library.titleKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TitleKeyTest {

    private fun same(a: String, b: String) = assertEquals("$a ~ $b", titleKey(a), titleKey(b))
    private fun different(a: String, b: String) = assertNotEquals("$a ≠ $b", titleKey(a), titleKey(b))

    @Test
    fun versionWordsAtTheEndAreIgnored() {
        same("Karma Police - Instrumental", "Karma Police")
        same("New-born - Instrumental", "New Born")
        same("The Journey Of A Human-instrumental", "The journey of a human")
        same("Black-and-white-full-band-senza-voci", "Black and White")
        same("Something-About-US-REP-senza-voce-maschile-v4", "Something About Us")
        same("Hallelujah (Live at Wembley)", "Hallelujah [Karaoke Version]")
        same("Creep - Remastered 2009", "Creep (feat. Somebody)")
        same("Ma chanson - version sans voix", "Ma Chanson")
    }

    @Test
    fun datesAndTrackNumbersAtTheStartAreIgnored() {
        same("23062026-Once-upon-a-love-full-band-senza-voce-maschile", "Once Upon a Love")
        same("17052026-La-Cité-des-Mirage-REP-senza-voce-maschile-v5", "La Cite des Mirage")
        same("2026-06-23 Once upon a love", "Once upon a love")
        same("03 - Karma Police", "Karma Police")
        same("Don't Stop Me Now", "Dont stop me now")
    }

    @Test
    fun wordsInsideTheTitleAreKept() {
        different("Live and Let Die", "And Let Die")
        different("No Woman No Cry", "Woman Cry")
        different("7 Rings", "Rings")
        different("Karma Police", "Paranoid Android")
        different("Voix 018", "Voix 019")
    }

    @Test
    fun cleanTitlesKeepTheOriginalLetters() {
        assertEquals("Once upon a love", cleanTitle("23062026-Once-upon-a-love-full-band-senza-voce-maschile"))
        assertEquals("La Cité des Mirage", cleanTitle("17052026-La-Cité-des-Mirage-REP-senza-voce-maschile-v5"))
        assertEquals("Karma Police", cleanTitle("Karma Police - Instrumental"))
        assertEquals("New-born", cleanTitle("New-born - Instrumental"))
        assertEquals("The Journey Of A Human", cleanTitle("The Journey Of A Human-instrumental"))
        assertEquals("Hallelujah", cleanTitle("Hallelujah (Live at Wembley)"))
        assertEquals("Don't Stop Me Now", cleanTitle("Don't Stop Me Now"))
        assertEquals("Voix 018", cleanTitle("Voix 018"))
        for (t in listOf("Something-About-US-REP-senza-voce-maschile-v4", "Creep - Remastered 2009", "03 - Karma Police")) {
            assertEquals(t, titleKey(t), titleKey(cleanTitle(t)))
        }
    }

    @Test
    fun aTitleOfOnlyVersionWordsIsKept() {
        assertEquals("instrumental", titleKey("Instrumental"))
        assertEquals("1999", titleKey("1999"))
        assertEquals("1999", titleKey("1999 - Remastered 2019"))
    }
}
