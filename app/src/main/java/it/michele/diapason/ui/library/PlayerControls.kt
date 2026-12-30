package it.michele.diapason.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.michele.diapason.R
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.TrimRange
import it.michele.diapason.library.removedParts
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.formatTimePrecise
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.max

/**
 * The player at the bottom of a song's page, in reach from all its parts: the passage that
 * repeats, the song "picture" to move through, play and the A/B markers.
 */
@Composable
internal fun SongPlayer(
    engine: PlayerEngine,
    song: Song,
    state: PlayerUiState,
    peaks: FloatArray?,
    durationMs: Long,
    onSaveLoop: (LoopRange) -> Unit,
    modifier: Modifier = Modifier,
    /** False while a take is being sung over the song: moving the song would spoil the take. */
    enabled: Boolean = true,
    /** Above the controls: the recording going on, when the page is not at the part that shows it. */
    top: @Composable () -> Unit = {},
) {
    // Asked for ~30 times a second, and read only here: the rest of the page is not drawn again.
    val position by produceState(0L, song.id) {
        while (true) {
            value = engine.positionMs
            delay(33)
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                state.error?.let { ErrorLine(it, onClick = engine::consumeError) }
                top()
                if (state.loopA != null || state.loopB != null) {
                    LoopLine(state, song.loops, enabled, onToggle = engine::setLoopEnabled, onSave = onSaveLoop, onClear = engine::clearLoop)
                }
                WaveformBar(
                    peaks = peaks,
                    positionMs = position,
                    durationMs = durationMs,
                    loopA = state.loopA,
                    loopB = state.loopB,
                    loopActive = state.loop != null,
                    onSeek = engine::seekTo,
                    enabled = enabled,
                    removed = remember(song, durationMs) { song.removedParts(durationMs) },
                )
                TimeRow(position, durationMs)
                TransportRow(
                    state = state,
                    enabled = enabled,
                    onToggle = engine::togglePlay,
                    onBack = { engine.seekBy(-5_000) },
                    onForward = { engine.seekBy(5_000) },
                    onA = engine::toggleLoopA,
                    onB = engine::toggleLoopB,
                )
            }
        }
    }
}

