package it.michele.diapason.ui.library

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.audio.recorder.RecordingGuide
import it.michele.diapason.audio.recorder.TakeState
import it.michele.diapason.audio.separation.BatteryExemption
import it.michele.diapason.audio.separation.SeparationService
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.PitchCurve
import it.michele.diapason.ui.components.RecordedNotesGraph
import it.michele.diapason.ui.components.TakeCurve
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.TrackCurve
import it.michele.diapason.ui.components.TuningLine
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.formatTimePrecise
import it.michele.diapason.ui.components.hasMicPermission
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.components.shareAudioFile
import it.michele.diapason.ui.components.CutEditor
import it.michele.diapason.ui.components.CutTarget
import it.michele.diapason.ui.components.SplitInfo
import it.michele.diapason.library.removedParts
import it.michele.diapason.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Rough size of the separated file, shown in the separation explanation. */
private const val SEPARATION_MB_PER_MINUTE = 12

private sealed interface SongDialog {
    data object EditInfo : SongDialog
    data object Trim : SongDialog
    data object Share : SongDialog
    data class TrimTake(val take: Take) : SongDialog
    data object Delete : SongDialog
    data class SaveLoop(val range: LoopRange) : SongDialog
    data class RenameLoop(val loop: SavedLoop) : SongDialog
    data class RenameTake(val take: Take) : SongDialog
    data class DeleteTake(val take: Take) : SongDialog
}

