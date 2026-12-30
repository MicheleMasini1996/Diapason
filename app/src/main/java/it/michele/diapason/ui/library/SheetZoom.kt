package it.michele.diapason.ui.library

import kotlin.math.abs
import kotlin.math.roundToInt

/** A place on a document: how far across and down (0..1) one of its pages. */
internal data class SheetPoint(val page: Int, val across: Float, val down: Float)

/**
 * The part of a document on the screen: the pages are [zoom] times as wide as the screen, seen
 * from [left] (a share of their width), and the screen starts [offset] pixels down [page].
 * [stopped]: the page should have gone further, but there is nothing more past its edge.
 */
internal data class SheetView(val zoom: Float, val left: Float, val page: Int, val offset: Float, val stopped: Boolean = false)

/**
 * Where the pages of a document are: one under the other, [gap] pixels apart, each as high as its
 * [ratios] (height / width) says. Tells which view keeps a point of the page where it is on the
 * screen while the page grows or moves. Plain numbers, so it is tested on the PC.
 */
internal class SheetPlaces(private val ratios: List<Float>, private val gap: Int, private val screenWidth: Int, private val screenHeight: Int) {
    fun width(zoom: Float): Int = (screenWidth * zoom).roundToInt()

    private fun height(page: Int, zoom: Float): Int = (width(zoom) * ratios[page]).roundToInt()

    /** What [view] shows at a point of the screen. */
    fun pointAt(view: SheetView, x: Float, y: Float): SheetPoint {
        var page = view.page
        var down = view.offset + y
        while (page < ratios.lastIndex && down >= height(page, view.zoom) + gap) {
            down -= height(page, view.zoom) + gap
            page++
        }
        return SheetPoint(page, view.left + x / width(view.zoom), down / height(page, view.zoom))
    }

    /** The view at [zoom] with [point] at that place of the screen, or as near as the page's edges allow. */
    fun viewWith(point: SheetPoint, x: Float, y: Float, zoom: Float): SheetView {
        var page = point.page
        val wanted = point.down * height(page, zoom) - y
        val rest = (page..ratios.lastIndex).sumOf { height(it, zoom) + gap } - gap
        var offset = minOf(wanted, (rest - screenHeight).toFloat())
        var stopped = offset < wanted
        while (offset < 0 && page > 0) {
            page--
            offset += height(page, zoom) + gap
        }
        if (offset < 0) {
            offset = 0f
            stopped = true
        }
        val across = point.across - x / width(zoom)
        val left = clampLeft(across, zoom)
        return SheetView(zoom, left, page, offset, stopped || left != across)
    }
}

/** The page never leaves a gap at its sides. */
internal fun clampLeft(left: Float, zoom: Float): Float = left.coerceIn(0f, (1 - 1 / zoom).coerceAtLeast(0f))

/**
 * Where the writing starts and ends across a page (0..1 of its width), or null on an empty page.
 * The paper is the most common lightness of the [pixels] (ARGB, row after row). Writing is much
 * darker, or much lighter on black: the pale lines of squared paper do not count.
 */
internal fun writtenAcross(pixels: IntArray, width: Int): ClosedFloatingPointRange<Float>? {
    fun light(p: Int) = ((p shr 16 and 0xff) * 3 + (p shr 8 and 0xff) * 6 + (p and 0xff)) / 10
    val levels = IntArray(16)
    for (p in pixels) levels[light(p) / 16]++
    val paper = levels.indices.maxBy { levels[it] } * 16 + 8
    val written = IntArray(width)
    for (i in pixels.indices) if (abs(light(pixels[i]) - paper) > 80) written[i % width]++
    // One dot alone is dust.
    val first = written.indexOfFirst { it > 1 }
    if (first < 0) return null
    return first.toFloat() / width..(written.indexOfLast { it > 1 } + 1f) / width
}
