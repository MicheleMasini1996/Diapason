package it.michele.diapason.ui.piano

import it.michele.diapason.audio.pitch.NoteMath
import kotlin.math.abs
import kotlin.math.floor

/**
 * Where the keys of a full piano (A0 to C8, 88 keys) are. Positions are in widths of a white key
 * from the left end of the keyboard; depth goes from 0 (back of the key) to 1 (front).
 */
object KeyboardLayout {

    const val LOWEST = 21
    const val HIGHEST = 108

    /** The 52 white keys, from left to right. */
    val whiteKeys: IntArray = (LOWEST..HIGHEST).filter { !NoteMath.isBlackKey(it) }.toIntArray()
    val whiteCount: Int = whiteKeys.size

    const val BLACK_WIDTH = 0.58f

    /** Black keys cover the back part of the keyboard. */
    const val BLACK_DEPTH = 0.62f

    /** Index of the white key [midi], or of the white key just left of a black key. */
    fun whiteIndex(midi: Int): Int {
        var i = 0
        while (i + 1 < whiteCount && whiteKeys[i + 1] <= midi) i++
        return i
    }

    /**
     * Centre of a black key. Like on a real piano they are not exactly between the white keys:
     * in each group they lean away from the middle of the group.
     */
    fun blackCenter(midi: Int): Float = whiteIndex(midi) + 1 + when (Math.floorMod(midi, 12)) {
        1 -> -0.1f // C♯
        3 -> 0.1f // D♯
        6 -> -0.12f // F♯
        10 -> 0.12f // A♯
        else -> 0f // G♯
    }

    /** The key under a finger at position [x] and [depth], or null outside the keyboard. */
    fun keyAt(x: Float, depth: Float): Int? {
        if (x < 0 || x >= whiteCount) return null
        val white = floor(x).toInt()
        if (depth < BLACK_DEPTH) {
            val midi = whiteKeys[white]
            for (black in intArrayOf(midi - 1, midi + 1)) {
                if (black in LOWEST..HIGHEST && NoteMath.isBlackKey(black) && abs(x - blackCenter(black)) <= BLACK_WIDTH / 2) {
                    return black
                }
            }
        }
        return whiteKeys[white]
    }

    /** [center] moved so that [visible] white keys around it stay within the keyboard. */
    fun clampCenter(center: Float, visible: Float): Float {
        val half = (visible / 2).coerceAtMost(whiteCount / 2f)
        return center.coerceIn(half, whiteCount - half)
    }

    /** Position of middle C (C4) on the keyboard. */
    val middleC: Float get() = whiteIndex(60).toFloat()
}