/** The practice page of one song: player, speed/pitch, loops, recordings and notes. */
@Composable
fun SongScreen(vm: LibraryViewModel, song: Song, onBack: () -> Unit) {
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    // Also the lyrics and chords added to other versions of the song (same title).
    val documents = remember(library, song) { library.documentsFor(song) }
    var dialog by remember { mutableStateOf<SongDialog?>(null) }
    var tab by rememberSaveable { mutableStateOf(0) }
    val cutting by vm.cutting.collectAsStateWithLifecycle()

    LaunchedEffect(song.id) { vm.engine.open(song) }
    // Key, cuts to suggest and scores: worked out in the background when something is missing.
    LaunchedEffect(song) { vm.coach.refresh(song.id) }

    // Poll the play position ~30 times a second while the page is visible.
    val position by produceState(0L, song.id) {
        while (true) {
            value = vm.engine.positionMs
            delay(33)
        }
    }
    // Keyed by the file: a cut for good makes a new one.
    val peaks by produceState<FloatArray?>(null, song.id, song.fileName) { value = vm.waveform(song) }
    val duration = player.durationMs.takeIf { it > 0 } ?: song.durationMs

    // Android stops the microphone for apps in the background: end the take cleanly instead.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (takeState.isRecording) vm.takes.stopRecording() }

    Column(Modifier.fillMaxSize()) {
        SongTopBar(song, onBack, onEdit = { dialog = SongDialog.EditInfo }, onTrim = { dialog = SongDialog.Trim }, onShare = { dialog = SongDialog.Share }, onDelete = { dialog = SongDialog.Delete })

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            player.error?.let { error ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                        .clickable { vm.engine.consumeError() },
                ) { Text(error, modifier = Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onErrorContainer) }
            }

            // Other versions of this song (same title): one tap to switch.
            val versions = remember(library, song) { vm.versionsOf(library, song) }
            if (versions.size > 1) VersionChips(versions.map { it to versionLabel(library, it) }, song, onPick = vm::openSong)
            // Talk before or after a rehearsal recording: offer to cut it.
            song.trimSuggestion?.takeIf { !song.trimReviewed }?.let { range ->
                TrimSuggestion(
                    text = trimSuggestionText(range, duration, singing = false),
                    onAccept = { vm.setSongTrim(song, range.startMs, range.endMs) },
                    onReview = { dialog = SongDialog.Trim },
                    onDismiss = { vm.dismissSongTrim(song) },
                )
            }

            Spacer(Modifier.height(8.dp))
            WaveformBar(
                peaks = peaks,
                positionMs = position,
                durationMs = duration,
                loopA = player.loopA,
                loopB = player.loopB,
                loopActive = player.loop != null,
                onSeek = vm.engine::seekTo,
                removed = song.removedParts(duration),
            )
            TimeRow(position, duration)
            Spacer(Modifier.height(8.dp))
            TransportRow(
                state = player,
                onToggle = vm.engine::togglePlay,
                onBack = { vm.engine.seekBy(-5_000) },
                onForward = { vm.engine.seekBy(5_000) },
                onA = vm.engine::toggleLoopA,
                onB = vm.engine::toggleLoopB,
            )
            LoopStatus(
                a = player.loopA,
                b = player.loopB,
                enabled = player.loopEnabled,
                onToggle = vm.engine::setLoopEnabled,
                onClear = vm.engine::clearLoop,
                onSave = { range -> dialog = SongDialog.SaveLoop(range) },
            )

            Spacer(Modifier.height(12.dp))
            SpeedCard(player.speed, vm.engine::setSpeed)
            Spacer(Modifier.height(12.dp))
            PitchCard(player.semitones, player.cents, vm.engine::setPitch)
            Spacer(Modifier.height(12.dp))
            SeparationCard(vm, song, player)

            Spacer(Modifier.height(12.dp))
            PrimaryTabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.background) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.song_tab_loops, song.loops.size)) })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.song_tab_takes, song.takes.size)) })
                Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text(stringResource(R.string.docs_tab, documents.size)) })
                Tab(selected = tab == 3, onClick = { tab = 3 }, text = { Text(stringResource(R.string.song_tab_notes)) })
            }
            Spacer(Modifier.height(8.dp))
            when (tab) {
                0 -> LoopsTab(
                    song = song,
                    activeLoop = player.loop,
                    onPlay = { vm.engine.setLoop(LoopRange(it.startMs, it.endMs)); vm.engine.play() },
                    onRename = { dialog = SongDialog.RenameLoop(it) },
                    onDelete = { vm.deleteLoop(song, it) },
                )
                1 -> TakesTab(
                    vm = vm,
                    song = song,
                    takeState = takeState,
                    onRename = { dialog = SongDialog.RenameTake(it) },
                    onTrim = { dialog = SongDialog.TrimTake(it) },
                    onDelete = { dialog = SongDialog.DeleteTake(it) },
                )
                2 -> DocumentsTab(vm, song, documents)
                3 -> NotesTab(song = song, onSave = { vm.saveNotes(song, it) })
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    when (val d = dialog) {
        null -> Unit
        SongDialog.EditInfo -> DetailsDialog(
            heading = stringResource(R.string.song_edit_title),
            initialTitle = song.title,
            initialArtist = song.artist,
            initialDate = song.date.takeIf { it > 0 } ?: song.addedAt,
            suggestions = { vm.titleSuggestions(it, exceptId = song.id) },
            onDismiss = { dialog = null },
            onSave = { t, a, d -> vm.editSongInfo(song, t.ifBlank { song.title }, a, d); dialog = null },
        )
        SongDialog.Share -> ShareSongDialog(vm, song, onDismiss = { dialog = null })
        SongDialog.Trim -> {
            // The cut page plays the file on its own: the song stops meanwhile.
            LaunchedEffect(Unit) {
                vm.engine.pause()
                vm.takes.stopPlayback()
            }
            CutEditor(
                target = CutTarget(
                    name = song.title,
                    file = vm.repository.songFile(song),
                    waveformCache = vm.cutWaveformCache(song),
                    durationMs = duration,
                    removed = song.removedParts(duration),
                    suggestion = song.trimSuggestion,
                    split = SplitInfo(
                        songs = true,
                        defaultTitle = song.title,
                        deleteNote = song.takes.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.cut_delete_takes, it, it) },
                    ),
                    forGoodNote = if (song.takes.any { it.withBase }) stringResource(R.string.cut_note_takes) else null,
                ),
                busy = cutting,
                onDismiss = { dialog = null },
                onSave = { removed, total -> vm.setSongCut(song, removed, total); dialog = null },
                onCutForGood = { removed, total -> vm.cutSongForGood(song, removed, total) { dialog = null } },
                onSplit = { removed, splits, titles, deleteOriginal, total ->
                    vm.splitSong(song, removed, splits, titles, deleteOriginal, total) { dialog = null }
                },
            )
        }
        is SongDialog.TrimTake -> {
            val take = song.takes.firstOrNull { it.id == d.take.id } ?: d.take
            LaunchedEffect(Unit) {
                vm.engine.pause()
                vm.takes.stopPlayback()
            }
            CutEditor(
                target = CutTarget(
                    name = "${take.label} · ${song.title}",
                    file = vm.repository.takeFile(take),
                    waveformCache = vm.cutWaveformCache(take),
                    durationMs = take.durationMs,
                    removed = take.removedParts(),
                    suggestion = take.trimSuggestion,
                    forGoodNote = if (take.withBase) stringResource(R.string.cut_note_take_over_base) else null,
                ),
                busy = cutting,
                onDismiss = { dialog = null },
                onSave = { removed, total -> vm.setTakeCut(song, take, removed, total); dialog = null },
                onCutForGood = { removed, total -> vm.cutTakeForGood(song, take, removed, total) { dialog = null } },
            )
        }
        SongDialog.Delete -> ConfirmDialog(
            title = stringResource(R.string.song_delete_title),
            message = stringResource(R.string.song_delete_message, song.title),
            onDismiss = { dialog = null },
            onConfirm = { dialog = null; vm.deleteSong(song) },
        )
        is SongDialog.SaveLoop -> TextInputDialog(
            title = stringResource(R.string.song_save_loop),
            label = stringResource(R.string.song_loop_name_hint),
            initial = stringResource(R.string.song_loop_default_name, song.loops.size + 1),
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.saveLoop(song, name, d.range); dialog = null; tab = 0 },
        )
        is SongDialog.RenameLoop -> TextInputDialog(
            title = stringResource(R.string.song_rename_loop_title),
            label = stringResource(R.string.song_field_name),
            initial = d.loop.name,
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.renameLoop(song, d.loop, name); dialog = null },
        )
        is SongDialog.RenameTake -> TextInputDialog(
            title = stringResource(R.string.song_rename_take_title),
            label = stringResource(R.string.song_field_name),
            initial = d.take.name,
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.renameTake(song, d.take.id, name); dialog = null },
        )
        is SongDialog.DeleteTake -> ConfirmDialog(
            title = stringResource(R.string.song_delete_take_title),
            message = stringResource(R.string.song_delete_take_message, d.take.label),
            onDismiss = { dialog = null },
            onConfirm = { vm.deleteTake(song, d.take.id); dialog = null },
        )
    }
}

