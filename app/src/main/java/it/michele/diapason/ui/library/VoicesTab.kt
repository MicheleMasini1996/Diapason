package it.michele.diapason.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import it.michele.diapason.audio.player.SongMix
import it.michele.diapason.audio.separation.BatteryExemption
import it.michele.diapason.audio.separation.SeparationService
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.PitchCurve
import it.michele.diapason.ui.components.RecordedNotesGraph
import it.michele.diapason.ui.components.TakeCurve
import it.michele.diapason.ui.components.TrackCurve
import it.michele.diapason.ui.components.TuningLine
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.launch

/** Rough size of the separated file, shown in the separation explanation. */
private const val SEPARATION_MB_PER_MINUTE = 12

/**
 * The "Voices" part of a song's page: what is heard (all, only the base, only the voices), each
 * voice with its volume and its score, and the notes of one of them. In a song still in one piece,
 * the separation; its takes are already voices over the base.
 */
@Composable
internal fun VoicesTab(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    if (voiceOrder(song).isNotEmpty()) {
        MixChoice(player.mix) { vm.engine.setMix(song, it) }
        VoicesCard(vm, song, player)
        VoiceNotesCard(vm, song, player)
    }
    if (song.stemsFileName != null) DeleteSeparation(vm, song) else Separation(vm, song)
}

@Composable
private fun MixChoice(mix: SongMix, onMix: (SongMix) -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                R.string.song_mix_all to SongMix.ALL,
                R.string.song_mix_backing_only to SongMix.BASE_ONLY,
                R.string.song_mix_voice_only to SongMix.VOICES_ONLY,
            ).forEach { (label, choice) ->
                ChoiceButton(
                    stringResource(label), selected = mix == choice, onClick = { onMix(choice) },
                    color = Color.Transparent, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * One row for each voice: heard or not, its volume, its score. Several together build up a
 * harmony. A tap on a name shows that voice's notes, also of one that is off.
 */
@Composable
private fun VoicesCard(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    val voices = voiceOrder(song)
    // With only the base heard every tick is off; "All" turns the same voices on again.
    val on = if (player.voiceVolume > 0f) player.heardVoices else emptyList()
    var showAll by rememberSaveable { mutableStateOf(false) }
    val shown = if (showAll) voices else voicesInView(voices, always = (on + listOfNotNull(Song.ORIGINAL_VOICE, player.focusVoice)).toSet())
    val full = on.count { it != Song.ORIGINAL_VOICE } >= PlayerEngine.MAX_TAKES_HEARD
    val takes = voiceTakes(song)
    SongCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(stringResource(R.string.voice_heard), Modifier.width(VOICE_NAME_END))
            HintText(stringResource(R.string.voice_volume), Modifier.weight(1f))
            HintText(stringResource(R.string.voice_score))
        }
        shown.forEach { voice ->
            VoiceRow(
                name = voiceName(song, voice),
                on = voice in on,
                canTurnOn = !full || voice == Song.ORIGINAL_VOICE,
                volume = player.balanceOf(voice),
                score = scoreLabel(if (voice == Song.ORIGINAL_VOICE) song.voiceScore else takes.firstOrNull { it.id == voice }?.score),
                followed = voice == player.focusVoice,
                onTick = { vm.setVoiceOn(song, voice, it) },
                onFollow = { vm.engine.focusOn(voice) },
                onVolume = { vm.engine.setVoiceBalance(voice, it) },
            )
        }
        if (shown.size < voices.size) {
            TextButton(onClick = { showAll = true }) { Text(stringResource(R.string.voice_show_all, voices.size)) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.padding(vertical = 2.dp))
        val base = stringResource(R.string.song_stem_backing)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(base, fontWeight = FontWeight.Medium, modifier = Modifier.width(VOICE_NAME_END))
            VolumeSlider(base, player.baseVolume, vm.engine::setBaseVolume, color = Palette.Accent, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(SCORE_WIDTH))
        }
        VoiceHints(song, player, on, full)
    }
}

