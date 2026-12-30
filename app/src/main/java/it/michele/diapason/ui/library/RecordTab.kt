package it.michele.diapason.ui.library

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.TuningReference
import it.michele.diapason.audio.mic.PitchTrack
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.audio.recorder.RecordingGuide
import it.michele.diapason.audio.recorder.TakeState
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.components.NotesTransport
import it.michele.diapason.ui.components.PitchCurve
import it.michele.diapason.ui.components.RecordedNotesGraph
import it.michele.diapason.ui.components.TakeCurve
import it.michele.diapason.ui.components.TrackCurve
import it.michele.diapason.ui.components.TuningLine
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.hasMicPermission
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** The "Record" part of a song's page: the recorder, then the takes to listen back to. */
@Composable
internal fun RecordTab(vm: LibraryViewModel, song: Song, player: PlayerUiState, takeState: TakeState, onDialog: (SongDialog) -> Unit) {
    val openTake by vm.openTakeId.collectAsStateWithLifecycle()
    val takeToShow by vm.takeToShow.collectAsStateWithLifecycle()
    val working by vm.coach.working.collectAsStateWithLifecycle()
    Recorder(vm, song, player, takeState)
    Row(Modifier.padding(top = 6.dp)) {
        SectionTitle(stringResource(R.string.song_takes))
        if (song.takes.isNotEmpty()) {
            Text(
                "${song.takes.size}",
                style = MaterialTheme.typography.titleSmall,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
    if (song.takes.isEmpty()) {
        Text(
            stringResource(R.string.song_takes_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    song.takes.sortedByDescending { it.createdAt }.forEach { take ->
        val playing = takeState.playingTakeId == take.id
        key(take.id) {
            TakeCard(
                vm = vm,
                song = song,
                take = take,
                playing = playing,
                playingWithBase = playing && takeState.playingWithBase,
                // One at a time, and always the one that plays: that is where it is stopped.
                open = playing || openTake == take.id,
                free = !takeState.isRecording,
                scoring = song.id in working,
                onOpen = { vm.openTake(take.id.takeIf { openTake != take.id }) },
                onDialog = onDialog,
                modifier = if (takeToShow == take.id) Modifier.broughtIntoView(onShown = vm::takeShown) else Modifier,
            )
        }
    }
}

/** Scrolls the page once, to where this card can be read: its title and what follows it. */
@Composable
private fun Modifier.broughtIntoView(onShown: () -> Unit): Modifier {
    val view = remember { BringIntoViewRequester() }
    val height = with(LocalDensity.current) { 400.dp.toPx() }
    LaunchedEffect(view) {
        // Once the page is laid out with the card open.
        withFrameNanos { }
        try {
            view.bringIntoView(Rect(0f, 0f, 1f, height))
        } finally {
            onShown()
        }
    }
    return bringIntoViewRequester(view)
}

@Composable
private fun Recorder(vm: LibraryViewModel, song: Song, player: PlayerUiState, takeState: TakeState) {
    val context = LocalContext.current
    var withBase by rememberSaveable { mutableStateOf(true) }
    // What plays in the headphones besides the base while recording: the voices heard in the
    // player, at their volume, until other ones are picked here.
    var pickedGuide by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var pickedVolume by rememberSaveable { mutableStateOf<Float?>(null) }
    val available = voiceOrder(song)
    val guide = (pickedGuide ?: if (player.songId == song.id) player.audibleVoices else emptyList()).filter { it in available }
    val volume = pickedVolume ?: player.guideVolume(guide)
    val recording = takeState.recordingSongId == song.id
    var micDenied by remember { mutableStateOf(false) }
    val start = { vm.takes.startRecording(song, withBase, if (withBase) RecordingGuide(guide, volume) else RecordingGuide.BaseOnly) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted) start()
    }
    // Get the guide's takes ready now, so they are heard from the first second.
    val guideTakes = if (withBase && !recording) guide - Song.ORIGINAL_VOICE else emptyList()
    LaunchedEffect(song.id, guideTakes) { vm.engine.prepareTakes(song.takes.filter { it.id in guideTakes }) }

    SongCard {
        if (recording) {
            RecordingInfo(vm, takeState)
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = withBase, role = Role.Switch, onValueChange = { withBase = it }),
            ) {
                SectionTitle(stringResource(R.string.song_play_backing_while_recording), Modifier.weight(1f))
                Switch(checked = withBase, onCheckedChange = null)
            }
            HintText(stringResource(if (withBase) R.string.song_headphones_hint else R.string.song_record_voice_only_hint))
            if (withBase) {
                GuideChoice(song, available, guide, volume, onGuide = { pickedGuide = ArrayList(it) }, onVolume = { pickedVolume = it })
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
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = {
                when {
                    recording -> vm.takes.stopRecording()
                    context.hasMicPermission() -> start()
                    else -> permission.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (recording) Palette.Bad.copy(alpha = 0.2f) else Palette.Bad,
                contentColor = if (recording) Palette.Bad else Palette.OnPrimary,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
        ) {
            Icon(if (recording) Icons.Filled.Stop else Icons.Filled.FiberManualRecord, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(if (recording) R.string.notif_rec_stop else R.string.song_record), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * What plays in the headphones besides the base while recording: the voices already there (the
 * original one, earlier takes), each on or off, at a chosen volume. With none on, the user sings
 * instead of the voice; with some on, the new take adds a part to them (e.g. a harmony).
 */
@Composable
private fun GuideChoice(
    song: Song,
    available: List<String>,
    guide: List<String>,
    volume: Float,
    onGuide: (List<String>) -> Unit,
    onVolume: (Float) -> Unit,
) {
    if (available.isEmpty()) return
    val full = guide.count { it != Song.ORIGINAL_VOICE } >= PlayerEngine.MAX_TAKES_HEARD
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        HintText(stringResource(R.string.guide_title), Modifier.width(GUIDE_LABEL))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            item {
                ChoiceButton(stringResource(R.string.guide_base_only), selected = guide.isEmpty(), onClick = { onGuide(emptyList()) }, sides = 12.dp)
            }
            items(available, key = { it }) { voice ->
                val on = voice in guide
                ChoiceButton(
                    text = if (voice == Song.ORIGINAL_VOICE) stringResource(R.string.guide_original) else voiceName(song, voice),
                    selected = on,
                    enabled = on || !full || voice == Song.ORIGINAL_VOICE,
                    // The original voice holds all the song's singers: not together with one of them.
                    onClick = { onGuide(if (on) guide - voice else guide - song.voicesExcludedBy(voice) + voice) },
                    sides = 12.dp,
                    role = Role.Checkbox,
                )
            }
        }
    }
    if (guide.isNotEmpty()) {
        val title = stringResource(R.string.guide_volume)
        Row(verticalAlignment = Alignment.CenterVertically) {
            HintText(title, Modifier.width(GUIDE_LABEL))
            Slider(value = volume, onValueChange = onVolume, modifier = Modifier.weight(1f).semantics { contentDescription = title })
        }
    }
}

private val GUIDE_LABEL = 92.dp

/** How long the recording has been going on, in milliseconds. */
@Composable
private fun recordingTime(state: TakeState): Long {
    val elapsed by produceState(SystemClock.elapsedRealtime() - state.recordingStartedAt, state.recordingStartedAt) {
        while (true) {
            value = SystemClock.elapsedRealtime() - state.recordingStartedAt
            delay(100)
        }
    }
    return elapsed
}

@Composable
private fun RecordingInfo(vm: LibraryViewModel, state: TakeState) {
    val level by produceState(0f) {
        var smooth = 0f
        while (true) {
            // getMaxAmplitude returns the peak since the last call; smooth it so the meter is readable.
            smooth = maxOf(vm.takes.level(), smooth * 0.85f)
            value = smooth
            delay(50)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 40.dp)) {
        Text(
            stringResource(R.string.song_recording_elapsed, formatTime(recordingTime(state))),
            fontWeight = FontWeight.Medium,
            color = Palette.Bad,
            modifier = Modifier.weight(1f),
        )
        HintText(stringResource(if (state.recordingWithBase) R.string.song_recording_with_backing else R.string.song_recording_voice_only))
    }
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
}

/** The recording going on, in one line with its stop button: where the recorder is not in view. */
@Composable
internal fun RecordingLine(vm: LibraryViewModel, state: TakeState, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth()) {
        Icon(Icons.Filled.FiberManualRecord, contentDescription = null, tint = Palette.Bad, modifier = Modifier.size(14.dp))
        Text(
            stringResource(R.string.song_recording_elapsed, formatTime(recordingTime(state))),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = Palette.Bad,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp),
        )
        TextButton(onClick = vm.takes::stopRecording) { Text(stringResource(R.string.notif_rec_stop)) }
    }
}

/** A take: a tap opens it, to listen back, line it up with the base and see its notes. */
@Composable
private fun TakeCard(
    vm: LibraryViewModel,
    song: Song,
    take: Take,
    playing: Boolean,
    playingWithBase: Boolean,
    open: Boolean,
    /** False while recording: nothing else may play, and the takes stay as they are. */
    free: Boolean,
    scoring: Boolean,
    onOpen: () -> Unit,
    onDialog: (SongDialog) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Where the graph of a take that is not playing was moved to: listening starts from there.
    var browsedMs by rememberSaveable(take.id, take.trimStartMs) { mutableStateOf<Long?>(null) }
    Surface(
        color = if (playing) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            val state = stringResource(if (open) R.string.take_open else R.string.take_closed)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clickable(enabled = !playing, onClick = onOpen)
                    .semantics { stateDescription = state }
                    .heightIn(min = 56.dp)
                    .padding(start = 16.dp),
            ) {
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text(take.label, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    HintText(takeDetails(take))
                }
                scoreLabel(take.score)?.let { ScorePill(stringResource(R.string.take_score, it), Modifier.padding(start = 8.dp)) }
                IconButton(onClick = { onDialog(SongDialog.TakeMenu(take)) }, enabled = free) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_take_options))
                }
            }
            // Talk before the singing: offer to cut it (the score then ignores it).
            take.trimSuggestion?.takeIf { !take.trimReviewed && free }?.let { range ->
                TrimSuggestion(
                    text = trimSuggestionText(range, take.durationMs, singing = true),
                    onAccept = { vm.setTakeTrim(song, take, range.startMs, range.endMs) },
                    onReview = { onDialog(SongDialog.TrimTake(take)) },
                    onDismiss = { vm.dismissTakeTrim(song, take) },
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                )
            }
            if (open) {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (playing) {
                        TakeButton(stringResource(R.string.common_stop), Icons.Filled.Stop, Modifier.fillMaxWidth(), onClick = vm.takes::stopPlayback)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TakeButton(stringResource(R.string.song_listen), Icons.Filled.PlayArrow, Modifier.weight(1f), enabled = free) {
                                vm.takes.play(song, take, withBase = false)
                                browsedMs?.let(vm.takes::seekTake)
                            }
                            if (take.withBase) {
                                TakeButton(stringResource(R.string.song_with_backing), Icons.Outlined.Headphones, Modifier.weight(1f), enabled = free) {
                                    vm.takes.play(song, take, withBase = true)
                                    browsedMs?.let { vm.engine.seekTo(take.songTime(it)) }
                                }
                            }
                        }
                    }
                    if (take.withBase) TakeSync(take, enabled = free) { vm.adjustTakeSync(song, take.id, it) }
                    ScoreDetails(take.score, working = scoring && take.withBase) { passage ->
                        // Heard with the base: the passages to practise are places of the song.
                        if (free) vm.takes.play(song, take, withBase = true)
                        if (vm.takes.state.value.playingTakeId == take.id) vm.engine.setLoop(passage)
                    }
                    TakeNotes(vm, song, take, playing, playingWithBase, browsedMs ?: take.trimStartMs) { browsedMs = it }
                }
            }
        }
    }
}