/** Something went wrong in the player: a tap closes the message. */
@Composable
private fun ErrorLine(text: String, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clickable(onClick = onClick),
    ) { Text(text, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
}

/** The passage that repeats: on or off, its name and place, Save if it is not a saved one, Clear. */
@Composable
private fun LoopLine(
    state: PlayerUiState,
    loops: List<SavedLoop>,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onSave: (LoopRange) -> Unit,
    onClear: () -> Unit,
) {
    val a = state.loopA
    val b = state.loopB
    val saved = loops.firstOrNull { it.startMs == a && it.endMs == b }
    val color = if (state.loop != null) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(40.dp)) {
        if (a != null && b != null) {
            // Off, the song goes on past B, and A and B stay where they are.
            val repeat = stringResource(R.string.song_loop_repeat)
            Switch(
                checked = state.loopEnabled,
                onCheckedChange = onToggle,
                enabled = enabled,
                modifier = Modifier
                    .width(40.dp)
                    .scale(0.7f)
                    .semantics { contentDescription = repeat },
            )
        } else {
            Icon(Icons.Outlined.Repeat, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        }
        Row(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            val style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
            if (saved != null) {
                Text(saved.name, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text("  ${loopTimes(saved)}", style = style, color = color, maxLines = 1)
            } else {
                val start = a?.let(::formatTimePrecise) ?: stringResource(R.string.song_loop_press_a)
                val end = b?.let(::formatTimePrecise) ?: stringResource(R.string.song_loop_press_b)
                Text("$start → $end", style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (a != null && b != null && saved == null) {
            TextButton(onClick = { onSave(LoopRange(a, b)) }, enabled = enabled) { Text(stringResource(R.string.common_save)) }
        }
        TextButton(onClick = onClear, enabled = enabled) { Text(stringResource(R.string.song_loop_clear)) }
    }
}

/** "0:58 – 1:24". */
internal fun loopTimes(loop: SavedLoop): String = "${formatTime(loop.startMs)} – ${formatTime(loop.endMs)}"

/**
 * The song "picture" with the play position, the loop region and A/B markers.
 * Tap to jump, drag to scrub.
 */
@Composable
private fun WaveformBar(
    peaks: FloatArray?,
    positionMs: Long,
    durationMs: Long,
    loopA: Long?,
    loopB: Long?,
    loopActive: Boolean,
    onSeek: (Long) -> Unit,
    enabled: Boolean,
    /** Parts skipped while playing (soft cuts): drawn faded. */
    removed: List<TrimRange>,
) {
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val shownPosition = dragMs ?: positionMs
    val played = MaterialTheme.colorScheme.primary
    val unplayed = MaterialTheme.colorScheme.outline
    val loopColor = if (loopActive) Palette.Accent else Palette.TextDim

    fun msAt(x: Float, width: Float) = (x / width).coerceIn(0f, 1f).let { (it * durationMs).toLong() }

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .pointerInput(durationMs, enabled) {
                if (durationMs <= 0 || !enabled) return@pointerInput
                detectTapGestures { onSeek(msAt(it.x, size.width.toFloat())) }
            }
            .pointerInput(durationMs, enabled) {
                dragMs = null
                if (durationMs <= 0 || !enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragMs = msAt(it.x, size.width.toFloat()) },
                    onDragEnd = { dragMs?.let(onSeek); dragMs = null },
                    onDragCancel = { dragMs = null },
                ) { change, _ -> dragMs = msAt(change.position.x, size.width.toFloat()) }
            },
    ) {
        val w = size.width
        val h = size.height
        val mid = h / 2
        fun xOf(ms: Long) = if (durationMs > 0) (ms.toFloat() / durationMs) * w else 0f

        // Loop region behind the bars.
        if (loopA != null && loopB != null) {
            drawRoundRect(
                color = loopColor.copy(alpha = if (loopActive) 0.18f else 0.08f),
                topLeft = Offset(xOf(loopA), 0f),
                size = Size(xOf(loopB) - xOf(loopA), h),
                cornerRadius = CornerRadius(6f, 6f),
            )
        }

        val playX = xOf(shownPosition)
        val barWidth = 3.dp.toPx()
        val gap = 2.dp.toPx()
        val bars = max(1, (w / (barWidth + gap)).toInt())
        for (i in 0 until bars) {
            val x = i * (barWidth + gap)
            val amplitude = if (peaks != null && peaks.isNotEmpty()) {
                val from = (i.toFloat() / bars * peaks.size).toInt()
                val to = (((i + 1).toFloat() / bars * peaks.size).toInt()).coerceAtLeast(from + 1).coerceAtMost(peaks.size)
                var m = 0f
                for (j in from until to) m = max(m, peaks[j])
                m
            } else {
                0.08f
            }
            val barH = max(2.dp.toPx(), amplitude * (h - 6.dp.toPx()))
            val skipped = removed.isNotEmpty() && Cuts.isRemoved(((i + 0.5f) / bars * durationMs).toLong(), removed)
            drawRoundRect(
                color = (if (x < playX) played else unplayed).let { if (skipped) it.copy(alpha = 0.2f) else it },
                topLeft = Offset(x, mid - barH / 2),
                size = Size(barWidth, barH),
                cornerRadius = CornerRadius(barWidth / 2, barWidth / 2),
            )
        }

        // A and B markers.
        listOfNotNull(loopA, loopB).forEach { ms ->
            val x = xOf(ms)
            drawLine(loopColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx())
        }
        // Playhead.
        drawLine(Color.White, Offset(playX, 0f), Offset(playX, h), strokeWidth = 2.dp.toPx())
        drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(playX, 3.dp.toPx()))
    }
}

@Composable
private fun TimeRow(positionMs: Long, durationMs: Long) {
    val style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
    Row(Modifier.fillMaxWidth()) {
        Text(formatTime(positionMs), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(formatTime(durationMs), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TransportRow(
    state: PlayerUiState,
    enabled: Boolean,
    onToggle: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onA: () -> Unit,
    onB: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.38f),
    ) {
        LoopMarkerButton("A", isSet = state.loopA != null, enabled = enabled, onClick = onA)
        IconButton(onClick = onBack, enabled = enabled, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Outlined.Replay5, contentDescription = stringResource(R.string.player_back_5s), modifier = Modifier.size(30.dp))
        }
        FilledIconButton(
            onClick = onToggle,
            enabled = enabled,
            modifier = Modifier.size(56.dp),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Palette.Primary, contentColor = Palette.OnPrimary,
                disabledContainerColor = Palette.Primary, disabledContentColor = Palette.OnPrimary,
            ),
        ) {
            Icon(
                if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (state.isPlaying) R.string.player_pause else R.string.player_play),
                modifier = Modifier.size(32.dp),
            )
        }
        IconButton(onClick = onForward, enabled = enabled, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Outlined.Forward5, contentDescription = stringResource(R.string.player_forward_5s), modifier = Modifier.size(30.dp))
        }
        LoopMarkerButton("B", isSet = state.loopB != null, enabled = enabled, onClick = onB)
    }
}

@Composable
private fun LoopMarkerButton(label: String, isSet: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val color = if (isSet) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant
    // Screen readers say what a tap will do: set the marker here, or remove it.
    val description = stringResource(if (isSet) R.string.player_marker_remove else R.string.player_marker_set, label)
    OutlinedIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = description },
        border = BorderStroke(1.5.dp, color),
        colors = IconButtonDefaults.outlinedIconButtonColors(
            containerColor = if (isSet) Palette.Accent.copy(alpha = 0.15f) else Color.Transparent,
        ),
    ) {
        Text(label, color = color, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}
