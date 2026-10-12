package it.michele.diapason.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.michele.diapason.R
import it.michele.diapason.audio.analysis.KeyTrack
import it.michele.diapason.audio.player.LoopRange
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.audio.recorder.RecordingGuide
import it.michele.diapason.library.SingingScore
import it.michele.diapason.library.Song
import it.michele.diapason.library.Take
import it.michele.diapason.library.TrimRange
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.intonationOf
import kotlin.math.roundToInt

/** "82", "–" (too little singing to judge) or null (not worked out yet). */
internal fun scoreLabel(score: SingingScore?): String? = when {
    score == null -> null
    score.score < 0 -> "–"
    else -> "${score.score}"
}

/** Takes that can be heard over the base, oldest first (so their numbers read in order). */
internal fun voiceTakes(song: Song): List<Take> = song.takes.filter { it.withBase }.sortedBy { it.createdAt }

/**
 * Which voice is heard over the base: the original one (or none, for a song that is not
 * separated) or one of the takes, each with its score.
 */
@Composable
internal fun VoiceChoices(vm: LibraryViewModel, song: Song, player: PlayerUiState) {
    val takes = voiceTakes(song)
    if (takes.isEmpty()) return
    Text(
        stringResource(R.string.voice_heard),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            val name = stringResource(if (song.stemsFileName != null) R.string.voice_original else R.string.voice_none)
            val label = scoreLabel(song.voiceScore)?.takeIf { song.stemsFileName != null }?.let { "$name · $it" } ?: name
            FilterChip(selected = player.voiceTakeId == null, onClick = { vm.selectVoice(song, null) }, label = { Text(label) })
        }
        items(takes, key = { it.id }) { take ->
            val label = scoreLabel(take.score)?.let { "${take.label} · $it" } ?: take.label
            FilterChip(selected = player.voiceTakeId == take.id, onClick = { vm.selectVoice(song, take) }, label = { Text(label) })
        }
    }
    if (player.voiceLoading) Busy(stringResource(R.string.voice_preparing))
}

