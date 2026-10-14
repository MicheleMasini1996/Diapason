package it.michele.diapason.audio.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.TrimRange

/**
 * Makes a player jump over the removed parts of what it plays (a soft cut): reaching a removed
 * part, playback goes on at [after] it (by default its end); reaching one that runs to the end,
 * [onEnd] (by default a pause). Set it again after each new media item. Main thread only.
 */
@OptIn(UnstableApi::class)
class CutSkipper(
    private val player: ExoPlayer,
    private val after: (TrimRange) -> Long = { it.endMs },
    private val onEnd: () -> Unit = { player.pause() },
) {

    private val messages = ArrayList<PlayerMessage>()

    var removed: List<TrimRange> = emptyList()
        private set

    fun set(parts: List<TrimRange>) {
        clear()
        removed = parts
        for (part in parts) {
            // A removed start is handled by [startFrom]: there is no "reaching" position 0.
            if (part.startMs == 0L) continue
            messages += player.createMessage { _, _ -> if (part in removed) jump(part) }
                .setLooper(Looper.getMainLooper())
                .setPosition(0, part.startMs)
                .setDeleteAfterDelivery(false)
                .send()
        }
    }

    private fun jump(part: TrimRange) {
        val duration = player.duration
        if (part.endMs == Cuts.END || (duration != C.TIME_UNSET && part.endMs >= duration - Cuts.MIN_MS)) onEnd() else player.seekTo(after(part))
    }

    /** Where to play from when asked for [ms]: after the removed part it falls in (or at the first kept moment). */
    fun startFrom(ms: Long): Long {
        val part = Cuts.partAt(ms, removed) ?: return ms
        val duration = player.duration
        val atEnd = part.endMs == Cuts.END || (duration != C.TIME_UNSET && part.endMs >= duration - Cuts.MIN_MS)
        return if (atEnd) removed.firstOrNull()?.takeIf { it.startMs == 0L }?.endMs ?: 0L else part.endMs
    }

    fun clear() {
        messages.forEach { it.cancel() }
        messages.clear()
        removed = emptyList()
    }
}
