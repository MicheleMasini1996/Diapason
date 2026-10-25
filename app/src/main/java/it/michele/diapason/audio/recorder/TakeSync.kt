package it.michele.diapason.audio.recorder

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import it.michele.diapason.data.appDataStore
import it.michele.diapason.library.Take
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Lines a take up with the song it was sung over.
 *
 * The singer hears the song late (the phone's sound buffer and, with Bluetooth headphones, the
 * radio link) and sings with what they hear; the voice then takes a moment to reach the file.
 * Two moments are measured on the phone's clock: when the take's first sample reached the
 * microphone, and when the song position where the take began was actually heard. Their
 * difference is how much of the take start to skip ([Take.syncOffsetMs]).
 */
object TakeSync {

    /**
     * When [songMs] was heard, from one reading of the player: at [atNanos] the listener was
     * hearing [positionMs], and the song moves [speed] times as fast as the clock.
     */
    fun heardAtNanos(songMs: Long, atNanos: Long, positionMs: Long, speed: Double): Long =
        atNanos - ((positionMs - songMs) * 1_000_000 / speed).roundToLong()

    /**
     * The delay in ms, or null when it cannot be trusted (nothing measured, or an impossible
     * value). [heardAtNanos] are in time order: only the later half counts, as the player's clock
     * can take a few seconds to settle once the sound starts; its median ignores odd readings.
     */
    fun offsetMs(firstSampleNanos: Long, heardAtNanos: List<Long>): Long? {
        if (firstSampleNanos == 0L || heardAtNanos.isEmpty()) return null
        val sorted = settled(heardAtNanos).sorted()
        val mid = sorted.size / 2
        val heard = if (sorted.size % 2 == 1) sorted[mid] else sorted[mid - 1] + (sorted[mid] - sorted[mid - 1]) / 2
        val ms = ((heard - firstSampleNanos) / 1_000_000.0).roundToLong()
        return ms.takeIf { it in 0..Take.MAX_SYNC_OFFSET_MS }
    }

    /**
     * For the log: the lowest and highest delay (ms) among the readings [offsetMs] relies on.
     * A narrow range means the player's clock was steady during the take.
     */
    fun settledRangeMs(firstSampleNanos: Long, heardAtNanos: List<Long>): LongRange? {
        val settled = settled(heardAtNanos).takeIf { it.isNotEmpty() } ?: return null
        return (settled.min() - firstSampleNanos) / 1_000_000..(settled.max() - firstSampleNanos) / 1_000_000
    }

    private fun settled(heardAtNanos: List<Long>) = heardAtNanos.subList(heardAtNanos.size / 2, heardAtNanos.size)

    /** How far (ms) a measurement may be from the headphones' usual delay and still be trusted. */
    const val TRUST_MS = 100L

    /** Measurements needed before the usual delay of a pair of headphones counts. */
    private const val MIN_FOR_USUAL = 3

    /** The latest measurements the usual delay is worked out from. */
    private const val USUAL_OF_LAST = 10

    /**
     * The delay [output] (a pair of headphones, see [it.michele.diapason.audio.AudioOutputs])
     * usually has: the median of the latest delays measured with it in the user's own [takes];
     * null until there are a few. Some phones' players include the Bluetooth delay in their clock
     * only now and then, so one measurement can be hundreds of ms off; the usual one is steady.
     */
    fun usualMs(takes: List<Take>, output: String): Long? {
        if (output.isEmpty()) return null
        val measured = takes
            .filter { it.output == output && it.sharedBy.isBlank() }
            .sortedBy { it.createdAt }
            .mapNotNull { it.measuredSyncMs }
            .takeLast(USUAL_OF_LAST)
            .sorted()
        if (measured.size < MIN_FOR_USUAL) return null
        val mid = measured.size / 2
        return if (measured.size % 2 == 1) measured[mid] else (measured[mid - 1] + measured[mid] + 1) / 2
    }

    /**
     * The delay to place a take with: the [measured] one when it agrees with the [usual] one (or
     * there is no usual one yet), else the usual one; null when neither is known.
     */
    fun trustedMs(measured: Long?, usual: Long?): Long? = when {
        usual == null -> measured
        measured != null && abs(measured - usual) <= TRUST_MS -> measured
        else -> usual
    }
}

/**
 * What the user taught, per headphones. Some phones do not report the whole Bluetooth delay:
 * when the user moves a take earlier or later, the same correction (against the delay it was
 * placed with, [Take.usedSyncMs]) is applied to the next takes recorded with the same headphones
 * ([it.michele.diapason.audio.AudioOutputs]).
 */
object SyncCorrections {

    private fun key(output: String) = longPreferencesKey("sync_correction:$output")

    suspend fun get(context: Context, output: String): Long =
        if (output.isEmpty()) 0 else context.appDataStore.data.first()[key(output)] ?: 0

    suspend fun set(context: Context, output: String, ms: Long) {
        if (output.isNotEmpty()) context.appDataStore.edit { it[key(output)] = ms }
    }
}
