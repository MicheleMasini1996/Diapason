package it.michele.diapason.ui.tuner

import androidx.compose.ui.graphics.Color
import it.michele.diapason.audio.mic.StablePitch
import it.michele.diapason.ui.theme.Palette
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToInt

/** How close a pitch is to its note. Shared by the tuner and the voice screen. */
enum class Intonation(val color: Color) {
    IN_TUNE(Palette.Good),
    CLOSE(Palette.Warn),
    FAR(Palette.Bad),
}

/**
 * In tune within [toleranceCents]; "close" up to the tolerance plus at least 12 cents more
 * (tuner, 3 ¢ → close up to 15 ¢; voice, 15 ¢ → close up to 30 ¢); far beyond that.
 */
fun intonationOf(cents: Double, toleranceCents: Int): Intonation {
    val off = abs(cents)
    return when {
        off <= toleranceCents -> Intonation.IN_TUNE
        off <= toleranceCents + max(toleranceCents, 12) -> Intonation.CLOSE
        else -> Intonation.FAR
    }
}

/** "+12 ¢", "−8 ¢" (typographic minus) or "0 ¢". */
fun formatCents(cents: Double): String {
    val c = cents.roundToInt()
    return when {
        c > 0 -> "+$c ¢"
        c < 0 -> "−${-c} ¢"
        else -> "0 ¢"
    }
}

/** "110,0 Hz" with the phone's decimal separator. */
fun formatHz(hz: Double): String = String.format(Locale.getDefault(), "%.1f Hz", hz)

/** A reference pitch without useless decimals: "440" or "440,5". */
fun formatReference(hz: Double): String =
    if (hz == round(hz)) hz.toInt().toString() else String.format(Locale.getDefault(), "%.1f", hz)

/**
 * Decides when to give the "in tune" haptic tick: once, after the pitch has stayed in tune for
 * [dwellNanos]. It re-arms when the note changes or the pitch clearly leaves the in-tune zone
 * (twice the tolerance), so hovering at the edge of the zone does not buzz again and again.
 */
class InTuneLatch(private val dwellNanos: Long = 300_000_000L) {
    private var note = StablePitch.NO_NOTE
    private var inTuneSince = 0L
    private var timing = false
    private var fired = false

    /** Returns true exactly when the tick should be played. */
    fun update(note: Int, cents: Double, toleranceCents: Int, timeNanos: Long): Boolean {
        if (note != this.note) {
            reset()
            this.note = note
        }
        val off = abs(cents)
        if (off > toleranceCents) {
            timing = false
            if (off > 2.0 * toleranceCents) fired = false
            return false
        }
        if (!timing) {
            timing = true
            inTuneSince = timeNanos
        }
        if (fired || timeNanos - inTuneSince < dwellNanos) return false
        fired = true
        return true
    }

    fun reset() {
        note = StablePitch.NO_NOTE
        timing = false
        fired = false
    }
}