/** Where the volumes begin, so that they are all in line; and the room for a score. */
private val VOICE_NAME_END = 132.dp
private val SCORE_WIDTH = 48.dp

@Composable
private fun VoiceRow(
    name: String,
    on: Boolean,
    canTurnOn: Boolean,
    volume: Float,
    score: String?,
    followed: Boolean,
    onTick: (Boolean) -> Unit,
    onFollow: () -> Unit,
    onVolume: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(48.dp)) {
        // Moved left by the empty edge a finger needs around it, so it lines up with the texts of the card.
        Checkbox(
            checked = on,
            onCheckedChange = onTick,
            enabled = on || canTurnOn,
            modifier = Modifier
                .width(36.dp)
                .offset(x = (-8).dp)
                .semantics { contentDescription = name },
        )
        val followText = stringResource(R.string.song_notes_of, name)
        Box(
            Modifier
                .width(VOICE_NAME_END - 36.dp)
                .height(48.dp)
                .clickable(onClickLabel = followText, role = Role.Button, onClick = onFollow),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (followed) MaterialTheme.colorScheme.primary else Color.Unspecified,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            )
        }
        VolumeSlider(name, volume, onVolume, enabled = on, modifier = Modifier.weight(1f))
        Box(Modifier.width(SCORE_WIDTH), contentAlignment = Alignment.CenterEnd) { score?.let { ScorePill(it, Modifier.widthIn(min = 36.dp)) } }
    }
}

@Composable
private fun VolumeSlider(
    name: String,
    volume: Float,
    onVolume: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val description = stringResource(R.string.voice_volume_of, name)
    Slider(
        value = volume,
        onValueChange = onVolume,
        enabled = enabled,
        colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
        modifier = modifier.semantics { contentDescription = description },
    )
}

/** Why a voice cannot come on, or went off by itself. */
@Composable
private fun VoiceHints(song: Song, player: PlayerUiState, on: List<String>, full: Boolean) {
    if (full) HintText(stringResource(R.string.voice_too_many, PlayerEngine.MAX_TAKES_HEARD))
    val original = song.stemsFileName != null
    when {
        // Why the original voice went off when a singer came on.
        original && song.takes.any { it.withBase && it.songSinger } -> HintText(stringResource(R.string.voice_singers_hint))
        // A take muted over the original voice: if it is one of the song's singers, they are still
        // heard in the original. Said at that moment only, so it does not bother everyone else.
        original && Song.ORIGINAL_VOICE in on && on.any { it != Song.ORIGINAL_VOICE && player.balanceOf(it) == 0f } ->
            HintText(stringResource(R.string.voice_singer_tip))
    }
    if (player.voiceLoading) BusyLine(stringResource(R.string.voice_preparing), Modifier.padding(top = 4.dp))
}

/** A small score badge. */
@Composable
internal fun ScorePill(text: String, modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) {
        // Smaller if it must be, never cut: a 100 without its last digit would read 10.
        FittingText(
            text,
            MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, textAlign = TextAlign.Center),
            Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
        )
    }
}

/** Result of reading the notes of the separated voice. */
private sealed interface VoiceNotesState {
    data object Reading : VoiceNotesState
    data class Ready(val track: PitchTrack?) : VoiceNotesState
}

/**
 * One voice closer: its score, the passages to practise and the notes sung, scrolling past the
 * playhead as the song plays. They are moved like the player's transposition, so they show what to
 * sing in the current key.
 */
@Composable
private fun VoiceNotesCard(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    val settings by rememberAppSettings()
    // The voice picked, else the last one turned on: the original one or a take.
    val focus = player.focusVoice ?: return
    val take = song.takes.firstOrNull { it.id == focus }
    if (take == null && song.stemsFileName == null) return
    val working by vm.coach.working.collectAsStateWithLifecycle()
    SongCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(stringResource(R.string.song_notes_of, voiceName(song, focus)), Modifier.weight(1f))
            val show = stringResource(R.string.song_voice_notes)
            Switch(
                checked = settings.showVoiceNotes,
                onCheckedChange = vm::setShowVoiceNotes,
                modifier = Modifier.semantics { contentDescription = show },
            )
        }
        ScoreDetails(if (take != null) take.score else song.voiceScore, working = song.id in working) { passage ->
            vm.engine.setLoop(passage)
            vm.engine.play()
        }
        if (settings.showVoiceNotes) VoiceNotes(vm, song, player, focus, take)
    }
}

