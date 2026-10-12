package it.michele.diapason.ui.voice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlin.math.log10
import kotlin.math.roundToInt

/** Record button, timer, pause/discard and the microphone settings. */
@Composable
fun RecorderBar(
    vm: RecordingsViewModel,
    state: RecorderState,
    frame: () -> Long,
    formatLabel: String,
    onDiscard: () -> Unit,
) {
    var micDialog by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            FilledIconButton(
                onClick = { if (state.recording) vm.stop() else vm.record() },
                enabled = state.listening || state.recording,
                modifier = Modifier.size(60.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Bad, contentColor = Color.White),
            ) {
                Icon(
                    if (state.recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                    contentDescription = stringResource(if (state.recording) R.string.voice_rec_stop else R.string.voice_rec_start),
                    modifier = Modifier.size(30.dp),
                )
            }
            Column(Modifier.weight(1f)) {
                RecordingTimer(vm.engine, state, frame)
                Text(
                    when {
                        state.error != null -> state.error
                        state.recording && state.paused -> stringResource(R.string.voice_rec_paused)
                        state.recording -> stringResource(R.string.voice_rec_status, formatLabel)
                        else -> stringResource(R.string.voice_rec_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.error != null) Palette.Bad else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.recording) {
                OutlinedIconButton(onClick = vm::togglePause, modifier = Modifier.size(44.dp)) {
                    Icon(
                        if (state.paused) Icons.Filled.FiberManualRecord else Icons.Filled.Pause,
                        contentDescription = stringResource(if (state.paused) R.string.voice_rec_resume else R.string.voice_rec_pause),
                        tint = if (state.paused) Palette.Bad else MaterialTheme.colorScheme.onSurface,
                    )
                }
                OutlinedIconButton(onClick = onDiscard, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.voice_discard))
                }
            } else {
                AssistChip(
                    onClick = { micDialog = true },
                    label = { Text(stringResource(R.string.voice_mic)) },
                    leadingIcon = { Icon(Icons.Outlined.Mic, contentDescription = null, modifier = Modifier.size(18.dp)) },
                )
            }
        }
    }
    if (micDialog) MicDialog(vm, state, formatLabel) { micDialog = false }
}

@Composable
private fun RecordingTimer(engine: RecorderEngine, state: RecorderState, frame: () -> Long) {
    frame() // read: update every frame
    Text(
        formatTime(if (state.recording) engine.recordedMs() else 0L),
        style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Light,
        color = if (state.recording && !state.paused) Palette.Bad else MaterialTheme.colorScheme.onSurface,
    )
}

/** Gain and input choice, with what the phone is actually using. */
@Composable
private fun MicDialog(vm: RecordingsViewModel, state: RecorderState, formatLabel: String, onDismiss: () -> Unit) {
    val gain by vm.engine.gain.collectAsStateWithLifecycle()
    val inputs = remember { vm.inputs() }
    val micLabel = stringResource(R.string.voice_mic)
    val channelsLabel = stringResource(if (state.channels == 2) R.string.voice_mic_stereo else R.string.voice_mic_mono)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(micLabel) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    buildString {
                        append(state.inputName.ifBlank { micLabel })
                        if (state.sampleRate > 0) append(" · ${state.sampleRate / 1000} kHz")
                        if (state.channels > 0) append(" · $channelsLabel")
                        append(" · $formatLabel")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(stringResource(R.string.voice_mic_gain, gain.roundToInt()))
                Slider(
                    value = gain,
                    onValueChange = { vm.setGain(it.roundToInt().toFloat()) },
                    valueRange = 0f..RecorderEngine.MAX_GAIN_DB,
                )
                Text(
                    stringResource(R.string.voice_mic_gain_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (inputs.size > 1) {
                    Text(stringResource(R.string.voice_mic_input), fontWeight = FontWeight.Medium)
                    inputs.forEach { device ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { vm.selectInput(device) },
                        ) {
                            RadioButton(selected = state.inputName == device.name, onClick = { vm.selectInput(device) })
                            Text(device.name)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_done)) } },
    )
}

/** Smoothing of the level bar between frames (plain fields: updated while drawing, not state). */
private class MeterBallistics {
    var shown = 0f
    var hold = 0f
    var holdUntil = 0L

    fun update(target: Float, now: Long) {
        // Instant rise, gentle fall: how real meters behave.
        shown = if (target > shown) target else shown + (target - shown) * 0.15f
        if (target >= hold || now > holdUntil) {
            hold = target
            holdUntil = now + 1_200_000_000L
        }
    }
}

/** Thin input level bar from −60 dB to 0 dB: green, yellow above −12 dB, red above −3 dB. */
@Composable
fun LevelBar(peak: () -> Float, frame: () -> Long, modifier: Modifier = Modifier) {
    val ballistics = remember { MeterBallistics() }
    Box(modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(6.dp),
        ) {
            ballistics.update(levelToFraction(peak()), frame())
            val shown = ballistics.shown
            drawRoundRect(Palette.SurfaceHigh, cornerRadius = CornerRadius(3.dp.toPx()))
            val w = size.width
            val yellowAt = levelToFraction(dbToLinear(-12f))
            val redAt = levelToFraction(dbToLinear(-3f))
            fun segment(from: Float, to: Float, color: Color) {
                val a = from.coerceAtMost(shown)
                val b = to.coerceAtMost(shown)
                if (b > a) drawRect(color, Offset(a * w, 0f), Size((b - a) * w, size.height))
            }
            segment(0f, yellowAt, Palette.Good)
            segment(yellowAt, redAt, Palette.Warn)
            segment(redAt, 1f, Palette.Bad)
            drawRect(Color.White, Offset(ballistics.hold * w - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
        }
    }
}

private fun dbToLinear(db: Float) = Math.pow(10.0, db / 20.0).toFloat()

private fun levelToFraction(peak: Float): Float {
    if (peak <= 0f) return 0f
    return ((20f * log10(peak) + 60f) / 60f).coerceIn(0f, 1f)
}

/** "28.4 MB" / "640 kB" (units follow the app language). */
@Composable
fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000 -> stringResource(R.string.voice_size_mb, bytes / 1_000_000.0)
    else -> stringResource(R.string.voice_size_kb, (bytes / 1000).coerceAtLeast(1))
}
