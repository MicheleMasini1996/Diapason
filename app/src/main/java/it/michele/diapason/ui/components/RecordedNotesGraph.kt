package it.michele.diapason.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.FloatExponentialDecaySpec
import androidx.compose.animation.core.animateDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.SungNote
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.analysis.heldNotes
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.tuner.formatReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** What the notes graph moves through: the player of a song, a take or a recording. Seconds, in the graph's time. */
interface NotesTransport {
    val positionSeconds: Double
    val durationSeconds: Double
    val isPlaying: Boolean
    fun play()
    fun pause()
    fun seek(seconds: Double)
}

/**
 * The notes of something recorded around the playhead, to browse: a swipe moves through the
 * sound (paused meanwhile, it plays on from the new place), a flick keeps sliding a little, a
 * pinch shows more or less time, a tap on a held note shows its name and how far off it is,
 * and moves there. Vertical swipes are left to the page, so it still scrolls.
 */
@Composable
fun RecordedNotesGraph(
    curve: PitchCurve,
    transport: NotesTransport,
    format: NoteFormat,
    tolerance: Int,
    modifier: Modifier = Modifier,
    /** Colour of each point (e.g. red outside the key); by default, how close to its note. */
    colorOf: ((seconds: Double, midi: Float) -> Color)? = null,
    /** Notes of the key at a moment (12 flags from C), tinted in the lanes. */
    scale: ((seconds: Double) -> BooleanArray?)? = null,
    /** Other voices heard at the same time, drawn grey behind [curve]; the view then fits them all. */
    others: List<PitchCurve> = emptyList(),
) {
    val scope = rememberCoroutineScope()
    var windowSeconds by rememberSaveable { mutableFloatStateOf(DEFAULT_WINDOW) }
    val browsing = remember { Browsing(transport) }
    browsing.transport = transport
    var marked by remember(curve) { mutableStateOf<SungNote?>(null) }
    // With other voices (e.g. a man and a woman, an octave apart) the lanes fit them all, so
    // both stay in view; else they follow the voice in focus.
    val fitAll = others.isNotEmpty()
    val fit = remember(curve, others) { ViewFit(if (fitAll) AllCurves(listOf(curve) + others) else curve) }
    // One tick per display frame: the graph follows the sound.
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frame.longValue = it }
    }
    val position = { frame.longValue; browsing.position ?: browsing.transport.positionSeconds }
    fun windowAround(p: Double): ClosedFloatingPointRange<Double> {
        val length = windowSeconds.toDouble()
        return (p - length * PLAYHEAD_AT)..(p + length * (1 - PLAYHEAD_AT))
    }

    NoteLanesGraph(
        curve = curve,
        window = { windowAround(position()) },
        // With much time in view, the lanes fit all the notes shown; else they follow the singing.
        centerHint = {
            val p = position()
            if (windowSeconds <= FIT_FROM && !fitAll) curve.medianAround(p) else fit.range(windowAround(p))?.let { (low, high) -> (low + high) / 2 }
        },
        span = {
            if (windowSeconds <= FIT_FROM && !fitAll) SPAN else fit.range(windowAround(position()))?.let { (low, high) -> (high - low + 3f).coerceIn(SPAN, MAX_SPAN) } ?: SPAN
        },
        playhead = position,
        format = format,
        tolerance = tolerance,
        colorOf = colorOf,
        scale = scale?.let { notesAt -> { notesAt(position()) } },
        marked = { marked },
        others = others,
        modifier = modifier.pointerInput(curve) {
            val labelW = 48.dp.toPx()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // A touch stops a sliding flick (the browsing goes on with this gesture).
                browsing.fling?.cancel()
                val plotW = (size.width - labelW).coerceAtLeast(1f)
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var gesture = Gesture.UNDECIDED
                var moved = Offset.Zero
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        if (gesture == Gesture.SWIPE) browsing.end()
                        gesture = Gesture.PINCH
                        val zoom = event.calculateZoom()
                        if (zoom != 1f) windowSeconds = (windowSeconds / zoom).coerceIn(MIN_WINDOW, MAX_WINDOW)
                        event.changes.forEach { it.consume() }
                        continue
                    }
                    val change = pressed[0]
                    if (gesture == Gesture.UNDECIDED) {
                        moved += change.positionChange()
                        if (abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) > abs(moved.y)) {
                            gesture = Gesture.SWIPE
                            browsing.begin()
                        } else if (abs(moved.y) > viewConfiguration.touchSlop) {
                            gesture = Gesture.PAGE
                        }
                    }
                    if (gesture == Gesture.SWIPE) {
                        // Finger to the left: later in the song comes into view.
                        browsing.move((-change.positionChange().x / plotW * windowSeconds).toDouble())
                        tracker.addPosition(change.uptimeMillis, change.position)
                        change.consume()
                    }
                }
                when (gesture) {
                    Gesture.SWIPE -> {
                        val velocity = tracker.calculateVelocity().x
                        if (abs(velocity) < FLICK_PX_PER_SECOND) {
                            browsing.end()
                        } else {
                            val secondsPerPx = windowSeconds / plotW
                            browsing.fling = scope.launch {
                                var last = 0f
                                animateDecay(0f, velocity, FloatExponentialDecaySpec(frictionMultiplier = 2f)) { value, _ ->
                                    browsing.move(-(value - last) * secondsPerPx.toDouble())
                                    last = value
                                }
                                browsing.end()
                            }
                        }
                    }
                    Gesture.UNDECIDED -> {
                        // A tap: the held note there is pointed out, and the sound moves to it.
                        val at = browsing.position ?: browsing.transport.positionSeconds
                        browsing.end()
                        val seconds = at + ((down.position.x - labelW) / plotW - PLAYHEAD_AT) * windowSeconds
                        val note = if (down.position.x < labelW) null else heldNoteNear(curve, seconds, (TAP_SLACK.toPx() / plotW * windowSeconds).toDouble())
                        marked = note
                        if (note != null) browsing.transport.seek(note.start)
                    }
                    // A pinch or a page scroll: if it stopped a flick, the sound plays on.
                    else -> browsing.end()
                }
            }
        },
    )
}

