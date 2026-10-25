package it.michele.diapason.audio.recorder

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import it.michele.diapason.data.appDataStore
import it.michele.diapason.library.Take
import kotlinx.coroutines.flow.first
import kotlin.math.roundToLong

/**
 * Lines a take up with the song it was sung over.
 *
 * The singer hears the song late (the phone's sound buffer and, with Bluetooth headphones, the
 * radio link) and sings with what they hear; the voice then takes a moment to reach the file.
 * Two moments are measured on the phone's clock: when the take's first sample reached the
 * microphone, and when the song position where the take began was actually heard. Their
 * difference is how much of the take start to skip ([Take.syncOffsetMs]). It is measured on
 * every take: with some Bluetooth earbuds the delay changes from one take to the next (e.g.
 * 87 or 520 ms), and when the song is heard before the microphone has started it is negative.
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
     * value; a little below zero is possible: the song heard before the microphone started).
     * [heardAtNanos] are in time order: only the later half counts, as the player's clock can
     * take a few seconds to settle once the sound starts; its median ignores odd readings.
     */
    fun offsetMs(firstSampleNanos: Long, heardAtNanos: List<Long>): Long? {
        if (firstSampleNanos == 0L || heardAtNanos.isEmpty()) return null
        val sorted = settled(heardAtNanos).sorted()
        val mid = sorted.size / 2
        val heard = if (sorted.size % 2 == 1) sorted[mid] else sorted[mid - 1] + (sorted[mid] - sorted[mid - 1]) / 2
        val ms = ((heard - firstSampleNanos) / 1_000_000.0).roundToLong()
        return ms.takeIf { it in Take.MIN_SYNC_OFFSET_MS..Take.MAX_SYNC_OFFSET_MS }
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
}

/**
 * What the user taught, per headphones. Some phones do not report the whole Bluetooth delay:
 * when the user moves a measured take earlier or later, the same correction is applied to the
 * next takes recorded with the same headphones ([it.michele.diapason.audio.AudioOutputs]).
 */
object SyncCorrections {

    private fun key(output: String) = longPreferencesKey("sync_correction:$output")

    suspend fun get(context: Context, output: String): Long =
        if (output.isEmpty()) 0 else context.appDataStore.data.first()[key(output)] ?: 0

    suspend fun set(context: Context, output: String, ms: Long) {
        if (output.isNotEmpty()) context.appDataStore.edit { it[key(output)] = ms }
    }
}