/** Voice/base separation: start it, follow it, then mix the two parts. */
@Composable
private fun SeparationCard(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    val separation by vm.separation.state.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDelete by remember { mutableStateOf(false) }
    // When the separated file appears (or is deleted), the player switches to it seamlessly.
    LaunchedEffect(song.stemsFileName) { vm.engine.refreshStems(song) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.song_sep_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (song.stemsFileName != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.song_sep_delete)) }
                }
            }
            val running = separation.step
            val separatingThis = separation.songId == song.id && running != null
            val coachWorking by vm.coach.working.collectAsStateWithLifecycle()
            if (separatingThis) {
                // With the app on screen the processor runs at full speed: the screen stays on.
                KeepScreenOn(settings.keepScreenOn)
                val (text, progress) = SeparationService.describe(context, running!!)
                Text(text)
                if (progress >= 0) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Text(
                    stringResource(R.string.song_sep_background),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = vm::cancelSeparation) { Text(stringResource(R.string.common_cancel)) }
            }
            // The original voice and the takes, as layers over the base.
            VoiceChoices(vm, song, player)
            if (song.stemsFileName != null || player.voiceTakeIds.isNotEmpty()) {
                val several = player.heardVoices.size > 1
                StemSlider(stringResource(if (several) R.string.song_stem_voices else R.string.song_stem_voice), player.voiceVolume) {
                    vm.engine.setStemVolumes(it, player.baseVolume)
                }
                StemSlider(stringResource(R.string.song_stem_backing), player.baseVolume) { vm.engine.setStemVolumes(player.voiceVolume, it) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        Triple(R.string.song_mix_all, 1f, 1f),
                        Triple(R.string.song_mix_backing_only, 0f, 1f),
                        Triple(R.string.song_mix_voice_only, 1f, 0f),
                    ).forEach { (label, v, b) ->
                        FilterChip(
                            selected = player.voiceVolume == v && player.baseVolume == b,
                            onClick = { vm.engine.setStemVolumes(v, b) },
                            label = { Text(stringResource(label)) },
                        )
                    }
                }
                if (several) {
                    // Each voice against the others, e.g. the lead louder than a harmony.
                    Text(
                        stringResource(R.string.voice_balance),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // A tap on a name shows that voice's score and notes (highlighted).
                    val focus = player.focusVoice
                    voiceOrder(song).filter { it in player.heardVoices }.forEach { voice ->
                        StemSlider(
                            voiceName(song, voice), player.balanceOf(voice), labelWidth = 96.dp,
                            highlighted = voice == focus, onLabelClick = { vm.engine.focusOn(voice) },
                        ) { vm.engine.setVoiceBalance(voice, it) }
                    }
                    focus?.let {
                        Text(
                            stringResource(R.string.voice_focus, voiceName(song, it)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                ScoreSummary(vm, song, player, working = song.id in coachWorking)
                VoiceNotes(vm, song, player)
            }
            if (song.stemsFileName == null && !separatingThis) {
                if (running != null) {
                    Text(
                        stringResource(R.string.song_sep_other_running),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        stringResource(R.string.song_sep_intro),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    separation.error?.takeIf { it.first == song.id }?.let { (_, message) ->
                        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    FilledTonalButton(onClick = {
                        vm.startSeparation(song)
                        scope.launch { BatteryExemption.askOnce(context) }
                    }) { Text(stringResource(R.string.song_sep_start)) }
                    val firstTime = if (!vm.separation.models.isReady) stringResource(R.string.song_sep_first_download) + " " else ""
                    val minutes = (song.durationMs * 2 / 60_000).coerceAtLeast(1)
                    val cost = if (song.durationMs > 0) {
                        stringResource(R.string.song_sep_cost, minutes, SEPARATION_MB_PER_MINUTE)
                    } else {
                        stringResource(R.string.song_sep_cost_no_duration, SEPARATION_MB_PER_MINUTE)
                    }
                    Text(
                        firstTime + cost,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        val mb = vm.stemsSizeBytes(song) / 1_000_000
        ConfirmDialog(
            title = stringResource(R.string.song_sep_delete_title),
            message = stringResource(R.string.song_sep_delete_message, mb),
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                vm.deleteStems(song)
            },
        )
    }
}

/** The versions of a song, by date ("13 Oct 2026 - bridge"); the open one is highlighted. */
@Composable
private fun VersionChips(versions: List<Pair<Song, String>>, current: Song, onPick: (Song) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        Text(
            stringResource(R.string.song_versions),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(versions, key = { it.first.id }) { (v, label) ->
                FilterChip(
                    selected = v.id == current.id,
                    onClick = { if (v.id != current.id) onPick(v) },
                    label = { Text(label) },
                )
            }
        }
    }
}

/** Result of reading the notes of the separated voice. */
private sealed interface VoiceNotesState {
    data object Reading : VoiceNotesState
    data class Ready(val track: PitchTrack?) : VoiceNotesState
}

/**
 * The notes sung in the separated voice, scrolling past the playhead as the song plays. They are
 * moved like the player's transposition, so they show what to sing in the current key.
 */
@Composable
private fun VoiceNotes(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    val settings by rememberAppSettings()
    // The notes of the voice in focus: the last one turned on, the original one or a take.
    val focus = player.focusVoice ?: return
    val take = song.takes.firstOrNull { it.id == focus }
    if (take == null && song.stemsFileName == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.song_voice_notes), modifier = Modifier.weight(1f))
        Switch(checked = settings.showVoiceNotes, onCheckedChange = vm::setShowVoiceNotes)
    }
    if (!settings.showVoiceNotes) return
    val notes by produceState<VoiceNotesState>(VoiceNotesState.Reading, song.stemsFileName, take?.id) {
        value = VoiceNotesState.Reading
        value = VoiceNotesState.Ready(if (take != null) vm.takeTrack(take) else vm.voiceNotes(song))
    }
    // The other voices heard (e.g. the second singer): drawn grey behind, to see the two parts together.
    val otherIds = player.heardVoices.filter { it != focus && player.balanceOf(it) > 0f }
    val otherTracks by produceState(emptyList<Pair<Take?, PitchTrack>>(), otherIds, song.stemsFileName) {
        value = otherIds.mapNotNull { id ->
            val t = song.takes.firstOrNull { it.id == id }
            val track = if (t != null) vm.takeTrack(t) else vm.voiceNotes(song)
            track?.let { t to it }
        }
    }
    // The key of the base, once worked out: its A is the reference, notes outside it turn red,
    // its notes are tinted.
    val (key, measuring) = rememberSongKey(vm, song)
    when (val n = notes) {
        VoiceNotesState.Reading -> Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.song_voice_notes_reading),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is VoiceNotesState.Ready -> {
            val track = n.track
            // A song without singing (e.g. already a backing track): its "voice" is near silence.
            if (track == null || track.hz.count { !it.isNaN() } < track.hz.size / 100) {
                Text(
                    stringResource(R.string.song_voice_notes_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            val shift = wholeSemitones(player.semitones, player.cents)
            val reference = TuningReference.ofBase(key, settings.a4)
            val curve: PitchCurve = remember(track, take, reference.a4, shift) {
                if (take != null) TakeCurve(track, take, reference.a4, shift.toDouble()) else TrackCurve(track, reference.a4, shift.toDouble())
            }
            val others: List<PitchCurve> = remember(otherTracks, reference.a4, shift) {
                otherTracks.map { (t, tr) -> if (t != null) TakeCurve(tr, t, reference.a4, shift.toDouble()) else TrackCurve(tr, reference.a4, shift.toDouble()) }
            }
            // Song time: at any speed the playhead stays on the note being sung.
            val transport = remember(song.id, take?.id) { songTransport(vm, song) }
            val k = key
            TuningLine(reference, settings.noteFormat, measuring = measuring)
            RecordedNotesGraph(
                curve = curve,
                transport = transport,
                format = settings.noteFormat,
                tolerance = settings.voiceToleranceCents,
                colorOf = k?.let { keyColors(it, shift, settings.voiceToleranceCents) },
                scale = k?.let { { seconds -> keyScale(it, seconds, shift) } },
                others = others,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
                    .clipToBounds(),
            )
        }
    }
}

@Composable
private fun StemSlider(
    label: String,
    value: Float,
    labelWidth: Dp = 56.dp,
    highlighted: Boolean = false,
    onLabelClick: (() -> Unit)? = null,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (highlighted) MaterialTheme.colorScheme.primary else Color.Unspecified,
            fontWeight = if (highlighted) FontWeight.Bold else null,
            modifier = Modifier
                .width(labelWidth)
                .then(if (onLabelClick != null) Modifier.clickable(onClick = onLabelClick) else Modifier),
        )
        Slider(value = value, onValueChange = onChange, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.player_percent, (value * 100).roundToInt()), modifier = Modifier.width(48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}

@Composable
private fun SongTopBar(song: Song, onBack: () -> Unit, onEdit: () -> Unit, onTrim: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.song_back_to_library)) }
        Column(
            Modifier
                .weight(1f)
                .clickable(onClick = onEdit),
        ) {
            Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (song.artist.isNotBlank()) {
                Text(
                    song.artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_options)) }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.song_menu_edit)) }, onClick = { menu = false; onEdit() })
                DropdownMenuItem(text = { Text(stringResource(R.string.cut_menu)) }, onClick = { menu = false; onTrim() })
                DropdownMenuItem(text = { Text(stringResource(R.string.share_menu)) }, onClick = { menu = false; onShare() })
                DropdownMenuItem(text = { Text(stringResource(R.string.song_menu_delete)) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@Composable
private fun LoopStatus(
    a: Long?,
    b: Long?,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onClear: () -> Unit,
    onSave: (LoopRange) -> Unit,
) {
    if (a == null && b == null) {
        Text(
            stringResource(R.string.song_loop_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        return
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 4.dp)) {
            Icon(Icons.Outlined.Repeat, contentDescription = null, tint = if (enabled) Palette.Accent else Palette.TextDim)
            Spacer(Modifier.width(8.dp))
            val end = b?.let(::formatTimePrecise) ?: stringResource(R.string.song_loop_press_b)
            Text(
                "${a?.let(::formatTimePrecise) ?: "—"}  →  $end",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (a != null && b != null) {
                Switch(checked = enabled, onCheckedChange = onToggle)
                IconButton(onClick = { onSave(LoopRange(a, b)) }) {
                    Icon(Icons.Outlined.Save, contentDescription = stringResource(R.string.song_save_loop))
                }
            }
            TextButton(onClick = onClear) { Text(stringResource(R.string.song_loop_clear)) }
        }
    }
}

@Composable
private fun LoopsTab(
    song: Song,
    activeLoop: LoopRange?,
    onPlay: (SavedLoop) -> Unit,
    onRename: (SavedLoop) -> Unit,
    onDelete: (SavedLoop) -> Unit,
) {
    if (song.loops.isEmpty()) {
        EmptyHint(stringResource(R.string.song_loops_empty))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        song.loops.forEach { loop ->
            val active = activeLoop?.startMs == loop.startMs && activeLoop.endMs == loop.endMs
            var menu by remember { mutableStateOf(false) }
            Surface(
                color = if (active) Palette.Accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPlay(loop) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp)) {
                    Icon(Icons.Outlined.Repeat, null, tint = if (active) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(loop.name, fontWeight = FontWeight.Medium)
                        Text(
                            "${formatTimePrecise(loop.startMs)} → ${formatTimePrecise(loop.endMs)}  ·  ${formatTime(loop.endMs - loop.startMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_loop_options))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.song_rename)) }, onClick = { menu = false; onRename(loop) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.song_delete)) }, onClick = { menu = false; onDelete(loop) })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TakesTab(
    vm: LibraryViewModel,
    song: Song,
    takeState: TakeState,
    onRename: (Take) -> Unit,
    onTrim: (Take) -> Unit,
    onDelete: (Take) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var withBase by rememberSaveable { mutableStateOf(true) }
    // What plays in the headphones besides the base while recording: the voices heard in the
    // player, at their volume, until other ones are picked here.
    val player by vm.engine.state.collectAsStateWithLifecycle()
    var pickedGuide by rememberSaveable(song.id) { mutableStateOf<List<String>?>(null) }
    var pickedGuideVolume by rememberSaveable(song.id) { mutableStateOf<Float?>(null) }
    val playerMix = player.songId == song.id
    val guide = pickedGuide ?: if (playerMix) player.heardVoices else emptyList()
    val guideVolume = pickedGuideVolume ?: if (playerMix) player.voiceVolume else 1f
    var micDenied by remember { mutableStateOf(false) }
    val start = { vm.takes.startRecording(song, withBase, if (withBase) recordingGuide(song, guide, guideVolume) else RecordingGuide.BaseOnly) }
    // Get the guide's takes ready now, so they are heard from the first second.
    val guideTakes = if (withBase && takeState.recordingSongId == null) guide.filter { id -> song.takes.any { it.id == id } } else emptyList()
    LaunchedEffect(song.id, guideTakes) { vm.engine.prepareTakes(song.takes.filter { it.id in guideTakes }) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) start()
    }
    val recordingHere = takeState.recordingSongId == song.id

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RecordButton(
                    recording = recordingHere,
                    onClick = {
                        when {
                            recordingHere -> vm.takes.stopRecording()
                            context.hasMicPermission() -> start()
                            else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
                Spacer(Modifier.width(16.dp))
                if (recordingHere) {
                    RecordingInfo(vm, takeState)
                } else {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.song_play_backing_while_recording), modifier = Modifier.weight(1f))
                            Switch(checked = withBase, onCheckedChange = { withBase = it })
                        }
                        Text(
                            stringResource(if (withBase) R.string.song_headphones_hint else R.string.song_record_voice_only_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (withBase && !recordingHere) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    GuideChoice(
                        song = song,
                        guide = guide,
                        volume = guideVolume,
                        onGuide = { pickedGuide = ArrayList(it) },
                        onVolume = { pickedGuideVolume = it },
                    )
                }
            }
            if (micDenied) {
                Text(
                    stringResource(R.string.song_mic_permission_needed),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }

    Spacer(Modifier.height(8.dp))
    if (song.takes.isEmpty()) {
        EmptyHint(stringResource(R.string.song_takes_empty))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        song.takes.sortedByDescending { it.createdAt }.forEach { take ->
            TakeRow(
                take = take,
                playing = takeState.playingTakeId == take.id,
                playingWithBase = takeState.playingTakeId == take.id && takeState.playingWithBase,
                vm = vm,
                song = song,
                onPlay = { base -> vm.takes.play(song, take, base) },
                onStop = vm.takes::stopPlayback,
                onSync = { delta -> vm.adjustTakeSync(song, take.id, delta) },
                onRename = { onRename(take) },
                onTrim = { onTrim(take) },
                onShare = { scope.launch { context.shareAudioFile(vm.repository.takeFile(take), "${song.title} - ${take.label}", take.removedParts(), take.durationMs) } },
                onDelete = { onDelete(take) },
            )
        }
    }
}

@Composable
private fun RecordButton(recording: Boolean, onClick: () -> Unit) {
    val pulse by animateFloatAsState(if (recording) 1f else 0f, label = "rec")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(64.dp)
            .background(Palette.Bad.copy(alpha = 0.15f + 0.15f * pulse), CircleShape)
            .clickable(onClick = onClick),
    ) {
        Icon(
            if (recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
            contentDescription = stringResource(if (recording) R.string.song_stop_recording else R.string.song_record),
            tint = Palette.Bad,
            modifier = Modifier.size(36.dp),
        )
    }
}

@Composable
private fun RecordingInfo(vm: LibraryViewModel, state: TakeState) {
    val elapsed by produceState(0L, state.recordingStartedAt) {
        while (true) {
            value = android.os.SystemClock.elapsedRealtime() - state.recordingStartedAt
            delay(100)
        }
    }
    val level by produceState(0f) {
        var smooth = 0f
        while (true) {
            // getMaxAmplitude returns the peak since the last call; smooth it so the meter is readable.
            smooth = maxOf(vm.takes.level(), smooth * 0.85f)
            value = smooth
            delay(50)
        }
    }
    Column {
        Text(stringResource(R.string.song_recording_elapsed, formatTime(elapsed)), fontWeight = FontWeight.Medium, color = Palette.Bad)
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(4.dp)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(level.coerceIn(0f, 1f))
                    .height(8.dp)
                    .background(if (level > 0.9f) Palette.Bad else Palette.Good, RoundedCornerShape(4.dp)),
            )
        }
        Text(
            stringResource(if (state.recordingWithBase) R.string.song_recording_with_backing else R.string.song_recording_voice_only),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TakeRow(
    vm: LibraryViewModel,
    song: Song,
    take: Take,
    playing: Boolean,
    playingWithBase: Boolean,
    onPlay: (withBase: Boolean) -> Unit,
    onStop: () -> Unit,
    onSync: (Long) -> Unit,
    onRename: () -> Unit,
    onTrim: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        color = if (playing) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(take.label, fontWeight = FontWeight.Medium)
                        scoreLabel(take.score)?.let { ScorePill(it) }
                    }
                    val locale = LocalConfiguration.current.locales[0]
                    val date = java.text.SimpleDateFormat("d MMM, HH:mm", locale).format(java.util.Date(take.createdAt))
                    val backing = if (take.withBase) {
                        " · " + stringResource(R.string.song_take_backing_speed, (take.speed * 100).roundToInt())
                    } else {
                        ""
                    }
                    Text(
                        "$date · ${formatTime(take.durationMs)}$backing",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_take_options))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                            text = { Text(stringResource(R.string.song_rename)) },
                            onClick = { menu = false; onRename() },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.ContentCut, null) },
                            text = { Text(stringResource(R.string.cut_menu)) },
                            onClick = { menu = false; onTrim() },
                        )
                        // Only a take heard over the song can stand in for one of its singers.
                        if (take.withBase) {
                            DropdownMenuItem(
                                leadingIcon = { Checkbox(checked = take.songSinger, onCheckedChange = null) },
                                text = { Text(stringResource(R.string.take_song_singer)) },
                                onClick = { menu = false; vm.setTakeSinger(song, take.id, !take.songSinger) },
                            )
                        }
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Share, null) },
                            text = { Text(stringResource(R.string.song_share)) },
                            onClick = { menu = false; onShare() },
                        )
                        DropdownMenuItem(
                            leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                            text = { Text(stringResource(R.string.song_delete)) },
                            onClick = { menu = false; onDelete() },
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (playing) {
                    FilledTonalButton(onClick = onStop) {
                        Icon(Icons.Filled.Stop, null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.common_stop))
                    }
                } else {
                    AssistChip(
                        onClick = { onPlay(false) },
                        label = { Text(stringResource(R.string.song_listen)) },
                        leadingIcon = { Icon(Icons.Outlined.PlayArrow, null) },
                    )
                    if (take.withBase) {
                        AssistChip(
                            onClick = { onPlay(true) },
                            label = { Text(stringResource(R.string.song_with_backing)) },
                            leadingIcon = { Icon(Icons.Outlined.Headphones, null) },
                        )
                    }
                }
            }
            // Talk before the singing: offer to cut it (the score then ignores it).
            take.trimSuggestion?.takeIf { !take.trimReviewed }?.let { range ->
                TrimSuggestion(
                    text = trimSuggestionText(range, take.durationMs, singing = true),
                    onAccept = { vm.setTakeTrim(song, take, range.startMs, range.endMs) },
                    onReview = onTrim,
                    onDismiss = { vm.dismissTakeTrim(song, take) },
                )
            }
            if (playing) TakeNotes(vm, song, take, playingWithBase)
            if (playingWithBase) {
                // The delay is measured, but some phones under-report Bluetooth's: let the user line
                // the voice up by ear (the next takes with the same headphones learn it).
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.song_voice_sync, take.syncOffsetMs),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onSync(+25) }) { Text(stringResource(R.string.song_voice_earlier)) }
                    TextButton(onClick = { onSync(-25) }) { Text(stringResource(R.string.song_voice_later)) }
                }
            }
        }
    }
}

