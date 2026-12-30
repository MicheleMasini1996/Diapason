package it.michele.diapason

import it.michele.diapason.ui.library.SheetPlaces
import it.michele.diapason.ui.library.SheetView
import it.michele.diapason.ui.library.clampLeft
import it.michele.diapason.ui.library.writtenAcross
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Enlarging lyrics and chords: what is under the fingers stays there, and the writing is found on the page. */
class SheetZoomTest {
    /** Three A4 pages on a phone's screen. */
    private val places = SheetPlaces(listOf(1.415f, 1.415f, 1.415f), gap = 21, screenWidth = 1080, screenHeight = 1600)

    private fun assertStays(view: SheetView, x: Float, y: Float, zoom: Float) {
        val point = places.pointAt(view, x, y)
        val after = places.pointAt(places.viewWith(point, x, y, zoom), x, y)
        assertEquals(point.page, after.page)
        assertEquals(point.across, after.across, 0.001f)
        assertEquals(point.down, after.down, 0.001f)
    }

    @Test
    fun whatIsUnderTheFingersStaysThere() {
        assertStays(SheetView(1f, 0f, page = 0, offset = 0f), x = 378f, y = 885f, zoom = 2.5f)
        assertStays(SheetView(1f, 0f, page = 0, offset = 700f), x = 900f, y = 300f, zoom = 4f)
        assertStays(SheetView(2f, 0.3f, page = 1, offset = 1200f), x = 200f, y = 1400f, zoom = 1.7f)
    }

    @Test
    fun aPointOnTheNextPageStaysToo() {
        // The end of the first page is on the screen and the fingers are on the second one.
        assertStays(SheetView(1f, 0f, page = 0, offset = 1300f), x = 500f, y = 900f, zoom = 3f)
        // Made smaller again, the first page comes back above it.
        assertStays(SheetView(3f, 0.2f, page = 1, offset = 100f), x = 500f, y = 900f, zoom = 1.5f)
    }

    @Test
    fun theFingersCanAlsoMoveThePage() {
        val point = places.pointAt(SheetView(1f, 0f, 0, 400f), 500f, 800f)
        val moved = places.pointAt(places.viewWith(point, 300f, 500f, 2f), 300f, 500f)
        assertEquals(point.across, moved.across, 0.001f)
        assertEquals(point.down, moved.down, 0.001f)
    }

    @Test
    fun oneFingerMovesThePageBothWaysAtOnce() {
        val view = SheetView(2f, 0.3f, 0, 900f)
        val moved = places.viewWith(places.pointAt(view, 500f, 800f), 400f, 1000f, 2f)
        assertEquals(0.3f + 100f / 2160, moved.left, 0.001f)
        assertEquals(700f, moved.offset, 0.1f)
        assertFalse(moved.stopped)
    }

    @Test
    fun atAnEdgeThePageStopsAndTheOtherWayGoesOn() {
        // At the top left corner: down and to the right there is nothing more, up there is.
        val corner = SheetView(2f, 0f, 0, 0f)
        val point = places.pointAt(corner, 500f, 800f)
        assertEquals(SheetView(2f, 0f, 0, 0f, stopped = true), places.viewWith(point, 700f, 900f, 2f))
        assertEquals(SheetView(2f, 0f, 0, 300f, stopped = true), places.viewWith(point, 700f, 500f, 2f))
        // At the end of the last page: its bottom is at the bottom of the screen.
        val end = places.viewWith(places.pointAt(SheetView(2f, 0.5f, 2, 1000f), 500f, 800f), 500f, -2000f, 2f)
        assertEquals(SheetView(2f, 0.5f, 2, 3056f - 1600, stopped = true), end)
        // Nothing to move on a page that is all on the screen.
        assertEquals(0f, SheetPlaces(listOf(1.4f), 21, 1080, 1600).viewWith(point, 500f, 300f, 1f).offset, 0f)
    }

    @Test
    fun aSlowFingerAlongAnEdgeStillMovesThePage() {
        // A third of a pixel at a time, pushing a little against the left side as well.
        var view = SheetView(2f, 0f, 0, 900f)
        var point = places.pointAt(view, 500f, 800f)
        for (i in 1..100) {
            val x = 500f + i * 0.1f
            val y = 800f - i * 0.3f
            view = places.viewWith(point, x, y, 2f)
            if (view.stopped) point = places.pointAt(view, x, y)
        }
        assertEquals(930f, view.offset, 0.1f)
    }

    @Test
    fun theWholePageHasNoGapAtItsSidesOrAboveIt() {
        val view = places.viewWith(places.pointAt(SheetView(3f, 0.6f, 0, 50f), 900f, 700f), 900f, 700f, 1f)
        assertEquals(SheetView(1f, 0f, 0, 0f), view.copy(stopped = false))
        assertEquals(0.5f, clampLeft(0.9f, 2f), 0.001f)
        assertEquals(0f, clampLeft(-0.1f, 2f), 0.001f)
    }

    /** A page 200 pixels wide: [paper] everywhere, and [ink] where [written] says. */
    private fun page(paper: Int, ink: Int, written: (x: Int, y: Int) -> Boolean): IntArray =
        IntArray(200 * 280) { i -> grey(if (written(i % 200, i / 200)) ink else paper) }

    private fun grey(level: Int) = (0xff shl 24) or (level shl 16) or (level shl 8) or level

    @Test
    fun theWritingIsFoundOnTheHalfPageItCovers() {
        val pixels = page(paper = 255, ink = 40) { x, y -> x in 14..102 && y % 14 in 0..5 && y > 20 }
        val writing = writtenAcross(pixels, 200)!!
        assertEquals(14 / 200f, writing.start, 0.001f)
        assertEquals(103 / 200f, writing.endInclusive, 0.001f)
    }

    @Test
    fun squaredPaperIsNotWriting() {
        val pixels = page(paper = 255, ink = 40) { x, y -> x in 14..102 && y % 14 in 0..5 && y > 20 }
        for (i in pixels.indices) if (pixels[i] == grey(255) && (i % 200 % 10 == 0 || i / 200 % 10 == 0)) pixels[i] = grey(219)
        val writing = writtenAcross(pixels, 200)!!
        assertEquals(14 / 200f, writing.start, 0.001f)
        assertEquals(103 / 200f, writing.endInclusive, 0.001f)
    }

    @Test
    fun whiteWritingOnBlackIsFoundAndDustIsNot() {
        val pixels = page(paper = 10, ink = 235) { x, y -> x in 50..150 && y in 60..70 }
        pixels[100 * 200 + 3] = grey(235)
        val writing = writtenAcross(pixels, 200)!!
        assertEquals(50 / 200f, writing.start, 0.001f)
        assertEquals(151 / 200f, writing.endInclusive, 0.001f)
    }

    @Test
    fun anEmptyPageHasNoWriting() {
        assertNull(writtenAcross(page(paper = 250, ink = 0) { _, _ -> false }, 200))
    }
}
