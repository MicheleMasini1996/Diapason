package it.michele.diapason.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.michele.diapason.library.Cuts
import it.michele.diapason.audio.analysis.SungNote
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.library.Take
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.formatCents
import it.michele.diapason.ui.tuner.intonationOf
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** A pitch curve over time: seconds → MIDI number (NaN = silence). */
interface PitchCurve {
    /** Calls [point] for every sample with time in [startSec, endSec], in time order. */
    fun points(startSec: Double, endSec: Double, point: (seconds: Double, midi: Float) -> Unit)
}

/**
 * The notes of a recording, compared with the A at [a4] (the band's, or the Settings' one).
 * [semitones] moves them, e.g. to follow a song transposed in the player.
 */
class TrackCurve(private val track: PitchTrack, private val a4: Double, private val semitones: Double = 0.0) : PitchCurve {
    override fun points(startSec: Double, endSec: Double, point: (Double, Float) -> Unit) {
        val hop = track.hopSeconds
        val from = (startSec / hop).toInt().coerceAtLeast(0)
        val to = ceil(endSec / hop).toInt().coerceAtMost(track.hz.size - 1)
        for (i in from..to) {
            val hz = track.hz[i]
            point(i * hop, if (hz.isNaN()) Float.NaN else (NoteMath.frequencyToMidi(hz.toDouble(), a4) + semitones).toFloat())
        }
    }
}

/** Median pitch around [seconds] (for the vertical position of the graph). */
fun PitchCurve.medianAround(seconds: Double, spanSeconds: Double = 2.5): Float? {
    val values = ArrayList<Float>()
    points(seconds - spanSeconds, seconds + spanSeconds) { _, m -> if (!m.isNaN()) values.add(m) }
    if (values.size < 10) return null
    values.sort()
    return values[values.size / 2]
}

/**
 * The notes of a take shown in song time, in the song's original key plus [shift] semitones
 * (e.g. the player's transposition), compared with the base's A at [a4]. Only the kept part of
 * the take is shown.
 */
class TakeCurve(private val track: PitchTrack, private val take: Take, private val a4: Double, private val shift: Double = 0.0) : PitchCurve {
    override fun points(startSec: Double, endSec: Double, point: (Double, Float) -> Unit) {
        val start = take.songPositionMs / 1000.0
        val offset = take.syncOffsetMs / 1000.0
        fun takeTime(songSeconds: Double) = offset + (songSeconds - start) / take.speed
        val keepFrom = take.trimStartMs / 1000.0
        val keepTo = if (take.trimEndMs > 0) take.trimEndMs / 1000.0 else Double.MAX_VALUE
        val hop = track.hopSeconds
        val from = (maxOf(takeTime(startSec), keepFrom) / hop).toInt().coerceAtLeast(0)
        val to = ceil(minOf(takeTime(endSec), keepTo) / hop).toInt().coerceAtMost(track.hz.size - 1)
        val move = shift - (take.semitones + take.cents / 100.0)
        for (i in from..to) {
            // Pieces cut in the middle of the take are not shown either.
            val hz = if (take.cuts.isNotEmpty() && Cuts.isRemoved((i * hop * 1000).toLong(), take.cuts)) Float.NaN else track.hz[i]
            val songTime = start + (i * hop - offset) * take.speed
            point(songTime, if (hz.isNaN()) Float.NaN else (NoteMath.frequencyToMidi(hz.toDouble(), a4) + move).toFloat())
        }
    }
}

/** Remembers the vertical position between frames so the view glides instead of jumping. */
private class GraphCamera {
    var center = Float.NaN
    var span = Float.NaN
}

/**
 * Piano-roll view of a voice: one horizontal lane per semitone with the note names on the left,
 * the pitch as a line coloured by intonation. Used live (newest sound at the right edge) and for
 * recordings (a playhead line; what comes next is visible on its right).
 *
 * Everything is read inside the drawing code, so the graph can redraw every frame without
 * recomposing the screen.
 */
