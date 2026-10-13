package it.michele.diapason

import it.michele.diapason.audio.separation.CpuCores
import org.junit.Assert.assertEquals
import org.junit.Test

class CpuCoresTest {

    private fun threads(vararg khz: Long) = CpuCores.threadsFor(khz.toList())

    @Test
    fun fourFastCoresAsOnTheTestedDevices() {
        // Galaxy Tab S7+ (Snapdragon 865+): 4 × 1.8 GHz, 3 × 2.42 GHz, 1 × 3.09 GHz.
        assertEquals(4, threads(1804800, 1804800, 1804800, 1804800, 2419200, 2419200, 2419200, 3091200))
        // Galaxy A52s (Snapdragon 778G): 4 × 1.9 GHz, 3 × 2.2 GHz, 1 × 2.4 GHz.
        assertEquals(4, threads(1900800, 1900800, 1900800, 1900800, 2208000, 2208000, 2208000, 2400000))
    }

    @Test
    fun onlyTheFastCoresWhenThereAreFewOfThem() {
        // Two fast cores and six slow ones (e.g. Helio G99, Exynos 1280).
        assertEquals(2, threads(2000000, 2000000, 2000000, 2000000, 2000000, 2000000, 2200000, 2200000))
    }

    @Test
    fun allAlikeUsesAllUpToFour() {
        assertEquals(4, threads(*LongArray(8) { 1800000 }))
        assertEquals(2, threads(1500000, 1500000))
    }

    @Test
    fun coresWithUnknownSpeedAreIgnored() {
        assertEquals(1, threads(1800000, 0, 2400000))
    }
}