/** The place in the song where the take is at [takeMs]. */
private fun Take.songTime(takeMs: Long): Long = (songPositionMs + (takeMs - syncOffsetMs) * speed).roundToLong().coerceAtLeast(0)

/** "20 Dec, 21:34 · 4:12 · over the backing", or "… · backing 80%" when it was slowed down. */
@Composable
private fun takeDetails(take: Take): String {
    val backing = when {
        !take.withBase -> null
        take.speed == 1.0 -> stringResource(R.string.take_over_backing)
        else -> stringResource(R.string.song_take_backing_speed, (take.speed * 100).roundToInt())
    }
    return listOfNotNull(takeDate(take.createdAt, LocalConfiguration.current.locales[0]), formatTime(take.durationMs), backing).joinToString(" · ")
}

/** With the time, to tell the takes of one evening apart; an older year instead of the time. */
private fun takeDate(ms: Long, locale: Locale): String {
    val year = SimpleDateFormat("yyyy", locale)
    val thisYear = year.format(Date(ms)) == year.format(Date())
    return SimpleDateFormat(if (thisYear) "d MMM, HH:mm" else "d MMM yyyy", locale).format(Date(ms))
}

@Composable
private fun TakeButton(text: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        FittingText(text, MaterialTheme.typography.labelLarge)
    }
}

