package it.michele.diapason.ui.voice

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import it.michele.diapason.library.removedParts
import it.michele.diapason.ui.components.CutEditor
import it.michele.diapason.ui.components.CutTarget
import it.michele.diapason.ui.components.SplitInfo
import it.michele.diapason.ui.components.shareAudioFiles
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.KeyTrack
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.library.Recording
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.NotesTransport
import it.michele.diapason.ui.components.RecordedNotesGraph
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.TrackCurve
import it.michele.diapason.ui.components.TuningLine
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.components.shareAudioFile
import it.michele.diapason.ui.components.shareFile
import it.michele.diapason.ui.library.DocumentViewer
import it.michele.diapason.ui.library.MiniTransport
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.formatCents
import it.michele.diapason.ui.tuner.intonationOf
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

private sealed interface RecordingDialog {
    data class Details(val recording: Recording) : RecordingDialog
    /** The user's name is needed before the first package is sent. */
    data class ShareName(val recording: Recording) : RecordingDialog
    data class Delete(val entry: VoiceEntry, val name: String) : RecordingDialog
    data class Cut(val recording: Recording) : RecordingDialog
}

@Composable
private fun PageHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.recordings_back)) }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/** Opens the lyrics and chords; with several documents, asks which one. */
@Composable
private fun LyricsButton(documents: List<SongDocument>, onOpen: (SongDocument) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { if (documents.size == 1) onOpen(documents.first()) else choosing = true }) {
            Icon(Icons.Outlined.Description, contentDescription = stringResource(R.string.docs_open_lyrics))
        }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            documents.forEach { document ->
                DropdownMenuItem(text = { Text(document.name) }, onClick = { choosing = false; onOpen(document) })
            }
        }
    }
}

@Composable
private fun titleOf(entry: VoiceEntry) = entry.title.ifBlank { stringResource(R.string.recordings_untitled) }

/** Menu shared by the list rows and the player page. */
@Composable
private fun EntryMenu(vm: RecordingsViewModel, entry: VoiceEntry, onDialog: (RecordingDialog) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    val title = titleOf(entry)
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.recordings_options)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val recording = entry.recording
            if (recording != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.recordings_details)) }, onClick = { open = false; onDialog(RecordingDialog.Details(recording)) })
            } else {
                DropdownMenuItem(text = { Text(stringResource(R.string.recordings_open_in_song)) }, onClick = { open = false; vm.openInLibrary(entry) })
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.recordings_share)) },
                onClick = {
                    open = false
                    scope.launch { context.shareAudioFile(entry.file, title, entry.removed, entry.durationMs) }
                },
            )
            if (recording != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.share_recording_menu)) },
                    onClick = {
                        open = false
                        val name = vm.shareName.value
                        if (name.isBlank()) {
                            onDialog(RecordingDialog.ShareName(recording))
                        } else {
                            vm.shareRecording(recording, name) { context.shareFile(it, "application/zip", title) }
                        }
                    },
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.cut_menu)) }, onClick = { open = false; onDialog(RecordingDialog.Cut(recording)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.recordings_add_to_library)) }, onClick = { open = false; vm.addToLibrary(recording, title) })
            }
            // "Take 1 · Song" or "Song · 5 Oct 2026": clear about which one goes, among versions of a song.
            val name = entry.take?.let { "${it.label} · $title" } ?: "$title · ${formatDay(entry.date)}"
            DropdownMenuItem(text = { Text(stringResource(R.string.recordings_delete)) }, onClick = { open = false; onDialog(RecordingDialog.Delete(entry, name)) })
        }
    }
}

