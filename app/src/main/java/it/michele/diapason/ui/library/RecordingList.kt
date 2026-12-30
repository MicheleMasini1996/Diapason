package it.michele.diapason.ui.library

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.voice.RecordingDialog
import it.michele.diapason.ui.voice.RecordingsViewModel
import it.michele.diapason.ui.voice.VoiceEntry
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date

/**
 * Everything sung, in the library: the recordings of the Voice tab, which open their player, then
 * the takes of the songs, which open in their song. [entries] are those that answer the search.
 */
@Composable
internal fun RecordingsSection(vm: LibraryViewModel, recordings: RecordingsViewModel, entries: List<VoiceEntry>?, empty: Boolean, onDialog: (LibraryDialog) -> Unit) {
    val selection by recordings.selection.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    val state = rememberListState(vm.placeOf("recordings"))
    KeyboardGoesWithScroll(state)
    if (entries.isNullOrEmpty()) {
        if (entries != null) {
            Text(
                stringResource(if (empty) R.string.library_no_recordings else R.string.library_no_recording_match),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
        return
    }
    val (free, takes) = entries.partition { it.recording != null }
    val alike = remember(entries) { recordingsAlike(free) }
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 12.dp)) {
        for ((label, list) in listOf(R.string.library_recordings_free to free, R.string.library_recordings_takes to takes)) {
            if (list.isEmpty()) continue
            item(key = label) { ListHeading(stringResource(label)) }
            items(list, key = { it.id }) { entry ->
                EntryRow(
                    entry = entry,
                    showTime = entry.id in alike,
                    selected = if (selection.isEmpty()) null else entry.id in selection,
                    // While a take is being recorded nothing else changes.
                    enabled = !takeState.isRecording,
                    onOpen = {
                        when {
                            selection.isNotEmpty() -> recordings.toggleSelection(entry)
                            entry.song != null -> vm.openTakeOf(entry.song, entry.take?.id)
                            else -> {
                                recordings.load(entry)
                                vm.openRecording(entry.id)
                            }
                        }
                    },
                    onSelect = { recordings.toggleSelection(entry) },
                    onMenu = {
                        if (entry.recording != null) onDialog(LibraryDialog.OfRecording(RecordingDialog.Menu(entry.recording)))
                        if (entry.song != null && entry.take != null) onDialog(LibraryDialog.OfSong(entry.song, SongDialog.TakeMenu(entry.take)))
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: VoiceEntry,
    showTime: Boolean,
    selected: Boolean?,
    enabled: Boolean,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val take = entry.take
    val title = entry.title.ifBlank { stringResource(R.string.recordings_untitled) }
    LibraryRow(
        tile = RowTile(icon = if (take != null) Icons.Outlined.MusicNote else Icons.Outlined.Mic),
        title = title,
        titleEnd = take?.label.orEmpty(),
        details = listOfNotNull(
            formatDay(entry.date),
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(entry.date)).takeIf { showTime },
            formatTime(entry.durationMs),
            take?.let { stringResource(if (it.withBase) R.string.recordings_take_over_song else R.string.recordings_take_voice_only) },
            // The name of a take already says who sang it.
            entry.recording?.sharedBy?.takeIf { it.isNotBlank() }?.let { stringResource(R.string.share_from, it) },
        ).joinToString(" · "),
        selected = selected,
        onClick = onOpen,
        onLongClick = { if (enabled) onSelect() },
        modifier = modifier,
    ) {
        scoreLabel(take?.score)?.let { score ->
            val description = stringResource(R.string.take_score, score)
            ScorePill(score, Modifier.clearAndSetSemantics { contentDescription = description })
        }
        if (selected == null) {
            MenuButton(listOfNotNull(title, take?.label).joinToString(", "), enabled = enabled, onClick = onMenu)
        } else {
            Spacer(Modifier.width(48.dp))
        }
    }
}

/** The name of a group of rows. */
@Composable
private fun ListHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

/**
 * The recordings whose row needs the time too: those without a title, and those with the title and
 * the day of another one, such as one song sung again and again in an evening.
 */
internal fun recordingsAlike(entries: List<VoiceEntry>, zone: ZoneId = ZoneId.systemDefault()): Set<String> =
    entries.groupBy { it.title.trim().lowercase() to Instant.ofEpochMilli(it.date).atZone(zone).toLocalDate() }
        .filter { (key, same) -> key.first.isEmpty() || same.size > 1 }
        .values.flatten().mapTo(HashSet()) { it.id }

/** Its song or title, its singer, or the friend it came from has these [words]. */
internal fun VoiceEntry.answers(words: String): Boolean =
    listOfNotNull(title, artist, take?.label, take?.sharedBy, recording?.sharedBy).any { it.contains(words, ignoreCase = true) }
