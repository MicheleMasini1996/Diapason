package it.michele.diapason

import it.michele.diapason.library.Cuts
import it.michele.diapason.library.SoftCut
import it.michele.diapason.library.TrimRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CutsTest {

    private fun r(a: Long, b: Long) = TrimRange(a, b)

    @Test
    fun overlappingPartsAreJoinedAndSorted() {
        val parts = Cuts.normalize(listOf(r(5_000, 6_000), r(1_000, 2_000), r(1_500, 3_000), r(6_020, 7_000)), 10_000)
        // 6_000..6_020 is too short to keep: joined.
        assertEquals(listOf(r(1_000, 3_000), r(5_000, 7_000)), parts)
    }

    @Test
    fun partsStayInsideTheFileAndTinyOnesGo() {
        assertEquals(listOf(r(0, 1_000), r(9_000, 10_000)), Cuts.normalize(listOf(r(20, 1_000), r(9_000, 12_000), r(4_000, 4_010)), 10_000))
    }

    @Test
    fun startEndAndMiddleTogether() {
        assertEquals(listOf(r(0, 2_000), r(4_000, 5_000), r(8_000, 10_000)), Cuts.removed(2_000, 8_000, listOf(r(4_000, 5_000)), 10_000))
        // Length unknown: the end runs to the end, whatever it is.
        assertEquals(listOf(r(8_000, Cuts.END)), Cuts.removed(0, 8_000, emptyList(), 0))
    }

    @Test
    fun keptIsWhatIsLeft() {
        assertEquals(listOf(r(2_000, 4_000), r(5_000, 8_000)), Cuts.kept(listOf(r(0, 2_000), r(4_000, 5_000), r(8_000, 10_000)), 10_000))
        assertEquals(listOf(r(0, 10_000)), Cuts.kept(emptyList(), 10_000))
    }

    @Test
    fun timesMoveBackByWhatIsRemovedBefore() {
        val removed = listOf(r(0, 2_000), r(4_000, 5_000))
        assertEquals(0, Cuts.map(2_000, removed))
        assertEquals(1_500, Cuts.map(3_500, removed))
        assertEquals(2_000, Cuts.map(4_500, removed)) // inside: at the join
        assertEquals(2_000, Cuts.map(5_000, removed))
        assertEquals(5_000, Cuts.map(8_000, removed))
        assertEquals(0, Cuts.map(500, removed))
    }

    @Test
    fun softCutPutsStartAndEndAside() {
        assertEquals(SoftCut(2_000, 8_000, listOf(r(4_000, 5_000))), Cuts.asSoftCut(listOf(r(0, 2_000), r(4_000, 5_000), r(8_000, 10_000)), 10_000))
        assertEquals(SoftCut(0, 0, listOf(r(4_000, 5_000))), Cuts.asSoftCut(listOf(r(4_000, 5_000)), 10_000))
    }

    @Test
    fun piecesBetweenSplits() {
        assertEquals(listOf(r(0, 3_000), r(3_000, 7_000), r(7_000, 10_000)), Cuts.pieces(listOf(7_000, 3_000, 0, 10_000), 10_000))
        val removed = listOf(r(0, 1_000), r(2_500, 3_500), r(9_000, 10_000))
        assertEquals(listOf(r(1_000, 2_500)), Cuts.keptIn(r(0, 3_000), removed))
        assertEquals(listOf(r(3_500, 7_000)), Cuts.keptIn(r(3_000, 7_000), removed))
        assertEquals(listOf(r(0, 500)), Cuts.removedIn(r(3_000, 7_000), removed))
    }

    @Test
    fun skipGoesToTheEndOfTheRemovedPart() {
        val removed = listOf(r(4_000, 5_000))
        assertEquals(5_000, Cuts.skip(4_200, removed))
        assertEquals(3_000, Cuts.skip(3_000, removed))
        assertNull(Cuts.partAt(5_000, removed))
    }
}