@Composable
private fun RecordingDialogs(vm: RecordingsViewModel, dialog: RecordingDialog?, onDone: () -> Unit) {
    when (dialog) {
        null -> Unit
        is RecordingDialog.Details -> DetailsDialog(
            heading = stringResource(R.string.recordings_details_title),
            initialTitle = dialog.recording.title,
            initialArtist = dialog.recording.artist,
            initialDate = dialog.recording.date,
            suggestions = vm::suggestions,
            onDismiss = onDone,
            onSave = { title, artist, date -> vm.setDetails(dialog.recording, title, artist, date); onDone() },
        )
        is RecordingDialog.ShareName -> {
            val context = LocalContext.current
            val title = dialog.recording.title.ifBlank { stringResource(R.string.recordings_untitled) }
            TextInputDialog(
                title = stringResource(R.string.share_name_title),
                label = stringResource(R.string.share_name_hint),
                confirmText = stringResource(R.string.share_send),
                onDismiss = onDone,
                onConfirm = { name, _ ->
                    vm.shareRecording(dialog.recording, name) { context.shareFile(it, "application/zip", title) }
                    onDone()
                },
            )
        }
        is RecordingDialog.Delete -> ConfirmDialog(
            title = stringResource(R.string.recordings_delete_title),
            message = stringResource(R.string.recordings_delete_message, dialog.name),
            onDismiss = onDone,
            onConfirm = { vm.delete(dialog.entry); onDone() },
        )
        is RecordingDialog.Cut -> {
            val cutting by vm.cutting.collectAsStateWithLifecycle()
            val library by vm.library.collectAsStateWithLifecycle()
            // The latest version of it (e.g. after a soft cut saved earlier).
            val recording = library.recordings.firstOrNull { it.id == dialog.recording.id } ?: dialog.recording
            val title = recording.title.ifBlank { stringResource(R.string.recordings_untitled) }
            LaunchedEffect(Unit) { vm.pause() }
            CutEditor(
                target = CutTarget(
                    name = title,
                    file = vm.recordingFile(recording),
                    waveformCache = vm.cutWaveformCache(recording),
                    durationMs = recording.durationMs,
                    removed = recording.removedParts(),
                    split = SplitInfo(songs = false, defaultTitle = recording.title),
                ),
                busy = cutting,
                onDismiss = onDone,
                onSave = { removed, total -> vm.setCut(recording, removed, total); onDone() },
                onCutForGood = { removed, total -> vm.cutForGood(recording, removed, total, onDone) },
                onSplit = { removed, splits, titles, deleteOriginal, total -> vm.split(recording, removed, splits, titles, deleteOriginal, total, onDone) },
            )
        }
    }
}

/** "Take 2 · over the song · 0:45 · 1.2 MB" or "14:02 · 0:45 · 1.2 MB · FLAC". */
@Composable
private fun details(entry: VoiceEntry): String {
    val take = entry.take
    val what = if (take != null) {
        listOf(take.label, stringResource(if (take.withBase) R.string.recordings_take_over_song else R.string.recordings_take_voice_only))
    } else {
        listOfNotNull(
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.date)),
            entry.recording?.sharedBy?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.share_from, it) },
        )
    }
    return (what + listOf(formatTime(entry.durationMs), formatSize(entry.sizeBytes), entry.file.extension.uppercase()))
        .joinToString(" · ")
}

/**
 * Everything sung, grouped by song: the same song recorded on different days sits together,
 * newest first. Takes recorded on Library songs are included.
 */
@Composable
fun RecordingsListPage(vm: RecordingsViewModel) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    val entries by vm.entries.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<RecordingDialog?>(null) }
    val context = LocalContext.current
    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) {
            val chosen = entries.filter { it.id in selection }
            val untitled = stringResource(R.string.recordings_untitled)
            val title = chosen.singleOrNull()?.let { sendName(it, untitled) } ?: stringResource(R.string.share_audio_chooser_many, chosen.size)
            Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(4.dp)) {
                    IconButton(onClick = vm::clearSelection) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_selection)) }
                    Text(
                        pluralStringResource(R.plurals.library_selected_count, chosen.size, chosen.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = vm::selectAll) { Text(stringResource(R.string.library_select_all)) }
                    SendButton(preparing) {
                        vm.prepareToSend(chosen) { files ->
                            context.shareAudioFiles(files, title)
                            vm.clearSelection()
                        }
                    }
                }
            }
        } else {
            PageHeader(stringResource(R.string.recordings_title), onBack = vm::showLive)
        }
        if (groups.isEmpty()) {
            Text(
                stringResource(R.string.recordings_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
            )
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            groups.forEach { group ->
                item(key = "group:" + group.entries.first().id) { GroupHeader(group) }
                items(group.entries, key = { it.id }) { entry ->
                    val selecting = selection.isNotEmpty()
                    EntryRow(
                        entry = entry,
                        selected = entry.id in selection,
                        selectionMode = selecting,
                        onOpen = { if (selecting) vm.toggleSelection(entry) else vm.open(entry) },
                        onLongClick = { vm.toggleSelection(entry) },
                    ) { EntryMenu(vm, entry) { dialog = it } }
                }
            }
        }
    }
    RecordingDialogs(vm, dialog) { dialog = null }
}