@Composable
private fun VoiceNotes(vm: LibraryViewModel, song: Song, player: PlayerUiState, focus: String, take: Take?) {
    val settings by rememberAppSettings()
    val notes by produceState<VoiceNotesState>(VoiceNotesState.Reading, song.stemsFileName, take?.id) {
        value = VoiceNotesState.Reading
        value = VoiceNotesState.Ready(if (take != null) vm.takeTrack(take) else vm.voiceNotes(song))
    }
    // The other voices heard (e.g. the second singer): drawn grey behind, to see the two parts together.
    val otherIds = player.audibleVoices.filter { it != focus }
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
        VoiceNotesState.Reading -> BusyLine(stringResource(R.string.song_voice_notes_reading), Modifier.padding(vertical = 8.dp))
        is VoiceNotesState.Ready -> {
            val track = n.track
            // A song without singing (e.g. already a backing track): its "voice" is near silence.
            if (track == null || track.hz.count { !it.isNaN() } < track.hz.size / 100) {
                HintText(stringResource(R.string.song_voice_notes_none), Modifier.padding(vertical = 8.dp))
                return
            }
            val shift = wholeSemitones(player.semitones, player.cents)
            val reference = TuningReference.ofBase(key, settings.a4)
            fun curveOf(t: Take?, tr: PitchTrack): PitchCurve =
                if (t != null) TakeCurve(tr, t, reference.a4, shift.toDouble()) else TrackCurve(tr, reference.a4, shift.toDouble())
            val curve = remember(track, take, reference.a4, shift) { curveOf(take, track) }
            val others = remember(otherTracks, reference.a4, shift) { otherTracks.map { (t, tr) -> curveOf(t, tr) } }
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

/** Splitting the voice from the base: what it is for and what it costs, then how far it is. */
@Composable
private fun Separation(vm: LibraryViewModel, song: Song) {
    val separation by vm.separation.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running = separation.step
    Column(Modifier.padding(horizontal = 4.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.song_sep_title), style = MaterialTheme.typography.titleMedium, fontSize = 18.sp)
        when {
            running != null && separation.songId == song.id -> {
                val (text, progress) = SeparationService.describe(context, running)
                Text(text)
                if (progress >= 0) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                HintText(stringResource(R.string.song_sep_background))
                TextButton(onClick = vm::cancelSeparation) { Text(stringResource(R.string.common_cancel)) }
            }
            running != null -> Text(
                stringResource(R.string.song_sep_other_running),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> {
                Text(stringResource(R.string.song_sep_intro), style = MaterialTheme.typography.bodyMedium)
                separation.error?.takeIf { it.first == song.id }?.let { (_, message) ->
                    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = {
                        vm.startSeparation(song)
                        scope.launch { BatteryExemption.askOnce(context) }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.song_sep_start)) }
                val firstTime = if (!vm.separation.models.isReady) stringResource(R.string.song_sep_first_download) + " " else ""
                val minutes = (song.durationMs * 2 / 60_000).coerceAtLeast(1)
                val cost = if (song.durationMs > 0) {
                    stringResource(R.string.song_sep_cost, minutes, SEPARATION_MB_PER_MINUTE)
                } else {
                    stringResource(R.string.song_sep_cost_no_duration, SEPARATION_MB_PER_MINUTE)
                }
                HintText(firstTime + cost)
            }
        }
    }
}

@Composable
private fun DeleteSeparation(vm: LibraryViewModel, song: Song) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.song_sep_delete)) }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.song_sep_delete_title),
            message = stringResource(R.string.song_sep_delete_message, vm.stemsSizeBytes(song) / 1_000_000),
            onDismiss = { confirm = false },
            onConfirm = {
                confirm = false
                vm.deleteStems(song)
            },
        )
    }
}
