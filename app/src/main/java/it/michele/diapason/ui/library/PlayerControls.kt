package it.michele.diapason.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.michele.diapason.R
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.TrimRange
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The song "picture" with the play position, the loop region and A/B markers.
 * Tap to jump, drag to scrub.
 */
@Composable
fun WaveformBar(
    peaks: FloatArray?,
    positionMs: Long,
    durationMs: Long,
    loopA: Long?,
    loopB: Long?,
    loopActive: Boolean,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    /** Parts skipped while playing (soft cuts): drawn faded. */
    removed: List<TrimRange> = emptyList(),
) {
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val shownPosition = dragMs ?: positionMs
    val played = MaterialTheme.colorScheme.primary
    val unplayed = MaterialTheme.colorScheme.outline
    val loopColor = if (loopActive) Palette.Accent else Palette.TextDim

    fun msAt(x: Float, width: Float) = (x / width).coerceIn(0f, 1f).let { (it * durationMs).toLong() }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(88.dp)
            .pointerInput(durationMs) {
                if (durationMs <= 0) return@pointerInput
                detectTapGestures { onSeek(msAt(it.x, size.width.toFloat())) }
            }
            .pointerInput(durationMs) {
                if (durationMs <= 0) return@pointerInput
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
            val barH = max(2.dp.toPx(), amplitude * (h - 8.dp.toPx()))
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
fun TimeRow(positionMs: Long, durationMs: Long) {
    Row(Modifier.fillMaxWidth()) {
        Text(formatTime(positionMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(formatTime(durationMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TransportRow(
    state: PlayerUiState,
    onToggle: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onA: () -> Unit,
    onB: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier.fillMaxWidth(),
    ) {
        LoopMarkerButton("A", isSet = state.loopA != null, onClick = onA)
        IconButton(onClick = onBack, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Outlined.Replay5, contentDescription = stringResource(R.string.player_back_5s), modifier = Modifier.size(32.dp))
        }
        FilledIconButton(
            onClick = onToggle,
            modifier = Modifier.size(76.dp),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Primary, contentColor = Palette.OnPrimary),
        ) {
            Icon(
                if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (state.isPlaying) R.string.player_pause else R.string.player_play),
                modifier = Modifier.size(40.dp),
            )
        }
        IconButton(onClick = onForward, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Outlined.Forward5, contentDescription = stringResource(R.string.player_forward_5s), modifier = Modifier.size(32.dp))
        }
        LoopMarkerButton("B", isSet = state.loopB != null, onClick = onB)
    }
}

@Composable
private fun LoopMarkerButton(label: String, isSet: Boolean, onClick: () -> Unit) {
    val color = if (isSet) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant
    // Screen readers say what a tap will do: set the marker here, or remove it.
    val description = stringResource(if (isSet) R.string.player_marker_remove else R.string.player_marker_set, label)
    OutlinedIconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .semantics { contentDescription = description },
        border = androidx.compose.foundation.BorderStroke(1.5.dp, color),
        colors = IconButtonDefaults.outlinedIconButtonColors(
            containerColor = if (isSet) Palette.Accent.copy(alpha = 0.15f) else Color.Transparent,
        ),
    ) {
        Text(label, color = color, fontWeight = FontWeight.Bold, fontSize = 18.sp)
    }
}

private val SPEED_PRESETS = listOf(0.5, 0.6, 0.7, 0.75, 0.8, 0.9, 1.0)

/** Speed: big value, −/+ 5 %, a slider for big jumps and presets for common practice tempos. */
@Composable
fun SpeedCard(speed: Double, onSpeed: (Double) -> Unit) {
    ControlCard(
        title = stringResource(R.string.player_speed),
        value = stringResource(R.string.player_percent, (speed * 100).roundToInt()),
        hint = stringResource(
            when {
                speed < 1.0 -> R.string.player_speed_slower
                speed > 1.0 -> R.string.player_speed_faster
                else -> R.string.player_original
            },
        ),
        onMinus = { onSpeed(stepSpeed(speed, -1)) },
        onPlus = { onSpeed(stepSpeed(speed, +1)) },
    ) {
        Slider(
            value = speed.toFloat(),
            onValueChange = { onSpeed(((it * 100).roundToInt() / 100.0)) },
            valueRange = PlayerEngine.MIN_SPEED.toFloat()..PlayerEngine.MAX_SPEED.toFloat(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SPEED_PRESETS.forEach { p ->
                FilterChip(
                    selected = abs(speed - p) < 0.005,
                    onClick = { onSpeed(p) },
                    label = { Text(stringResource(R.string.player_percent, (p * 100).roundToInt())) },
                )
            }
        }
    }
}

/** Snaps to the next multiple of 5 %, so stepping from 73 % goes to 75 %, not 78 %. */
private fun stepSpeed(speed: Double, direction: Int): Double {
    val percent = (speed * 100).roundToInt()
    val next = if (direction > 0) (percent / 5 + 1) * 5 else ((percent + 4) / 5 - 1) * 5
    return (next / 100.0).coerceIn(PlayerEngine.MIN_SPEED, PlayerEngine.MAX_SPEED)
}

/** Transposition in semitones plus a fine tuning in cents (to match a recording that is not at 440 Hz). */
@Composable
fun PitchCard(semitones: Int, cents: Int, onPitch: (Int, Int) -> Unit) {
    ControlCard(
        title = stringResource(R.string.player_key),
        value = stringResource(R.string.player_semitones, if (semitones > 0) "+$semitones" else "$semitones"),
        hint = stringResource(
            when {
                semitones == 0 && cents == 0 -> R.string.player_original
                semitones > 0 -> R.string.player_key_higher
                semitones < 0 -> R.string.player_key_lower
                else -> R.string.player_fine_only
            },
        ),
        onMinus = { onPitch(semitones - 1, cents) },
        onPlus = { onPitch(semitones + 1, cents) },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.player_fine_tuning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Text(
                pluralStringResource(R.plurals.player_cents, abs(cents), if (cents > 0) "+$cents" else "$cents"),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
        }
        Slider(
            value = cents.toFloat(),
            onValueChange = { onPitch(semitones, it.roundToInt()) },
            valueRange = -50f..50f,
            steps = 19,
        )
        if (semitones != 0 || cents != 0) {
            TextButton(onClick = { onPitch(0, 0) }) { Text(stringResource(R.string.player_reset_original)) }
        }
    }
}

@Composable
private fun ControlCard(
    title: String,
    value: String,
    hint: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                RoundStepButton(Icons.Outlined.Remove, stringResource(R.string.player_decrease, title), onMinus)
                Text(
                    value,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Light,
                    modifier = Modifier.width(96.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                RoundStepButton(Icons.Outlined.Add, stringResource(R.string.player_increase, title), onPlus)
            }
            Spacer(Modifier.height(4.dp))
            content()
        }
    }
}

@Composable
private fun RoundStepButton(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
    ) {
        IconButton(onClick = onClick) { Icon(icon, contentDescription = description) }
    }
}
