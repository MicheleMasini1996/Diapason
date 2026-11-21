package it.michele.diapason.ui.tuner

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.MicPermissionGate
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun TunerScreen(onOpenSettings: () -> Unit) {
    val vm: TunerViewModel = viewModel()
    val settings by rememberAppSettings()
    var referenceDialog by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_tuner), onOpenSettings) {
            AssistChip(
                onClick = { referenceDialog = true },
                label = { Text("${NoteMath.label(MIDI_A4, settings.noteFormat).name} = ${formatReference(settings.a4)} Hz") },
            )
        }
        MicPermissionGate(stringResource(R.string.tuner_mic_reason)) {
            TunerContent(vm, settings.noteFormat, settings.tunerToleranceCents, settings.keepScreenOn)
        }
    }

    if (referenceDialog) {
        ReferenceDialog(
            current = settings.a4,
            noteName = NoteMath.label(MIDI_A4, settings.noteFormat).name,
            onChange = vm::setReferencePitch,
            onDismiss = { referenceDialog = false },
        )
    }
}

@Composable
private fun TunerContent(vm: TunerViewModel, format: NoteFormat, tolerance: Int, keepScreenOn: Boolean) {
    val state by vm.state.collectAsStateWithLifecycle()
    val tonePlaying by vm.tonePlaying.collectAsStateWithLifecycle()
    val haptic = LocalHapticFeedback.current
    KeepScreenOn(keepScreenOn)

    // The microphone is on only while this screen is visible.
    LifecycleResumeEffect(Unit) {
        vm.startListening()
        onPauseOrDispose { vm.stopListening() }
    }
    LaunchedEffect(Unit) {
        vm.inTuneEvents.collect { haptic.performHapticFeedback(HapticFeedbackType.Confirm) }
    }

    val note = state.note
    val intonation = if (note != null) intonationOf(state.cents, tolerance) else null
    val color = intonation?.color ?: Palette.TextDim

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        InstrumentPicker(state.instrument, vm::selectInstrument)

        Gauge(
            cents = if (note != null) state.cents.toFloat() else 0f,
            active = note != null,
            tolerance = tolerance,
            color = color,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
        )

        // Note name, faded out during the short hold after the sound stops.
        val shown = note ?: state.lastNote
        Box(Modifier.height(132.dp), contentAlignment = Alignment.Center) {
            if (shown != null) {
                val label = NoteMath.label(shown, format)
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.alpha(if (note != null) 0.25f + 0.75f * state.alpha else 0.25f),
                ) {
                    Text(label.name, fontSize = 96.sp, fontWeight = FontWeight.Light, color = color)
                    Text(
                        "${label.octave}",
                        fontSize = 36.sp,
                        color = color,
                        modifier = Modifier.padding(bottom = 18.dp, start = 2.dp),
                    )
                }
            } else {
                Text(stringResource(R.string.tuner_play_prompt), style = MaterialTheme.typography.titleLarge, color = Palette.TextDim)
            }
        }

        Text(
            when {
                note == null -> stringResource(R.string.tuner_listening)
                intonation == Intonation.IN_TUNE -> stringResource(R.string.tuner_in_tune)
                state.cents < 0 -> stringResource(R.string.tuner_flat)
                else -> stringResource(R.string.tuner_sharp)
            },
            style = MaterialTheme.typography.titleMedium,
            color = color,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (note != null) "${formatCents(state.cents)}   ·   ${formatHz(state.frequency)}" else " ",
            style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (!state.instrument.isChromatic) {
            Spacer(Modifier.height(20.dp))
            StringRow(
                instrument = state.instrument,
                format = format,
                highlighted = state.referenceString,
                locked = state.lockedString,
                onTap = vm::toggleString,
            )
            Text(
                stringResource(if (state.lockedString != null) R.string.tuner_string_locked else R.string.tuner_string_auto),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        Spacer(Modifier.height(20.dp))
        val reference = NoteMath.label(state.referenceNote, format)
        FilledTonalButton(onClick = vm::toggleReferenceTone) {
            Icon(if (tonePlaying) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (tonePlaying) stringResource(R.string.tuner_tone_stop) else stringResource(R.string.tuner_tone_play, reference.toString()))
        }

        if (state.micError) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(
                    stringResource(R.string.tuner_mic_error),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InstrumentPicker(selected: Instrument, onSelect: (Instrument) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { open = true },
            label = { Text(stringResource(selected.label)) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Instrument.entries.forEach { instrument ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(instrument.label),
                            fontWeight = if (instrument == selected) FontWeight.Bold else FontWeight.Normal,
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(instrument)
                    },
                )
            }
        }
    }
}

/**
 * Needle gauge from −50 to +50 cents. The green band is the in-tune zone; the needle moves with
 * a spring so it looks calm but still reacts quickly.
 */
@Composable
private fun Gauge(cents: Float, active: Boolean, tolerance: Int, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    val animated by animateFloatAsState(
        targetValue = cents.coerceIn(-50f, 50f),
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "needle",
    )
    val outline = MaterialTheme.colorScheme.outline
    val dim = Palette.TextDim
    Canvas(modifier.aspectRatio(2f)) {
        val sweep = 140f // degrees covered by ±50 cents
        val radius = size.width * 0.42f
        val center = Offset(size.width / 2, size.height * 0.95f)
        fun angleOf(c: Float) = Math.toRadians((-90.0 + c / 50.0 * sweep / 2))
        fun point(c: Float, r: Float): Offset {
            val a = angleOf(c)
            return Offset(center.x + r * cos(a).toFloat(), center.y + r * sin(a).toFloat())
        }
        val arcTopLeft = Offset(center.x - radius, center.y - radius)
        val arcSize = Size(radius * 2, radius * 2)

        // Background arc and in-tune band.
        drawArc(outline, startAngle = -90f - sweep / 2, sweepAngle = sweep, useCenter = false,
            topLeft = arcTopLeft, size = arcSize, style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round))
        val band = tolerance / 50f * sweep / 2
        drawArc(Palette.Good.copy(alpha = 0.8f), startAngle = -90f - band, sweepAngle = band * 2, useCenter = false,
            topLeft = arcTopLeft, size = arcSize, style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round))

        // Ticks every 10 cents, longer at 0 and at the ends.
        for (c in -50..50 step 10) {
            val long = c == 0 || c == -50 || c == 50
            val inner = radius - (if (long) 30.dp else 20.dp).toPx()
            drawLine(dim, point(c.toFloat(), inner), point(c.toFloat(), radius - 12.dp.toPx()), strokeWidth = (if (long) 3 else 2).dp.toPx())
        }

        // Needle.
        val needleColor = if (active) color else dim.copy(alpha = 0.5f)
        drawLine(needleColor, center, point(animated, radius - 4.dp.toPx()), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(needleColor, radius = 9.dp.toPx(), center = center)
    }
}

