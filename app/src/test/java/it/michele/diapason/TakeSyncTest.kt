package it.michele.diapason

import it.michele.diapason.audio.recorder.TakeSync
import it.michele.diapason.library.Take
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Lining a take up with the song from clock readings. */
class TakeSyncTest {

    private val ms = 1_000_000L

    @Test
    fun songTimeIsTracedBackToWhenTheTakeStartWasHeard() {
        // At 10 s on the clock the listener hears 32.5 s into the song; the take began at 30 s.
        assertEquals(7_500 * ms, TakeSync.heardAtNanos(30_000, 10_000 * ms, 32_500, 1.0))
        // At half speed those 2.5 s of song took 5 s.
        assertEquals(5_000 * ms, TakeSync.heardAtNanos(30_000, 10_000 * ms, 32_500, 0.5))
    }

    @Test
    fun delayIsTheMedianOfTheLaterReadings() {
        val firstSample = 1_000 * ms
        // The first readings come while the player's clock settles; later ones agree around 1.3 s.
        val readings = listOf(1_000, 1_050, 1_100, 1_150, 1_299, 1_300, 1_301, 1_900, 1_300).map { it * ms }
        assertEquals(300L, TakeSync.offsetMs(firstSample, readings))
        assertEquals(299L..900L, TakeSync.settledRangeMs(firstSample, readings))
    }

    @Test
    fun nothingTrustworthyGivesNull() {
        assertNull(TakeSync.offsetMs(0, listOf(5 * ms)))
        assertNull(TakeSync.offsetMs(1_000 * ms, emptyList()))
        // The song heard before the microphone even started, or more than 2 s late.
        assertNull(TakeSync.offsetMs(1_000 * ms, listOf(900 * ms)))
        assertNull(TakeSync.offsetMs(1_000 * ms, listOf(3_500 * ms)))
    }

    private fun take(output: String, measured: Long?, at: Long, sharedBy: String = "") =
        Take(id = "$at", name = "", fileName = "", createdAt = at, withBase = true, output = output, measuredSyncMs = measured, sharedBy = sharedBy)

    @Test
    fun theUsualDelayIsTheMedianOfTheseHeadphonesOwnMeasurements() {
        val buds = "bluetooth:Buds"
        val takes = listOf(
            take(buds, 507, 1), take(buds, 474, 2), take(buds, 468, 3), take(buds, 625, 4), take(buds, 202, 5), take(buds, 520, 6),
            take(buds, null, 7), // not measured
            take("wired", 120, 8), // other headphones
            take(buds, 50, 9, sharedBy = "Marco"), // a friend's phone
        )
        assertEquals((474L + 507 + 1) / 2, TakeSync.usualMs(takes, buds))
        assertNull(TakeSync.usualMs(takes, "wired")) // one measurement is not enough
        assertNull(TakeSync.usualMs(takes, ""))
    }

    @Test
    fun aMeasurementFarFromTheUsualDelayIsNotTrusted() {
        assertEquals(520L, TakeSync.trustedMs(520, 491))
        assertEquals(491L, TakeSync.trustedMs(89, 491))
        assertEquals(491L, TakeSync.trustedMs(null, 491))
        assertEquals(89L, TakeSync.trustedMs(89, null))
        assertNull(TakeSync.trustedMs(null, null))
    }
}
