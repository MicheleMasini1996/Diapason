package it.michele.diapason.ui.voice

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.pluralStringResource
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
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.MicPermissionGate
import it.michele.diapason.ui.components.NoteLanesGraph
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.formatCents
import it.michele.diapason.ui.tuner.intonationOf
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The Voice tab: see the note you sing, record yourself, and play your recordings back with
 * their notes. One microphone stream feeds the graph, the meter and the recording.
 */
@Composable
fun VoiceScreen(onOpenSettings: () -> Unit) {
    val voice: VoiceViewModel = viewModel()
    val recordings: RecordingsViewModel = viewModel()
    val page by recordings.page.collectAsStateWithLifecycle()
    val message by recordings.message.collectAsStateWithLifecycle()

    BackHandler(enabled = page != VoicePage.Live) {
        if (page is VoicePage.Player) recordings.showList() else recordings.showLive()
    }

    Box(Modifier.fillMaxSize()) {
        when (val p = page) {
            VoicePage.Live -> LivePage(voice, recordings, onOpenSettings)
            VoicePage.List -> RecordingsListPage(recordings)
            is VoicePage.Player -> RecordingPlayerPage(recordings, p.entryId)
        }
        // Right after REC: what was sung? (Can be answered later from the ⋮ menu.)
        val justSaved by recordings.justSaved.collectAsStateWithLifecycle()
        val library by recordings.library.collectAsStateWithLifecycle()
        library.recordings.firstOrNull { it.id == justSaved }?.let { recording ->
            DetailsDialog(
                heading = stringResource(R.string.recordings_what_did_you_sing),
                initialTitle = recording.title,
                initialArtist = recording.artist,
                initialDate = recording.date,
                suggestions = recordings::suggestions,
                dismissText = stringResource(R.string.recordings_later),
                onDismiss = recordings::titleAsked,
                onSave = { title, artist, date ->
                    recordings.setDetails(recording, title, artist, date)
                    recordings.titleAsked()
                },
            )
        }
        message?.let { text ->
            LaunchedEffect(text) {
                delay(3_500)
                recordings.consumeMessage()
            }
            Snackbar(Modifier.align(Alignment.BottomCenter).padding(16.dp)) { Text(text) }
        }
    }
}

@Composable
private fun LivePage(voice: VoiceViewModel, recordings: RecordingsViewModel, onOpenSettings: () -> Unit) {
    val list by recordings.entries.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_voice), onOpenSettings) {
            TextButton(onClick = recordings::showList) {
                Icon(Icons.Outlined.LibraryMusic, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.voice_recordings_button, list.size))
            }
        }
        MicPermissionGate(stringResource(R.string.voice_mic_reason)) {
            LiveContent(voice, recordings)
        }
    }
}

@Composable
private fun LiveContent(voice: VoiceViewModel, recordings: RecordingsViewModel) {
    val state by voice.state.collectAsStateWithLifecycle()
    val recorder by recordings.state.collectAsStateWithLifecycle()
    val tonePlaying by voice.tonePlaying.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    var confirmDiscard by remember { mutableStateOf(false) }
    // Long recordings can run with the screen off; while just singing, keep it on if asked.
    KeepScreenOn(settings.keepScreenOn && !recorder.recording)
    LifecycleResumeEffect(Unit) {
        voice.startListening()
        onPauseOrDispose { voice.stopListening() }
    }

    // One tick per display frame for the meter and the timer (only they read it).
    val frameState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frameState.longValue = it }
    }
    val frame = { frameState.longValue }
    val history = voice.history

    Column(Modifier.fillMaxSize()) {
        CurrentNote(state, settings.noteFormat, settings.voiceToleranceCents)
        NoteLanesGraph(
            curve = history.curve,
            window = {
                history.version.longValue // redraw on every new reading
                val newest = history.newestSeconds()
                (newest - WINDOW_SECONDS)..newest
            },
            centerHint = history::recentMedian,
            format = settings.noteFormat,
            tolerance = settings.voiceToleranceCents,
            target = state.target,
            onPickNote = voice::setTarget,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        )
        LevelBar(
            peak = { maxOf(recordings.engine.meter.peakLeft, recordings.engine.meter.peakRight) },
            frame = frame,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
        TargetBar(
            target = state.target,
            current = state.note,
            format = settings.noteFormat,
            tonePlaying = tonePlaying,
            onTarget = voice::setTarget,
            onPlay = voice::playTarget,
        )
        RecorderBar(
            vm = recordings,
            state = recorder,
            frame = frame,
            formatLabel = settings.recordingFormat.label,
            onDiscard = { confirmDiscard = true },
        )
        RangeBar(state, settings.noteFormat, voice::resetRange)
    }

    if (confirmDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.voice_discard_title),
            message = stringResource(R.string.voice_discard_message),
            confirmText = stringResource(R.string.voice_discard),
            onDismiss = { confirmDiscard = false },
            onConfirm = {
                recordings.discard()
                confirmDiscard = false
            },
        )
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
            .height(84.dp)
            .padding(horizontal = 20.dp),
    ) {
        if (note != null) {
            val label = NoteMath.label(note, format)
            Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.alpha(0.3f + 0.7f * state.alpha)) {
                Text(label.name, fontSize = 60.sp, fontWeight = FontWeight.Light, color = color)
                Text("${label.octave}", fontSize = 24.sp, color = color, modifier = Modifier.padding(bottom = 12.dp, start = 2.dp))
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(formatCents(state.cents), style = MaterialTheme.typography.headlineSmall, color = color)
                Text(
                    when {
                        abs(state.cents) <= tolerance -> stringResource(R.string.voice_in_tune)
                        state.cents < 0 -> stringResource(R.string.voice_flat)
                        else -> stringResource(R.string.voice_sharp)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text(stringResource(R.string.voice_sing_prompt), style = MaterialTheme.typography.headlineSmall, color = Palette.TextDim)
        }
    }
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
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
            if (target == null) {
                Text(
                    stringResource(R.string.voice_target_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { onTarget(current ?: 60) }) { Text(stringResource(R.string.voice_target_choose)) }
            } else {
                Text(stringResource(R.string.voice_target_label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { onTarget(target - 1) }) { Icon(Icons.Outlined.Remove, contentDescription = stringResource(R.string.voice_semitone_down)) }
                val label = NoteMath.label(target, format)
                Text(
                    "${label.name}${label.octave}",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.width(72.dp),
                    textAlign = TextAlign.Center,
                )
                IconButton(onClick = { onTarget(target + 1) }) { Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.voice_semitone_up)) }
                IconButton(onClick = onPlay) {
                    Icon(
                        if (tonePlaying) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp,
                        contentDescription = stringResource(if (tonePlaying) R.string.common_stop else R.string.voice_play_note),
                        tint = Palette.Accent,
                    )
                }
                IconButton(onClick = { onTarget(null) }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.voice_clear_target)) }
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
            .padding(start = 24.dp, end = 12.dp, bottom = 2.dp),
    ) {
        val low = state.lowest
        val high = state.highest
        Text(
            if (low != null && high != null) {
                val l = NoteMath.label(low, format)
                val hh = NoteMath.label(high, format)
                val semitones = pluralStringResource(R.plurals.voice_range_semitones, high - low, high - low)
                stringResource(R.string.voice_range, "${l.name}${l.octave}", "${hh.name}${hh.octave}", semitones)
            } else {
                stringResource(R.string.voice_range_empty)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (low != null) TextButton(onClick = onReset) { Text(stringResource(R.string.voice_range_reset)) }
    }
}

private const val WINDOW_SECONDS = 8.0
