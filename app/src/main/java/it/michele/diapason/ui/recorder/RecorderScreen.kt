package it.michele.diapason.ui.recorder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.audio.recorder.RecorderEngine
import it.michele.diapason.audio.recorder.RecorderState
import it.michele.diapason.library.Recording
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.MicPermissionGate
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.components.shareAudioFile
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

@Composable
fun RecorderScreen(onOpenSettings: () -> Unit) {
    val vm: RecorderViewModel = viewModel()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Registra", onOpenSettings)
        MicPermissionGate("Per registrare serve il microfono. Le registrazioni restano sul telefono, finché non decidi tu di condividerle.") {
            RecorderContent(vm)
        }
    }
}

private sealed interface RecDialog {
    data class Rename(val recording: Recording) : RecDialog
    data class Delete(val recording: Recording) : RecDialog
    data object Discard : RecDialog
}

@Composable
private fun RecorderContent(vm: RecorderViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val recordings by vm.recordings.collectAsStateWithLifecycle()
    val playingId by vm.playingId.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<RecDialog?>(null) }

    // The level meters work while this screen is visible; a running recording is not affected.
    LifecycleResumeEffect(Unit) {
        vm.startMonitoring()
        onPauseOrDispose { vm.stopMonitoring() }
    }

    // One tick per display frame drives meters, waveform and timer. Only the parts that read it
    // (in drawing, or in tiny composables) update; the rest of the screen stays still.
    val frameState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frameState.longValue = it }
    }
    val frame = { frameState.longValue }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                RecorderPanel(
                    vm = vm,
                    state = state,
                    frame = frame,
                    formatLabel = settings.recordingFormat.label,
                    onDiscard = { dialog = RecDialog.Discard },
                )
            }
            item {
                Text(
                    if (recordings.isEmpty()) "Nessuna registrazione per ora." else "Le tue registrazioni (${recordings.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp),
                )
            }
            items(recordings, key = { it.id }) { rec ->
                RecordingRow(
                    recording = rec,
                    playing = playingId == rec.id,
                    isPlaying = playingId == rec.id && isPlaying,
                    position = { frame(); vm.playPositionMs },
                    onToggle = { vm.togglePlay(rec) },
                    onSeek = vm::seek,
                    onRename = { dialog = RecDialog.Rename(rec) },
                    onShare = { scope.launch { context.shareAudioFile(vm.fileOf(rec), rec.name) } },
                    onAddToLibrary = { vm.addToLibrary(rec) },
                    onDelete = { dialog = RecDialog.Delete(rec) },
                )
            }
        }
        message?.let { text ->
            LaunchedEffect(text) {
                delay(3_500)
                vm.consumeMessage()
            }
            Snackbar(Modifier.align(Alignment.BottomCenter).padding(16.dp)) { Text(text) }
        }
    }

    when (val d = dialog) {
        null -> Unit
        is RecDialog.Rename -> TextInputDialog(
            title = "Rinomina registrazione",
            label = "Nome",
            initial = d.recording.name,
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.rename(d.recording, name); dialog = null },
        )
        is RecDialog.Delete -> ConfirmDialog(
            title = "Eliminare la registrazione?",
            message = "\"${d.recording.name}\" verrà eliminata definitivamente.",
            onDismiss = { dialog = null },
            onConfirm = { vm.delete(d.recording); dialog = null },
        )
        RecDialog.Discard -> ConfirmDialog(
            title = "Scartare la registrazione?",
            message = "Quello che hai registrato finora verrà eliminato.",
            confirmText = "Scarta",
            onDismiss = { dialog = null },
            onConfirm = { vm.discard(); dialog = null },
        )
    }
}

