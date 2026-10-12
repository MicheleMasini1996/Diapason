package it.michele.diapason

import it.michele.diapason.library.dateInName
import it.michele.diapason.library.dateInTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class VersionDateTest {

    @Test
    fun datesInTheUsersFileNames() {
        assertEquals(LocalDate.of(2026, 6, 23), dateInName("23062026-Black-and-white-full-band-senza-voci.mp3"))
        assertEquals(LocalDate.of(2026, 5, 17), dateInName("17052026-Something-About-US-REP-senza-voce-maschile-v4.mp3"))
    }

    @Test
    fun otherCommonWritings() {
        assertEquals(LocalDate.of(2026, 6, 23), dateInName("2026-06-23 prova.m4a"))
        assertEquals(LocalDate.of(2026, 6, 23), dateInName("20260623_rehearsal.wav"))
        assertEquals(LocalDate.of(2026, 6, 23), dateInName("Song 23.06.2026.flac"))
        assertEquals(LocalDate.of(2025, 12, 1), dateInName("Concert_01_12_2025"))
    }

    @Test
    fun noDate() {
        assertNull(dateInName("Voix 018.m4a"))
        assertNull(dateInName("Karma Police - Instrumental.wav"))
        assertNull(dateInName("1999.mp3"))
        assertNull(dateInName("31022026-impossible")) // 31 February
        assertNull(dateInName("track 123456789"))
    }

    @Test
    fun recorderDatesInsideFiles() {
        assertEquals(1791398377000L, dateInTag("20261007T183937.000Z"))
        assertNull(dateInTag("2019"))
        assertNull(dateInTag("19040101T000000.000Z")) // "no date" in MP4 files
        assertNull(dateInTag(null))
    }
}
