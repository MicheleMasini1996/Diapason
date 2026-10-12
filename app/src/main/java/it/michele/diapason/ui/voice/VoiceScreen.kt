package it.michele.diapason.ui.voice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.MicPermissionGate
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.formatCents
import it.michele.diapason.ui.tuner.intonationOf
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

@Composable
fun VoiceScreen(onOpenSettings: () -> Unit) {
    val vm: VoiceViewModel = viewModel()
    val settings by rememberAppSettings()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Voce", onOpenSettings)
        MicPermissionGate(
            "Per mostrarti la nota che canti, l'app ascolta la tua voce con il microfono. Niente viene registrato o inviato.",
        ) {
            VoiceContent(vm, settings.noteFormat, settings.voiceToleranceCents, settings.keepScreenOn)
        }
    }
}

@Composable
private fun VoiceContent(vm: VoiceViewModel, format: NoteFormat, tolerance: Int, keepScreenOn: Boolean) {
    val state by vm.state.collectAsStateWithLifecycle()
    val tonePlaying by vm.tonePlaying.collectAsStateWithLifecycle()
    KeepScreenOn(keepScreenOn)
    LifecycleResumeEffect(Unit) {
        vm.startListening()
        onPauseOrDispose { vm.stopListening() }
    }

    Column(Modifier.fillMaxSize()) {
        CurrentNote(state, format, tolerance)
        PitchGraph(
            history = vm.history,
            target = state.target,
            format = format,
            tolerance = tolerance,
            onPickNote = vm::setTarget,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        )
        TargetBar(
            target = state.target,
            current = state.note,
            format = format,
            tonePlaying = tonePlaying,
            onTarget = vm::setTarget,
            onPlay = vm::playTarget,
        )
        RangeBar(state, format, vm::resetRange)
        if (state.micError) {
            Text(
                "Il microfono non è disponibile: forse lo sta usando un'altra app.",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun CurrentNote(state: VoiceUiState, format: NoteFormat, tolerance: Int) {
    val note = state.note
    val color = if (note != null) intonationOf(state.cents, tolerance).color else Palette.TextDim
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .padding(horizontal = 20.dp),
    ) {
        if (note != null) {
            val label = NoteMath.label(note, format)
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.alpha(0.3f + 0.7f * state.alpha)) {
                Text(label.name, fontSize = 64.sp, fontWeight = FontWeight.Light, color = color)
                Text("${label.octave}", fontSize = 26.sp, color = color, modifier = Modifier.padding(bottom = 12.dp, start = 2.dp))
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatCents(state.cents), style = MaterialTheme.typography.headlineSmall, color = color)
                Text(
                    when {
                        abs(state.cents) <= tolerance -> "intonata"
                        state.cents < 0 -> "calante"
                        else -> "crescente"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text("Canta una nota…", style = MaterialTheme.typography.headlineSmall, color = Palette.TextDim)
        }
    }
}

/** Keeps the vertical position of the graph between frames, so it can glide instead of jump. */
private class GraphCamera {
    var center = Float.NaN
}

/**
 * Piano-roll graph: one horizontal lane per semitone, the voice as a line moving right to left.
 * It redraws on every new reading, but only the drawing runs again (no recomposition).
 */
@Composable
private fun PitchGraph(
    history: PitchHistory,
    target: Int?,
    format: NoteFormat,
    tolerance: Int,
    onPickNote: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val camera = remember { GraphCamera() }
    val labelStyle = TextStyle(fontSize = 11.sp, color = Palette.TextDim)
    val labelStyleC = TextStyle(fontSize = 11.sp, color = Palette.Text, fontWeight = FontWeight.Bold)

    Canvas(
        // Lanes just outside the visible range are drawn too (for smooth scrolling): clip them.
        modifier.clipToBounds().pointerInput(Unit) {
            detectTapGestures { pos ->
                val center = camera.center.takeIf { !it.isNaN() } ?: return@detectTapGestures
                val laneH = size.height / SPAN
                val midi = (center - SPAN / 2 + (size.height - pos.y) / laneH).roundToInt()
                onPickNote(midi)
            }
        },
    ) {
        history.version.longValue // read the state: redraw on every new reading
        val w = size.width
        val h = size.height
        val labelW = 48.dp.toPx()

        // Where to look: around the recent singing, else around the target, else middle C.
        val recent = recentMedian(history)
        val wanted = recent ?: target?.toFloat() ?: camera.center.takeIf { !it.isNaN() } ?: 60f
        camera.center = if (camera.center.isNaN()) wanted else camera.center + (wanted - camera.center) * 0.08f
        val bottom = camera.center - SPAN / 2
        val laneH = h / SPAN
        fun y(midi: Float) = h - (midi - bottom) * laneH

        // Lanes.
        for (m in floor(bottom).toInt() - 1..ceil(bottom + SPAN).toInt() + 1) {
            val top = y(m + 0.5f)
            val laneColor = when {
                m == target -> Palette.Primary.copy(alpha = 0.28f)
                NoteMath.isBlackKey(m) -> Palette.Background
                else -> Palette.Surface
            }
            drawRect(laneColor, topLeft = Offset(labelW, top), size = Size(w - labelW, laneH))
            drawLine(Palette.Outline.copy(alpha = 0.5f), Offset(labelW, top), Offset(w, top), strokeWidth = 1f)
            val label = NoteMath.label(m, format)
            val isC = Math.floorMod(m, 12) == 0
            val text = if (isC || m == target) "${label.name}${label.octave}" else label.name
            val layout = measurer.measure(text, if (isC || m == target) labelStyleC else labelStyle)
            val ty = y(m.toFloat()) - layout.size.height / 2f
            if (ty > -layout.size.height && ty < h) drawText(layout, topLeft = Offset(4.dp.toPx(), ty))
        }

        // The voice: newest reading at the right edge.
        val count = history.size
        if (count < 2) return@Canvas
        val newest = history.times[history.indexOf(count - 1)]
        val plotW = w - labelW
        var prevX = Float.NaN
        var prevY = Float.NaN
        var prevMidi = Float.NaN
        for (i in 0 until count) {
            val idx = history.indexOf(i)
            val age = (newest - history.times[idx]) / WINDOW_NANOS
            if (age > 1f) continue
            val midi = history.midis[idx]
            val x = labelW + (1f - age) * plotW
            if (midi.isNaN()) {
                prevMidi = Float.NaN
                continue
            }
            val py = y(midi)
            val cents = (midi - midi.roundToInt()) * 100.0
            val color = intonationOf(cents, tolerance).color
            // Join consecutive points, but not across a leap (that would draw a fake glide).
            if (!prevMidi.isNaN() && abs(midi - prevMidi) < 1.5f) {
                drawLine(color, Offset(prevX, prevY), Offset(x, py), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
            } else {
                drawCircle(color, radius = 2.dp.toPx(), center = Offset(x, py))
            }
            prevX = x
            prevY = py
            prevMidi = midi
        }
        if (!prevMidi.isNaN()) drawCircle(Palette.Text, radius = 6.dp.toPx(), center = Offset(prevX, prevY))
    }
}

/** Median pitch of the last ~1.5 s of singing, or null if there was none. */
private fun recentMedian(history: PitchHistory): Float? {
    val size = history.size
    if (size == 0) return null
    val newest = history.times[history.indexOf(size - 1)]
    val values = ArrayList<Float>(160)
    for (i in size - 1 downTo 0) {
        val idx = history.indexOf(i)
        if (newest - history.times[idx] > 1_500_000_000L) break
        val m = history.midis[idx]
        if (!m.isNaN()) values.add(m)
    }
    if (values.size < 10) return null
    values.sort()
    return values[values.size / 2]
}

@Composable
private fun TargetBar(
    target: Int?,
    current: Int?,
    format: NoteFormat,
    tonePlaying: Boolean,
    onTarget: (Int?) -> Unit,
    onPlay: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (target == null) {
                Text(
                    "Tocca una riga del grafico per scegliere la nota da cantare",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onTarget(current ?: 60) }) { Text("Scegli") }
            } else {
                Text("Da cantare", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { onTarget(target - 1) }) { Icon(Icons.Outlined.Remove, contentDescription = "Semitono sotto") }
                val label = NoteMath.label(target, format)
                Text(
                    "${label.name}${label.octave}",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.width(72.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                IconButton(onClick = { onTarget(target + 1) }) { Icon(Icons.Outlined.Add, contentDescription = "Semitono sopra") }
                IconButton(onClick = onPlay) {
                    Icon(
                        if (tonePlaying) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = if (tonePlaying) "Ferma" else "Ascolta la nota",
                        tint = Palette.Accent,
                    )
                }
                IconButton(onClick = { onTarget(null) }) { Icon(Icons.Outlined.Close, contentDescription = "Togli la nota") }
            }
        }
    }
}

@Composable
private fun RangeBar(state: VoiceUiState, format: NoteFormat, onReset: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 12.dp, bottom = 4.dp),
    ) {
        val low = state.lowest
        val high = state.highest
        Text(
            if (low != null && high != null) {
                val l = NoteMath.label(low, format)
                val hh = NoteMath.label(high, format)
                "Estensione: ${l.name}${l.octave} – ${hh.name}${hh.octave}  (${high - low} semitoni)"
            } else {
                "Estensione: tieni una nota per misurarla"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (low != null) {
            Box(Modifier.size(width = 72.dp, height = 40.dp), contentAlignment = Alignment.Center) {
                TextButton(onClick = onReset) { Text("Azzera") }
            }
        }
    }
}

private const val SPAN = 14f
private const val WINDOW_NANOS = 8_000_000_000f