@Composable
fun NoteLanesGraph(
    curve: PitchCurve,
    /** Visible time range in seconds. */
    window: () -> ClosedFloatingPointRange<Double>,
    /** Where to centre vertically (median pitch of the relevant moment), or null. */
    centerHint: () -> Float?,
    format: NoteFormat,
    tolerance: Int,
    modifier: Modifier = Modifier,
    /** Position of the playback line, or null in live mode. */
    playhead: (() -> Double)? = null,
    target: Int? = null,
    onPickNote: ((Int) -> Unit)? = null,
    /** Colour of each point (e.g. red outside the key); by default, how close to its note. */
    colorOf: ((seconds: Double, midi: Float) -> Color)? = null,
    /** Notes of the key at the moment shown (12 flags from C), tinted in the lanes. */
    scale: (() -> BooleanArray?)? = null,
    /** Semitones visible at once (more when much time is shown). */
    span: () -> Float = { SPAN },
    /** A held note to point out, with its name and how far off it is (e.g. the one tapped). */
    marked: (() -> SungNote?)? = null,
    /** Other voices heard at the same time (e.g. a second singer), drawn thin and grey behind [curve]. */
    others: List<PitchCurve> = emptyList(),
) {
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val camera = remember { GraphCamera() }
    val labelStyle = TextStyle(fontSize = 11.sp, color = Palette.TextDim)
    val labelStyleStrong = TextStyle(fontSize = 11.sp, color = Palette.Text, fontWeight = FontWeight.Bold)
    val markStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold)

    Canvas(
        modifier
            .clipToBounds()
            .pointerInput(onPickNote) {
                if (onPickNote == null) return@pointerInput
                detectTapGestures { pos ->
                    val center = camera.center.takeIf { !it.isNaN() } ?: return@detectTapGestures
                    val visible = camera.span.takeIf { !it.isNaN() } ?: SPAN
                    val laneH = size.height / visible
                    onPickNote((center - visible / 2 + (size.height - pos.y) / laneH).roundToInt())
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val labelW = 48.dp.toPx()
        val plotW = w - labelW
        val range = window()
        val start = range.start
        val length = (range.endInclusive - range.start).coerceAtLeast(0.001)
        fun x(t: Double) = labelW + ((t - start) / length * plotW).toFloat()

        // Vertical position: around the relevant singing, else the target, else middle C.
        val wanted = centerHint() ?: target?.toFloat() ?: camera.center.takeIf { !it.isNaN() } ?: 60f
        camera.center = if (camera.center.isNaN()) wanted else camera.center + (wanted - camera.center) * 0.08f
        val wantedSpan = span()
        camera.span = if (camera.span.isNaN()) wantedSpan else camera.span + (wantedSpan - camera.span) * 0.08f
        val visible = camera.span
        val bottom = camera.center - visible / 2
        val laneH = h / visible
        fun y(midi: Float) = h - (midi - bottom) * laneH
        // Thin lanes (many notes in view) are not all named: only the Cs and the target.
        val nameAll = laneH >= 12.dp.toPx()

        val keyNotes = scale?.invoke()
        for (m in floor(bottom).toInt() - 1..ceil(bottom + visible).toInt() + 1) {
            val top = y(m + 0.5f)
            val laneColor = when {
                m == target -> Palette.Primary.copy(alpha = 0.28f)
                NoteMath.isBlackKey(m) -> Palette.Background
                else -> Palette.Surface
            }
            drawRect(laneColor, topLeft = Offset(labelW, top), size = Size(plotW, laneH))
            if (keyNotes != null && keyNotes[Math.floorMod(m, 12)]) {
                drawRect(Palette.Good.copy(alpha = 0.09f), topLeft = Offset(labelW, top), size = Size(plotW, laneH))
            }
            drawLine(Palette.Outline.copy(alpha = 0.5f), Offset(labelW, top), Offset(w, top), strokeWidth = 1f)
            val strong = Math.floorMod(m, 12) == 0 || m == target
            if (!strong && !nameAll) continue
            val label = NoteMath.label(m, format)
            val layout = measurer.measure(if (strong) "${label.name}${label.octave}" else label.name, if (strong) labelStyleStrong else labelStyle)
            val ty = y(m.toFloat()) - layout.size.height / 2f
            if (ty > -layout.size.height && ty < h) drawText(layout, topLeft = Offset(4.dp.toPx(), ty))
        }

        // The other voices first, so the one in focus stays on top and keeps its colours.
        val otherStroke = 2.5f.dp.toPx()
        val otherColor = Palette.TextDim.copy(alpha = 0.7f)
        for (other in others) {
            var ox = Float.NaN
            var oy = Float.NaN
            var om = Float.NaN
            other.points(start, range.endInclusive) { t, midi ->
                if (midi.isNaN()) {
                    om = Float.NaN
                    return@points
                }
                val px = x(t)
                val py = y(midi)
                val joined = !om.isNaN() && abs(midi - om) < 1.5f
                if (joined && px - ox < 1f) return@points
                if (joined) {
                    drawLine(otherColor, Offset(ox, oy), Offset(px, py), strokeWidth = otherStroke, cap = StrokeCap.Round)
                } else {
                    drawCircle(otherColor, radius = otherStroke / 2, center = Offset(px, py))
                }
                ox = px
                oy = py
                om = midi
            }
        }

        var prevX = Float.NaN
        var prevY = Float.NaN
        var prevMidi = Float.NaN
        var lastX = Float.NaN
        var lastY = Float.NaN
        val stroke = 4.dp.toPx()
        curve.points(start, range.endInclusive) { t, midi ->
            if (midi.isNaN()) {
                prevMidi = Float.NaN
                return@points
            }
            val px = x(t)
            val py = y(midi)
            val joined = !prevMidi.isNaN() && abs(midi - prevMidi) < 1.5f
            // When much time is shown, points closer than a pixel add nothing: the line joins them.
            if (joined && px - prevX < 1f) return@points
            val color = colorOf?.invoke(t, midi) ?: intonationOf((midi - midi.roundToInt()) * 100.0, tolerance).color
            // Join consecutive points, but not across a leap (that would draw a fake glide).
            if (joined) {
                drawLine(color, Offset(prevX, prevY), Offset(px, py), strokeWidth = stroke, cap = StrokeCap.Round)
            } else {
                drawCircle(color, radius = stroke / 2, center = Offset(px, py))
            }
            prevX = px
            prevY = py
            prevMidi = midi
            if (playhead == null || t <= playhead()) {
                lastX = px
                lastY = py
            }
        }

        if (playhead != null) {
            val px = x(playhead())
            drawLine(Palette.Text.copy(alpha = 0.8f), Offset(px, 0f), Offset(px, h), strokeWidth = 2.dp.toPx())
            if (!lastX.isNaN() && abs(lastX - px) < 6.dp.toPx()) drawCircle(Palette.Text, radius = 6.dp.toPx(), center = Offset(lastX, lastY))
        } else if (!prevMidi.isNaN()) {
            drawCircle(Palette.Text, radius = 6.dp.toPx(), center = Offset(prevX, prevY))
        }

        marked?.invoke()?.let { note ->
            val x0 = x(note.start).coerceAtLeast(labelW)
            val x1 = x(note.end).coerceAtMost(w)
            if (x1 <= x0) return@let
            val yc = y(note.midi.toFloat())
            val pad = 4.dp.toPx()
            drawRoundRect(
                Palette.Text.copy(alpha = 0.7f),
                topLeft = Offset(x0 - pad, yc - laneH * 0.7f),
                size = Size(x1 - x0 + 2 * pad, laneH * 1.4f),
                cornerRadius = CornerRadius(pad * 1.5f),
                style = Stroke(1.5.dp.toPx()),
            )
            // "La3 −12 ¢" above the note (below it, near the top edge), coloured like the line.
            val nearest = note.midi.roundToInt()
            val cents = (note.midi - nearest) * 100
            val name = NoteMath.label(nearest, format)
            val color = colorOf?.invoke((note.start + note.end) / 2, note.midi.toFloat()) ?: intonationOf(cents, tolerance).color
            val layout = measurer.measure("${name.name}${name.octave}  ${formatCents(cents)}", markStyle.copy(color = color))
            val boxW = layout.size.width + 2 * pad
            val boxH = layout.size.height + pad
            val bx = ((x0 + x1) / 2 - boxW / 2).coerceIn(labelW, (w - boxW).coerceAtLeast(labelW))
            val above = yc - laneH * 0.7f - pad - boxH
            val by = if (above >= 0f) above else yc + laneH * 0.7f + pad
            drawRoundRect(Palette.Background.copy(alpha = 0.9f), topLeft = Offset(bx, by), size = Size(boxW, boxH), cornerRadius = CornerRadius(pad * 2))
            drawText(layout, topLeft = Offset(bx + pad, by + pad / 2))
        }
    }
}

/** Semitones visible at once, normally. */
internal const val SPAN = 14f