/** Android's share sheet with the files selected; a spinner while they are made ready. */
@Composable
private fun SendButton(sending: Boolean, onSend: () -> Unit) {
    TextButton(onClick = onSend, enabled = !sending) {
        if (sending) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.share_audio_send))
    }
}

@Composable
private fun GroupHeader(group: VoiceGroup) {
    Column(Modifier.padding(start = 20.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)) {
        Text(
            group.title.ifBlank { stringResource(R.string.recordings_untitled) },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val count = pluralStringResource(R.plurals.recordings_count, group.entries.size, group.entries.size)
        Text(
            listOf(group.artist, count).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(
    entry: VoiceEntry,
    selected: Boolean,
    selectionMode: Boolean,
    onOpen: () -> Unit,
    onLongClick: () -> Unit,
    menu: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else Color.Transparent)
            .combinedClickable(onClick = onOpen, onLongClick = onLongClick)
            .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
        ) {
            Icon(
                when {
                    selectionMode && selected -> Icons.Filled.CheckCircle
                    entry.take != null -> Icons.Outlined.LibraryMusic
                    else -> Icons.Outlined.GraphicEq
                },
                contentDescription = null,
                tint = if (selectionMode && selected) Palette.Accent else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // "13 Oct 2026 - bridge": the part of the song, when the title says it.
            Text(formatDay(entry.date) + (entry.part?.let { " - $it" } ?: ""), fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                details(entry),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!selectionMode) menu()
    }
}

/** One recording: playback with its notes scrolling past the playhead. */
@Composable
fun RecordingPlayerPage(vm: RecordingsViewModel, entryId: String) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val entry = entries.firstOrNull { it.id == entryId }
    val track by vm.track.collectAsStateWithLifecycle()
    val analysing by vm.analysing.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    var dialog by remember { mutableStateOf<RecordingDialog?>(null) }

    val frameState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frameState.longValue = it }
    }
    if (entry == null) {
        // Deleted elsewhere (the list may still be loading when it is empty).
        if (entries.isNotEmpty()) LaunchedEffect(Unit) { vm.showList() }
        return
    }
    val position = { frameState.longValue; vm.playPositionMs / 1000.0 }

    // Lyrics and chords of the library song with the same title, readable while listening.
    val library by vm.library.collectAsStateWithLifecycle()
    val documents = remember(library, entry.title) { library.documentsFor(entry.title) }
    var openDocumentId by rememberSaveable(entryId) { mutableStateOf<String?>(null) }
    documents.firstOrNull { it.id == openDocumentId }?.let { document ->
        DocumentViewer(
            document = document,
            file = vm.documentFile(document),
            onBack = { openDocumentId = null },
            onScrollSpeed = { vm.setScrollSpeed(document, it) },
            onZoom = { zoom, left -> vm.setZoom(document, zoom, left) },
            transport = {
                MiniTransport(
                    isPlaying = isPlaying,
                    positionMs = { vm.playPositionMs },
                    durationMs = entry.durationMs,
                    onTogglePlay = vm::togglePlay,
                    onBack5 = { vm.seekBy(-5_000) },
                )
            },
        )
        return
    }

    // A cut changed the file or the parts skipped.
    LaunchedEffect(entry.file, entry.removed) { vm.sync(entry) }

    Column(Modifier.fillMaxSize()) {
        PageHeader(titleOf(entry), onBack = vm::showList) {
            if (documents.isNotEmpty()) LyricsButton(documents) { openDocumentId = it.id }
            EntryMenu(vm, entry) { dialog = it }
        }
        Text(
            listOf(entry.artist, formatDay(entry.date), details(entry)).filter { it.isNotBlank() }.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, bottom = 4.dp),
        )

        val (reference, measuring) = rememberReference(vm, entry, settings.a4)
        val curve = track?.let { remember(it, reference.a4) { TrackCurve(it, reference.a4) } }
        if (curve != null) {
            NoteAtPlayhead(curve, position, settings)
            TuningLine(reference, settings.noteFormat, measuring = measuring, modifier = Modifier.padding(start = 20.dp, bottom = 2.dp))
            val durationMs by rememberUpdatedState(entry.durationMs)
            val transport = remember(vm) {
                object : NotesTransport {
                    override val positionSeconds get() = vm.playPositionMs / 1000.0
                    override val durationSeconds get() = durationMs / 1000.0
                    override val isPlaying get() = vm.playing
                    override fun play() = vm.play()
                    override fun pause() = vm.pause()
                    override fun seek(seconds: Double) = vm.seek((seconds * 1000).roundToLong())
                }
            }
            RecordedNotesGraph(
                curve = curve,
                transport = transport,
                format = settings.noteFormat,
                tolerance = settings.voiceToleranceCents,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (analysing) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.recordings_analysing), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(stringResource(R.string.recordings_no_notes), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        SeekRow(vm, entry.durationMs) { frameState.longValue }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp),
        ) {
            IconButton(onClick = { vm.seekBy(-5_000) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Outlined.Replay5, contentDescription = stringResource(R.string.recordings_back_5s), modifier = Modifier.size(32.dp))
            }
            FilledIconButton(
                onClick = vm::togglePlay,
                modifier = Modifier.size(72.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Palette.Primary, contentColor = Palette.OnPrimary),
            ) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) R.string.recordings_pause else R.string.recordings_play),
                    modifier = Modifier.size(38.dp),
                )
            }
            IconButton(onClick = { vm.seekBy(5_000) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Outlined.Forward5, contentDescription = stringResource(R.string.recordings_forward_5s), modifier = Modifier.size(32.dp))
            }
        }
    }
    RecordingDialogs(vm, dialog) { dialog = null }
}

