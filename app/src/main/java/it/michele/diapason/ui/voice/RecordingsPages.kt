package it.michele.diapason.ui.voice

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Forward5
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.KeyTrack
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.NotesTransport
import it.michele.diapason.ui.components.RecordedNotesGraph
import it.michele.diapason.ui.components.TrackCurve
import it.michele.diapason.ui.components.TuningLine
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.components.shareAudioFiles
import it.michele.diapason.ui.library.DocumentViewer
import it.michele.diapason.ui.library.LibraryRow
import it.michele.diapason.ui.library.LibraryViewModel
import it.michele.diapason.ui.library.MenuButton
import it.michele.diapason.ui.library.MiniTransport
import it.michele.diapason.ui.library.RowTile
import it.michele.diapason.ui.library.SelectionBar
import it.michele.diapason.ui.library.SongDialog
import it.michele.diapason.ui.library.SongDialogs
import it.michele.diapason.ui.library.rememberListState
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.formatCents
import it.michele.diapason.ui.tuner.intonationOf
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlin.math.roundToLong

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

/** What is open about an entry: a recording has its own menu, a take the one it has on the page of its song. */
private class EntryMenus {
    var ofRecording by mutableStateOf<RecordingDialog?>(null)
    var ofTake by mutableStateOf<OpenTake?>(null)

    class OpenTake(val entry: VoiceEntry, val song: Song, val dialog: SongDialog)

    fun open(entry: VoiceEntry) {
        if (entry.recording != null) ofRecording = RecordingDialog.Menu(entry.recording)
        if (entry.song != null && entry.take != null) ofTake = OpenTake(entry, entry.song, SongDialog.TakeMenu(entry.take))
    }
}

@Composable
private fun EntryDialogs(vm: RecordingsViewModel, menus: EntryMenus) {
    RecordingDialogs(vm, menus.ofRecording) { menus.ofRecording = it }
    menus.ofTake?.let { open ->
        val songs: LibraryViewModel = viewModel()
        // The cut page plays the file on its own.
        if (open.dialog is SongDialog.TrimTake) LaunchedEffect(Unit) { vm.pause() }
        SongDialogs(
            vm = songs,
            song = open.song,
            durationMs = open.song.durationMs,
            dialog = open.dialog,
            onOpenSong = { vm.openInLibrary(open.entry) },
            setDialog = { next -> menus.ofTake = next?.let { EntryMenus.OpenTake(open.entry, open.song, it) } },
        )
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
    val menus = remember { EntryMenus() }
    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }
    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) {
            RecordingsSelectionBar(vm, entries.orEmpty(), shown = entries.orEmpty())
        } else {
            PageHeader(stringResource(R.string.recordings_title), onBack = vm::showLive)
        }
        if (entries?.isEmpty() == true) {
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
        // Only with its rows: an empty list would forget where it was left.
        if (groups.isNotEmpty()) LazyColumn(state = rememberListState(vm.listPlace), contentPadding = PaddingValues(bottom = 24.dp)) {
            groups.forEach { group ->
                item(key = "group:" + group.entries.first().id) { GroupHeader(group) }
                items(group.entries, key = { it.id }) { entry ->
                    val selecting = selection.isNotEmpty()
                    // "13 Oct 2026 - bridge": the part of the song, when the title says it.
                    val day = formatDay(entry.date) + (entry.part?.let { " - $it" } ?: "")
                    LibraryRow(
                        tile = RowTile(icon = if (entry.take != null) Icons.Outlined.MusicNote else Icons.Outlined.Mic),
                        title = day,
                        details = details(entry),
                        selected = if (selecting) entry.id in selection else null,
                        onClick = { if (selecting) vm.toggleSelection(entry) else vm.open(entry) },
                        onLongClick = { vm.toggleSelection(entry) },
                    ) {
                        // While selecting, an empty place as wide as the button keeps the rows still.
                        if (selecting) Spacer(Modifier.width(48.dp)) else MenuButton("${titleOf(entry)}, $day") { menus.open(entry) }
                    }
                }
            }
        }
    }
    EntryDialogs(vm, menus)
}

/** In place of the title while some of [entries] are selected: they are sent as audio files. [shown] are those in the list. */
@Composable
internal fun RecordingsSelectionBar(vm: RecordingsViewModel, entries: List<VoiceEntry>, shown: List<VoiceEntry>) {
    val context = LocalContext.current
    val selection by vm.selection.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val chosen = entries.filter { it.id in selection }
    val untitled = stringResource(R.string.recordings_untitled)
    val title = chosen.singleOrNull()?.let { sendName(it, untitled) } ?: stringResource(R.string.share_audio_chooser_many, chosen.size)
    SelectionBar(
        count = chosen.size,
        onClose = vm::clearSelection,
        onAll = { vm.selectAll(shown) },
        sending = preparing,
        onSend = {
            vm.prepareToSend(chosen) { files ->
                context.shareAudioFiles(files, title)
                vm.clearSelection()
            }
        },
    )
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

/** One recording: playback with its notes scrolling past the playhead. The same page in the Voice tab and in the Library. */
@Composable
fun RecordingPlayerPage(vm: RecordingsViewModel, entryId: String, onBack: () -> Unit) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val entry = entries?.firstOrNull { it.id == entryId }
    val track by vm.track.collectAsStateWithLifecycle()
    val analysing by vm.analysing.collectAsStateWithLifecycle()
    val isPlaying by vm.isPlaying.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    val menus = remember { EntryMenus() }

    val frameState = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frameState.longValue = it }
    }
    if (entry == null) {
        // Deleted.
        if (entries != null) LaunchedEffect(Unit) { onBack() }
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

    // Also when a cut changed the file or the parts skipped, or another one was played in the other tab.
    LaunchedEffect(entry.id, entry.file, entry.removed) { vm.load(entry) }

    Column(Modifier.fillMaxSize()) {
        PageHeader(titleOf(entry), onBack = onBack) {
            if (documents.isNotEmpty()) LyricsButton(documents) { openDocumentId = it.id }
            MenuButton(titleOf(entry)) { menus.open(entry) }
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
    EntryDialogs(vm, menus)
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