/** The score of the voice heard, and the passages to practise (a tap loops one). */
@Composable
internal fun ScoreSummary(vm: LibraryViewModel, song: Song, player: PlayerUiState, working: Boolean) {
    val take = song.takes.firstOrNull { it.id == player.voiceTakeId }
    val score = if (take != null) take.score else song.voiceScore.takeIf { song.stemsFileName != null }
    if (take == null && song.stemsFileName == null) return
    when {
        score == null && working -> Busy(stringResource(R.string.score_working))
        score == null -> Unit
        score.score < 0 -> Hint(stringResource(R.string.score_too_little))
        else -> {
            Text(
                stringResource(R.string.score_summary, score.score, score.inScalePercent, score.centsOff),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (score.weakSpots.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.score_weak_spots), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(score.weakSpots) { spot ->
                            AssistChip(
                                onClick = {
                                    // A little before, to hear how the passage comes in.
                                    vm.engine.setLoop(LoopRange((spot.startMs - 1_000).coerceAtLeast(0), spot.endMs))
                                    vm.engine.play()
                                },
                                label = { Text(formatTime(spot.startMs)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Colours for the notes graph when the key is known: in the key and close to the centre
 * green, in the key but off-centre amber, outside the key red. [shift] is the transposition
 * the notes are drawn with (the key moves with them).
 */
internal fun keyColors(key: KeyTrack, shift: Double, tolerance: Int): (Double, Float) -> Color = { seconds, midi ->
    val original = midi - shift - key.tuningCents / 100
    val nearest = original.roundToInt()
    val fits = key.allowedAt(seconds)?.get(Math.floorMod(nearest, 12))
    if (fits == false) Palette.Bad else intonationOf((original - nearest) * 100, tolerance).color
}

/** The notes of the key at [seconds], moved by [shift] semitones like the notes drawn. */
internal fun keyScale(key: KeyTrack, seconds: Double, shift: Double): BooleanArray? {
    val allowed = key.allowedAt(seconds) ?: return null
    val move = shift.roundToInt()
    return BooleanArray(12) { pc -> allowed[Math.floorMod(pc - move, 12)] }
}

/** "The music seems to go from 0:38 to 4:20: keep only that?" with Cut / Review / No. */
@Composable
internal fun TrimSuggestion(text: String, onAccept: () -> Unit, onReview: () -> Unit, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.trim_no)) }
                TextButton(onClick = onReview) { Text(stringResource(R.string.trim_review)) }
                TextButton(onClick = onAccept) { Text(stringResource(R.string.trim_accept), fontWeight = FontWeight.Bold) }
            }
        }
    }
}

/** Text of a suggested cut: start, end, or both. */
@Composable
internal fun trimSuggestionText(range: TrimRange, durationMs: Long, singing: Boolean): String {
    val end = if (range.endMs > 0) range.endMs else durationMs
    return stringResource(if (singing) R.string.trim_suggest_take else R.string.trim_suggest_song, formatTime(range.startMs), formatTime(end))
}

/**
 * Choose the part to keep: two handles over the waveform. [onListen] plays from a position,
 * to hear where the singing (or the music) really starts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrimDialog(
    title: String,
    peaks: FloatArray?,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    suggestion: TrimRange?,
    onListen: (Long) -> Unit,
    onDismiss: () -> Unit,
    onSave: (startMs: Long, endMs: Long) -> Unit,
) {
    val total = durationMs.coerceAtLeast(1).toFloat()
    var range by remember { mutableStateOf(startMs.toFloat()..(if (endMs > 0) endMs.toFloat() else total)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp),
                ) {
                    val bars = peaks ?: return@Canvas
                    if (bars.isEmpty()) return@Canvas
                    val step = size.width / bars.size
                    for (i in bars.indices) {
                        val t = (i + 0.5f) / bars.size * total
                        val kept = t >= range.start && t <= range.endInclusive
                        val h = (bars[i] * size.height).coerceAtLeast(2f)
                        drawRect(
                            if (kept) Palette.Primary else Palette.Outline,
                            topLeft = Offset(i * step, (size.height - h) / 2),
                            size = Size((step * 0.7f).coerceAtLeast(1f), h),
                        )
                    }
                }
                RangeSlider(value = range, onValueChange = { range = it }, valueRange = 0f..total)
                Row {
                    Text(stringResource(R.string.trim_start, formatTime(range.start.toLong())), modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.trim_end, formatTime(range.endInclusive.toLong())))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = { onListen(range.start.toLong()) }, label = { Text(stringResource(R.string.trim_listen)) })
                    if (suggestion != null) {
                        AssistChip(
                            onClick = { range = suggestion.startMs.toFloat()..(if (suggestion.endMs > 0) suggestion.endMs.toFloat() else total) },
                            label = { Text(stringResource(R.string.trim_suggested)) },
                        )
                    }
                    AssistChip(onClick = { range = 0f..total }, label = { Text(stringResource(R.string.trim_all)) })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val start = range.start.toLong()
                // Within half a second of the end means "to the end".
                val end = range.endInclusive.toLong().takeIf { it < durationMs - 500 } ?: 0L
                onSave(start, end)
            }) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/**
 * What plays in the headphones besides the base while recording: nothing (the user sings
 * instead of the voice), the original voice or an earlier take, at a chosen volume.
 */
@Composable
internal fun GuideChoice(song: Song, guide: String, volume: Float, onGuide: (String) -> Unit, onVolume: (Float) -> Unit) {
    val takes = voiceTakes(song)
    if (song.stemsFileName == null && takes.isEmpty()) return
    Text(stringResource(R.string.guide_title), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        item { FilterChip(selected = guide == GUIDE_NONE, onClick = { onGuide(GUIDE_NONE) }, label = { Text(stringResource(R.string.guide_base_only)) }) }
        if (song.stemsFileName != null) {
            item { FilterChip(selected = guide == GUIDE_ORIGINAL, onClick = { onGuide(GUIDE_ORIGINAL) }, label = { Text(stringResource(R.string.guide_original)) }) }
        }
        items(takes, key = { it.id }) { take ->
            FilterChip(selected = guide == take.id, onClick = { onGuide(take.id) }, label = { Text(take.label) })
        }
    }
    if (guide != GUIDE_NONE) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.guide_volume), style = MaterialTheme.typography.bodySmall)
            Slider(value = volume, onValueChange = onVolume, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            Text(stringResource(R.string.player_percent, (volume * 100).roundToInt()), style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal const val GUIDE_NONE = "base"
internal const val GUIDE_ORIGINAL = "original"

/** The guide chosen in [GuideChoice], ready for the recorder. */
internal fun recordingGuide(song: Song, guide: String, volume: Float): RecordingGuide = when (guide) {
    GUIDE_NONE -> RecordingGuide.BaseOnly
    GUIDE_ORIGINAL -> if (song.stemsFileName != null) RecordingGuide.Original(volume) else RecordingGuide.BaseOnly
    else -> song.takes.firstOrNull { it.id == guide }?.let { RecordingGuide.EarlierTake(it, volume) } ?: RecordingGuide.BaseOnly
}

@Composable
private fun Busy(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        Hint(text)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