@Composable
private fun StringRow(instrument: Instrument, format: NoteFormat, highlighted: Int?, locked: Int?, onTap: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        instrument.strings.forEachIndexed { i, midi ->
            val label = NoteMath.label(midi, format)
            val isLocked = locked == i
            FilterChip(
                selected = highlighted == i,
                onClick = { onTap(i) },
                label = { Text("${label.name}${label.octave}") },
                leadingIcon = if (isLocked) {
                    { Icon(Icons.Outlined.Lock, contentDescription = stringResource(R.string.tuner_string_locked_desc), modifier = Modifier.width(16.dp)) }
                } else {
                    null
                },
                border = if (isLocked) BorderStroke(1.5.dp, Palette.Accent) else null,
            )
        }
    }
}

/** Dialog to change the reference A, shared by the tuner and the piano. */
@Composable
internal fun ReferenceDialog(current: Double, noteName: String, onChange: (Double) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.tuner_reference_title, noteName)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onChange(current - 1) }) { Text("−", fontSize = 28.sp) }
                    Text(
                        "${formatReference(current)} Hz",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.width(150.dp),
                        textAlign = TextAlign.Center,
                    )
                    TextButton(onClick = { onChange(current + 1) }) { Text("+", fontSize = 28.sp) }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                    ReferencePitch.PRESETS.forEach { hz ->
                        FilterChip(
                            selected = current == hz,
                            onClick = { onChange(hz) },
                            label = { Text(formatReference(hz)) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.tuner_reference_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_done)) } },
    )
}