/** Which A the notes are compared with: "Base: A = 437.7 Hz", or why it is the Settings' one. */
@Composable
fun TuningLine(reference: TuningReference, format: NoteFormat, modifier: Modifier = Modifier, measuring: Boolean = false) {
    val a = NoteMath.label(69, format).name
    val hz = formatReference((reference.a4 * 10).roundToInt() / 10.0)
    val text = when (reference.source) {
        TuningReference.Source.BASE -> stringResource(R.string.notes_tuning_base, a, hz)
        TuningReference.Source.RECORDING -> stringResource(R.string.notes_tuning_recording, a, hz)
        TuningReference.Source.UNSURE -> stringResource(R.string.notes_tuning_unsure, a, hz)
        TuningReference.Source.NO_INSTRUMENTS -> stringResource(R.string.notes_tuning_no_instruments, a, hz)
        TuningReference.Source.SETTINGS ->
            stringResource(if (measuring) R.string.notes_tuning_measuring else R.string.notes_tuning_settings, a, hz)
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private enum class Gesture { UNDECIDED, SWIPE, PINCH, PAGE }

/**
 * While the finger moves (or a flick slides) the graph shows [position] instead of the
 * player's; the player is paused meanwhile and goes on from there at the [end].
 */
private class Browsing(var transport: NotesTransport) {
    var position: Double? = null
    var fling: Job? = null
    private var wasPlaying = false
    private var lastSeek = 0L

    fun begin() {
        if (position != null) return
        wasPlaying = transport.isPlaying
        if (wasPlaying) transport.pause()
        position = transport.positionSeconds
    }

    fun move(seconds: Double) {
        val p = ((position ?: return) + seconds).coerceIn(0.0, transport.durationSeconds.coerceAtLeast(0.0))
        position = p
        // The player follows now and then, so the times and the slider move along.
        val now = SystemClock.uptimeMillis()
        if (now - lastSeek >= SEEK_EVERY_MS) {
            lastSeek = now
            transport.seek(p)
        }
    }

    fun end() {
        val p = position ?: return
        transport.seek(p)
        position = null
        if (wasPlaying) transport.play()
        wasPlaying = false
    }
}

/** Several voices as one curve, only to find the range of notes they cover (not in time order). */
private class AllCurves(private val curves: List<PitchCurve>) : PitchCurve {
    override fun points(startSec: Double, endSec: Double, point: (Double, Float) -> Unit) {
        for (c in curves) c.points(startSec, endSec, point)
    }
}

/** The pitch range of the notes in view, worked out again only when the view moved. */
private class ViewFit(private val curve: PitchCurve) {
    private var start = Double.NaN
    private var length = Double.NaN
    private var range: Pair<Float, Float>? = null

    fun range(window: ClosedFloatingPointRange<Double>): Pair<Float, Float>? {
        val s = (window.start * 10).roundToInt() / 10.0
        val l = ((window.endInclusive - window.start) * 10).roundToInt() / 10.0
        if (s != start || l != length) {
            start = s
            length = l
            range = curve.rangeIn(window.start, window.endInclusive)
        }
        return range
    }
}

/** The low and high note of most of the singing in [startSec]..[endSec] (5 % left out each side). */
internal fun PitchCurve.rangeIn(startSec: Double, endSec: Double): Pair<Float, Float>? {
    val counts = IntArray(128)
    var n = 0
    points(startSec, endSec) { _, m ->
        if (!m.isNaN()) {
            counts[m.roundToInt().coerceIn(0, 127)]++
            n++
        }
    }
    if (n < 10) return null
    val skip = n / 20
    var low = 0
    var seen = 0
    while (low < 127 && seen + counts[low] <= skip) seen += counts[low++]
    var high = 127
    seen = 0
    while (high > low && seen + counts[high] <= skip) seen += counts[high--]
    return low.toFloat() to high.toFloat()
}

/**
 * The held note sung at [seconds], or within [slack] of it, in the curve's time and pitch. Pieces
 * of the same note split by a short break (a breath, a moment the pitch was not clear) count as
 * one note, its pitch the average of the pieces by length.
 */
internal fun heldNoteNear(curve: PitchCurve, seconds: Double, slack: Double): SungNote? {
    val times = ArrayList<Double>()
    val midi = ArrayList<Double>()
    curve.points(seconds - 4, seconds + 4) { t, m ->
        times += t
        midi += m.toDouble()
    }
    if (times.size < 3) return null
    val step = (times.last() - times.first()) / (times.size - 1)
    if (step <= 0) return null
    val first = times.first()
    val joined = ArrayList<SungNote>()
    for (piece in heldNotes(midi.toDoubleArray(), step)) {
        val note = SungNote(first + piece.start, first + piece.end, piece.midi)
        val last = joined.lastOrNull()
        if (last != null && note.start - last.end <= JOIN_GAP_SECONDS && abs(note.midi - last.midi) < JOIN_SEMITONES) {
            val pitch = (last.midi * last.duration + note.midi * note.duration) / (last.duration + note.duration)
            joined[joined.size - 1] = SungNote(last.start, note.end, pitch)
        } else {
            joined += note
        }
    }
    return joined
        .filter { seconds >= it.start - slack && seconds <= it.end + slack }
        .minByOrNull { if (seconds in it.start..it.end) 0.0 else minOf(abs(seconds - it.start), abs(seconds - it.end)) }
}

/** Pieces of one note this close in time and pitch are shown as one (see [heldNoteNear]). */
private const val JOIN_GAP_SECONDS = 0.25
private const val JOIN_SEMITONES = 0.5

/** Seconds shown at first, and how far a pinch can go. */
private const val DEFAULT_WINDOW = 8f
private const val MIN_WINDOW = 3f
private const val MAX_WINDOW = 60f

/** Beyond this many seconds in view, the lanes fit the notes shown. */
private const val FIT_FROM = 12f
private const val MAX_SPAN = 36f

/** Where the playhead sits across the graph (what comes next is on its right). */
private const val PLAYHEAD_AT = 0.375

private const val FLICK_PX_PER_SECOND = 400f
private const val SEEK_EVERY_MS = 100L
private val TAP_SLACK = 16.dp