/** The notes of the take scrolling past a playhead, while it plays (alone, or over the song). */
@Composable
private fun TakeNotes(vm: LibraryViewModel, song: Song, take: Take, overSong: Boolean) {
    val settings by rememberAppSettings()
    val track by produceState<PitchTrack?>(null, take.id) { value = vm.takeTrack(take) }
    val (key, measuring) = rememberSongKey(vm, song)
    val t = track ?: return
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val shift = wholeSemitones(player.semitones, player.cents)
    // Sung over the base: compared with the base's A (alone, as the base sounded while recording).
    // Sung without it: with the Settings' A.
    val base = TuningReference.ofBase(key, settings.a4)
    val reference = when {
        !take.withBase -> TuningReference(settings.a4, TuningReference.Source.SETTINGS)
        overSong -> base
        else -> base.moved(take.cents.toDouble())
    }
    // Over the song, the take is drawn in song time (it follows speed, loops and transposition).
    val curve: PitchCurve = remember(t, take, overSong, reference.a4, shift) {
        if (overSong) TakeCurve(t, take, reference.a4, shift.toDouble()) else TrackCurve(t, reference.a4)
    }
    val transport = remember(take.id, overSong) { if (overSong) songTransport(vm, song, take) else takeTransport(vm, take) }
    TuningLine(reference, settings.noteFormat, measuring = measuring && take.withBase, modifier = Modifier.padding(top = 8.dp))
    RecordedNotesGraph(
        curve = curve,
        transport = transport,
        format = settings.noteFormat,
        tolerance = settings.voiceToleranceCents,
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .padding(top = 4.dp, end = 10.dp),
    )
}

/** A small score badge next to a take's name. */
@Composable
private fun ScorePill(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.padding(start = 8.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun NotesTab(song: Song, onSave: (String) -> Unit) {
    var text by rememberSaveable(song.id) { mutableStateOf(song.notes) }
    // Save automatically shortly after the user stops typing.
    LaunchedEffect(song.id) {
        snapshotFlow { text }.drop(1).debounce(700).collect { onSave(it) }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text(stringResource(R.string.song_notes_placeholder)) },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 220.dp),
    )
    Text(
        stringResource(R.string.song_notes_autosave),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp, horizontal = 8.dp),
    )
}
