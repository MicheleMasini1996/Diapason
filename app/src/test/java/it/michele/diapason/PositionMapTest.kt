package it.michele.diapason

import it.michele.diapason.audio.player.PositionMap
import org.junit.Assert.assertEquals
import org.junit.Test

class PositionMapTest {

    @Test
    fun constantSpeedScalesLinearly() {
        val map = PositionMap().apply { reset(0.5) }
        assertEquals(0.0, map.inputAt(0.0), 1e-9)
        assertEquals(500.0, map.inputAt(1000.0), 1e-9)
    }

    @Test
    fun speedChangeKeepsPositionContinuous() {
        val map = PositionMap().apply { reset(1.0) }
        map.changeSpeed(1000.0, 0.5)
        assertEquals(1000.0, map.inputAt(1000.0), 1e-9)
        assertEquals(1250.0, map.inputAt(1500.0), 1e-9)
        // Earlier output still maps with the old speed.
        assertEquals(800.0, map.inputAt(800.0), 1e-9)
    }

    @Test
    fun anchorResynchronisesAndDropsLaterKnees() {
        val map = PositionMap().apply { reset(1.0) }
        map.changeSpeed(2000.0, 0.5)
        map.anchor(1500.0, 1490.0, 1.0)
        assertEquals(1490.0, map.inputAt(1500.0), 1e-9)
        assertEquals(1990.0, map.inputAt(2000.0), 1e-9)
    }
}
