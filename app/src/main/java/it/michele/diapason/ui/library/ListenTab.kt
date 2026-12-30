package it.michele.diapason.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.michele.diapason.R
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.SavedLoop
import it.michele.diapason.library.Song
import it.michele.diapason.ui.theme.Palette
import kotlin.math.abs
import kotlin.math.roundToInt

/** The "Listen" part of a song's page: how fast and in which key it plays, and its saved loops. */
@Composable
internal fun ListenTab(vm: LibraryViewModel, song: Song, player: PlayerUiState, durationMs: Long, onDialog: (SongDialog) -> Unit) {
    // Talk before or after a rehearsal recording: offer to cut it.
    song.trimSuggestion?.takeIf { !song.trimReviewed }?.let { range ->
        TrimSuggestion(
            text = trimSuggestionText(range, durationMs, singing = false),
            onAccept = { vm.setSongTrim(song, range.startMs, range.endMs) },
            onReview = { onDialog(SongDialog.Trim) },
            onDismiss = { vm.dismissSongTrim(song) },
        )
    }
    SpeedCard(player.speed, vm.engine::setSpeed)
    PitchCard(
        semitones = player.semitones,
        cents = player.cents,
        onPitch = vm.engine::setPitch,
        // One tap undoes everything that changes how the song sounds.
        onReset = if (player.semitones == 0 && player.cents == 0 && isOriginal(player.speed)) {
            null
        } else {
            { vm.engine.setSpeed(1.0); vm.engine.setPitch(0, 0) }
        },
    )
    Column {
        SectionTitle(stringResource(R.string.song_loops), Modifier.padding(top = 6.dp, bottom = 4.dp))
        if (song.loops.isEmpty()) {
            Text(
                stringResource(R.string.song_loops_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        song.loops.forEach { loop ->
            LoopRow(
                loop = loop,
                active = player.loop == LoopRange(loop.startMs, loop.endMs),
                onPlay = {
                    vm.engine.setLoop(LoopRange(loop.startMs, loop.endMs))
                    vm.engine.play()
                },
                onMenu = { onDialog(SongDialog.LoopMenu(loop)) },
            )
        }
    }
}

private val SPEED_PRESETS = listOf(0.5, 0.6, 0.7, 0.75, 0.8, 0.9, 1.0)

private fun isOriginal(speed: Double) = abs(speed - 1.0) < 0.005

/** Speed: −/+ 5 %, a slider for big jumps and presets for common practice tempos. */
@Composable
private fun SpeedCard(speed: Double, onSpeed: (Double) -> Unit) {
    val title = stringResource(R.string.player_speed)
    SongCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionTitle(title, Modifier.weight(1f))
            Text(
                stringResource(R.string.player_percent, (speed * 100).roundToInt()),
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, fontFeatureSettings = "tnum"),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(Icons.Outlined.Remove, stringResource(R.string.player_decrease, title)) { onSpeed(stepSpeed(speed, -1)) }
            Slider(
                value = speed.toFloat(),
                onValueChange = { onSpeed(((it * 100).roundToInt() / 100.0)) },
                valueRange = PlayerEngine.MIN_SPEED.toFloat()..PlayerEngine.MAX_SPEED.toFloat(),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
                    .semantics { contentDescription = title },
            )
            StepButton(Icons.Outlined.Add, stringResource(R.string.player_increase, title)) { onSpeed(stepSpeed(speed, +1)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SPEED_PRESETS.forEach { p ->
                ChoiceButton(
                    text = stringResource(R.string.player_percent, (p * 100).roundToInt()),
                    selected = abs(speed - p) < 0.005,
                    onClick = { onSpeed(p) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Snaps to the next multiple of 5 %, so stepping from 73 % goes to 75 %, not 78 %. */
internal fun stepSpeed(speed: Double, direction: Int): Double {
    val percent = (speed * 100).roundToInt()
    val next = if (direction > 0) (percent / 5 + 1) * 5 else ((percent + 4) / 5 - 1) * 5
    return (next / 100.0).coerceIn(PlayerEngine.MIN_SPEED, PlayerEngine.MAX_SPEED)
}

/** The same for the fine tuning: the next multiple of 5 cents, within half a semitone. */
internal fun stepCents(cents: Int, direction: Int): Int {
    val next = if (direction > 0) Math.floorDiv(cents, FINE_STEP) + 1 else -Math.floorDiv(-cents, FINE_STEP) - 1
    return (next * FINE_STEP).coerceIn(-FINE_MAX, FINE_MAX)
}

private const val FINE_STEP = 5
private const val FINE_MAX = 50

/** Transposition in semitones plus a fine tuning in cents (to match a recording that is not at 440 Hz). */
@Composable
private fun PitchCard(semitones: Int, cents: Int, onPitch: (Int, Int) -> Unit, onReset: (() -> Unit)?) {
    SongCard {
        StepRow(
            title = stringResource(R.string.player_key),
            value = if (semitones == 0) {
                stringResource(R.string.player_original)
            } else {
                pluralStringResource(R.plurals.player_semitones, abs(semitones), if (semitones > 0) "+$semitones" else "$semitones")
            },
            onMinus = { onPitch(semitones - 1, cents) },
            onPlus = { onPitch(semitones + 1, cents) },
        )
        StepRow(
            title = stringResource(R.string.player_fine_tuning),
            value = pluralStringResource(R.plurals.player_cents, abs(cents), if (cents > 0) "+$cents" else "$cents"),
            onMinus = { onPitch(semitones, stepCents(cents, -1)) },
            onPlus = { onPitch(semitones, stepCents(cents, +1)) },
        )
        if (onReset != null) {
            TextButton(onClick = onReset, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.player_reset_original)) }
        }
    }
}

@Composable
private fun StepRow(title: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp)) {
        SectionTitle(title, Modifier.weight(1f))
        StepButton(Icons.Outlined.Remove, stringResource(R.string.player_decrease, title), onMinus)
        FittingText(
            value,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
            modifier = Modifier.width(92.dp),
        )
        StepButton(Icons.Outlined.Add, stringResource(R.string.player_increase, title), onPlus)
    }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.primary) }
}

/** A saved passage: a tap repeats it. */
@Composable
private fun LoopRow(loop: SavedLoop, active: Boolean, onPlay: () -> Unit, onMenu: () -> Unit) {
    val color = if (active) Palette.Accent else Color.Unspecified
    Surface(
        color = if (active) Palette.Accent.copy(alpha = 0.12f) else Color.Transparent,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable(onClick = onPlay)
                .heightIn(min = 48.dp)
                .padding(start = 14.dp),
        ) {
            Icon(
                Icons.Outlined.Repeat,
                contentDescription = null,
                tint = if (active) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Text(
                loop.name,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            )
            Text(
                loopTimes(loop),
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            IconButton(onClick = onMenu) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_loop_options)) }
        }
    }
}