@Composable
private fun RecorderPanel(
    vm: RecorderViewModel,
    state: RecorderState,
    frame: () -> Long,
    formatLabel: String,
    onDiscard: () -> Unit,
) {
    val meter = vm.engine.meter
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            LiveWaveformView(vm.engine, frame, recording = state.recording && !state.paused)
            Spacer(Modifier.height(12.dp))
            LevelMeter("L", { meter.peakLeft }, frame)
            if (state.channels == 2) {
                Spacer(Modifier.height(6.dp))
                LevelMeter("R", { meter.peakRight }, frame)
            }
            WarningLine(state.error, { meter.lastClipNanos }, frame)
            RecordingTimer(vm.engine, state, frame)
            Text(
                when {
                    state.recording && state.paused -> "In pausa"
                    state.recording -> "Registrazione in corso"
                    state.listening -> "Pronto"
                    else -> "Microfono in apertura…"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))

            val gain by vm.engine.gain.collectAsStateWithLifecycle()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Guadagno", modifier = Modifier.width(84.dp))
                Slider(
                    value = gain,
                    onValueChange = { vm.setGain(it.roundToInt().toFloat()) },
                    valueRange = 0f..RecorderEngine.MAX_GAIN_DB,
                    modifier = Modifier.weight(1f),
                )
                Text("+${gain.roundToInt()} dB", modifier = Modifier.width(56.dp))
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                InputPicker(vm, state, enabled = !state.recording)
                Text(
                    buildString {
                        append(formatLabel)
                        if (state.sampleRate > 0) append(" · ${state.sampleRate / 1000} kHz")
                        if (state.channels > 0) append(if (state.channels == 2) " · stereo" else " · mono")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Left: discard (only while recording).
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    if (state.recording) {
                        OutlinedIconButton(onClick = onDiscard, modifier = Modifier.size(52.dp)) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Scarta")
                        }
                    }
                }
                FilledIconButton(
                    onClick = { if (state.recording) vm.stop() else vm.record() },
                    enabled = state.listening || state.recording,
                    modifier = Modifier.size(84.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Bad, contentColor = Color.White),
                ) {
                    Icon(
                        if (state.recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                        contentDescription = if (state.recording) "Ferma e salva" else "Registra",
                        modifier = Modifier.size(if (state.recording) 40.dp else 34.dp),
                    )
                }
                // Right: pause / resume.
                Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                    if (state.recording) {
                        OutlinedIconButton(onClick = vm::togglePause, modifier = Modifier.size(52.dp)) {
                            Icon(
                                if (state.paused) Icons.Filled.FiberManualRecord else Icons.Filled.Pause,
                                contentDescription = if (state.paused) "Riprendi" else "Pausa",
                                tint = if (state.paused) Palette.Bad else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Clipping warning (kept up for a moment so it can be noticed) or an error. */
@Composable
private fun WarningLine(error: String?, lastClip: () -> Long, frame: () -> Long) {
    val clip = lastClip()
    val clipping = clip != 0L && frame() - clip < 1_500_000_000L
    val text = when {
        clipping -> "Troppo forte: abbassa il guadagno o allontanati"
        error != null -> error
        else -> " "
    }
    Text(
        text,
        color = Palette.Bad,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 6.dp),
    )
}

@Composable
private fun RecordingTimer(engine: RecorderEngine, state: RecorderState, frame: () -> Long) {
    frame()
    Text(
        formatTime(if (state.recording) engine.recordedMs() else 0L),
        fontSize = 56.sp,
        fontWeight = FontWeight.Light,
        color = if (state.recording && !state.paused) Palette.Bad else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.displayMedium.copy(fontFeatureSettings = "tnum"),
    )
}

/** Scrolling loudness picture: newest on the right. Red while recording, grey while only listening. */
@Composable
private fun LiveWaveformView(engine: RecorderEngine, frame: () -> Long, recording: Boolean) {
    val waveform = engine.waveform
    val color = if (recording) Palette.Bad else Palette.Primary.copy(alpha = 0.6f)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .clipToBounds(),
    ) {
        frame() // read: redraw every frame
        val barW = 3.dp.toPx()
        val gap = 1.5.dp.toPx()
        val bars = (size.width / (barW + gap)).toInt().coerceAtMost(waveform.capacity)
        val count = waveform.count
        val mid = size.height / 2
        for (i in 0 until bars) {
            val index = count - 1 - i
            if (index < 0) break
            val peak = waveform.peaks[(index % waveform.capacity).toInt()]
            // Square root: quiet passages stay visible next to loud ones.
            val h = max(2.dp.toPx(), kotlin.math.sqrt(peak.coerceIn(0f, 1f)) * size.height)
            val x = size.width - (i + 1) * (barW + gap)
            drawRoundRect(color, Offset(x, mid - h / 2), Size(barW, h), CornerRadius(barW / 2))
        }
    }
}

/** Smoothing of one meter between frames (plain fields: updated while drawing, not state). */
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

/** Horizontal meter from −60 dB to 0 dB: green, yellow above −12 dB, red above −3 dB. */
@Composable
private fun LevelMeter(label: String, peak: () -> Float, frame: () -> Long) {
    val ballistics = remember { MeterBallistics() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(16.dp))
        Canvas(
            Modifier
                .weight(1f)
                .height(10.dp),
        ) {
            ballistics.update(levelToFraction(peak()), frame())
            val shown = ballistics.shown
            val hold = ballistics.hold
            drawRoundRect(Palette.SurfaceHigh, cornerRadius = CornerRadius(5.dp.toPx()))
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
            drawRect(Color.White, Offset(hold * w - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
        }
    }
}

private fun dbToLinear(db: Float) = Math.pow(10.0, db / 20.0).toFloat()

private fun levelToFraction(peak: Float): Float {
    if (peak <= 0f) return 0f
    val db = 20f * log10(peak)
    return ((db + 60f) / 60f).coerceIn(0f, 1f)
}

@Composable
private fun InputPicker(vm: RecorderViewModel, state: RecorderState, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            enabled = enabled,
            label = { Text(state.inputName.ifBlank { "Microfono" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            vm.inputs().forEach { device ->
                DropdownMenuItem(
                    text = { Text(device.name) },
                    onClick = {
                        open = false
                        vm.selectInput(device)
                    },
                )
            }
        }
    }
}

@Composable
private fun RecordingRow(
    recording: Recording,
    playing: Boolean,
    isPlaying: Boolean,
    position: () -> Long,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onAddToLibrary: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .background(
                        if (playing) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        CircleShape,
                    ),
            ) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (isPlaying) "Pausa" else "Ascolta",
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(recording.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(
                        SimpleDateFormat("d MMM, HH:mm", Locale.ITALIAN).format(Date(recording.createdAt)),
                        formatTime(recording.durationMs),
                        formatSize(recording.sizeBytes),
                        recording.fileName.substringAfterLast('.').uppercase(),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Opzioni") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Condividi") }, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text("Aggiungi alla Libreria") }, onClick = { menu = false; onAddToLibrary() })
                    DropdownMenuItem(text = { Text("Elimina") }, onClick = { menu = false; onDelete() })
                }
            }
        }
        if (playing && recording.durationMs > 0) {
            val positionMs = position()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 56.dp, end = 12.dp)) {
                Slider(
                    value = positionMs.coerceIn(0, recording.durationMs).toFloat(),
                    onValueChange = { onSeek(it.toLong()) },
                    valueRange = 0f..recording.durationMs.toFloat(),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(formatTime(positionMs), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(Locale.ITALIAN, bytes / 1_000_000.0)
    else -> "${(bytes / 1000).coerceAtLeast(1)} kB"
}