/**
 * The A the notes of [entry] are compared with, and whether it is being measured: a take sung
 * over a song, the song's base (as it sounded while recording); a free recording, the
 * instruments heard in it; else the Settings' A ([settingsA4]).
 */
@Composable
private fun rememberReference(vm: RecordingsViewModel, entry: VoiceEntry, settingsA4: Double): Pair<TuningReference, Boolean> {
    val take = entry.take
    val song = entry.song
    if (take != null && song != null) {
        if (!take.withBase) return TuningReference(settingsA4, TuningReference.Source.SETTINGS) to false
        val working by vm.coach.working.collectAsStateWithLifecycle()
        val key by produceState<KeyTrack?>(null, song.id, song.fileName, song.stemsFileName, working) { value = vm.coach.knownKey(song) }
        // The song's base is measured if it was not yet (as on its page).
        LaunchedEffect(song.id) { vm.coach.refresh(song.id) }
        return TuningReference.ofBase(key, settingsA4).moved(take.cents.toDouble()) to (song.id in working)
    }
    val tuning by vm.tuning.collectAsStateWithLifecycle()
    val measuring by vm.measuringTuning.collectAsStateWithLifecycle()
    return TuningReference.ofRecording(tuning, settingsA4) to measuring
}

/** Position slider; it alone updates every frame. */
@Composable
private fun SeekRow(vm: RecordingsViewModel, durationMs: Long, frame: () -> Long) {
    frame()
    val positionMs = vm.playPositionMs
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
            Text(formatTime(positionMs), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = positionMs.coerceIn(0, durationMs.coerceAtLeast(1)).toFloat(),
                onValueChange = { vm.seek(it.toLong()) },
                valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
            )
            Text(formatTime(durationMs), style = MaterialTheme.typography.bodySmall)
        }
}

/** The note sung at the playhead, in big letters, coloured by intonation. */
@Composable
private fun NoteAtPlayhead(curve: TrackCurve, position: () -> Double, settings: it.michele.diapason.data.AppSettings) {
    val p = position()
    var midi = Float.NaN
    curve.points(p - 0.03, p + 0.03) { _, m -> if (!m.isNaN()) midi = m }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 20.dp),
    ) {
        if (midi.isNaN()) {
            Text("—", fontSize = 40.sp, color = Palette.TextDim)
        } else {
            val note = midi.roundToInt()
            val cents = (midi - note) * 100.0
            val color = intonationOf(cents, settings.voiceToleranceCents).color
            val label = NoteMath.label(note, settings.noteFormat)
            Text(label.name, fontSize = 44.sp, fontWeight = FontWeight.Light, color = color)
            Text("${label.octave}", fontSize = 20.sp, color = color, modifier = Modifier.padding(top = 14.dp, start = 2.dp))
            Spacer(Modifier.weight(1f))
            Text(formatCents(cents), style = MaterialTheme.typography.titleLarge, color = color)
        }
    }
}