/**
 * The delay is measured, but some phones under-report Bluetooth's: the user can line the voice up
 * by ear (the next takes with the same headphones learn it).
 */
@Composable
private fun TakeSync(take: Take, enabled: Boolean, onSync: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onSync(+25) }, enabled = enabled) { Text(stringResource(R.string.song_voice_earlier)) }
        Text(
            stringResource(R.string.song_voice_sync, take.syncOffsetMs),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onSync(-25) }, enabled = enabled) { Text(stringResource(R.string.song_voice_later)) }
    }
}

/**
 * The notes of the take scrolling past a playhead while it plays, alone or over the song. While it
 * does not, they can be looked through from [browsedMs].
 */
@Composable
private fun TakeNotes(
    vm: LibraryViewModel,
    song: Song,
    take: Take,
    playing: Boolean,
    overSong: Boolean,
    browsedMs: Long,
    onBrowse: (Long) -> Unit,
) {
    val settings by rememberAppSettings()
    val track by produceState<PitchTrack?>(null, take.id, take.fileName) { value = vm.takeTrack(take) }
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
    val still = remember(take.id) { StillTake(take.durationMs) }
    still.positionMs = browsedMs
    still.onSeek = onBrowse
    val transport = remember(take.id, playing, overSong) {
        when {
            !playing -> still
            overSong -> songTransport(vm, song, take)
            else -> takeTransport(vm, take)
        }
    }
    TuningLine(reference, settings.noteFormat, measuring = measuring && take.withBase, modifier = Modifier.padding(top = 4.dp))
    RecordedNotesGraph(
        curve = curve,
        transport = transport,
        format = settings.noteFormat,
        tolerance = settings.voiceToleranceCents,
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp),
    )
}

/** A take that is not playing, for the notes graph: only a place to look at. */
private class StillTake(durationMs: Long) : NotesTransport {
    var positionMs = 0L
    var onSeek: (Long) -> Unit = {}
    override val positionSeconds get() = positionMs / 1000.0
    override val durationSeconds = durationMs / 1000.0
    override val isPlaying get() = false
    override fun play() = Unit
    override fun pause() = Unit
    override fun seek(seconds: Double) = onSeek((seconds * 1000).roundToLong())
}
