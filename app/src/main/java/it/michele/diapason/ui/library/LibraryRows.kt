package it.michele.diapason.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.michele.diapason.R
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.day
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlin.math.roundToInt

/** The square at the start of a row: a letter, a number or an icon. */
internal class RowTile(val text: String = "", val icon: ImageVector? = null)

/**
 * One row of a list of the library: a tile, what it is, what is in it, and at the [end] its menu.
 * Songs, folders and recordings look the same everywhere.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LibraryRow(
    tile: RowTile,
    title: String,
    details: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** What tells it apart from others with the same title (a take's name): in view however long the title is. */
    titleEnd: String = "",
    /** A third line, only where there is something to say. */
    contents: String = "",
    /** In the player now. */
    current: Boolean = false,
    /** Selected or not, while things are being selected (null otherwise). */
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    end: @Composable RowScope.() -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected == true) colors.primaryContainer.copy(alpha = 0.5f) else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = stringResource(R.string.library_select))
            .then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .background(if (current || selected == true) colors.primaryContainer else colors.surfaceContainerHigh, RoundedCornerShape(12.dp)),
        ) {
            when {
                selected == true -> Icon(Icons.Filled.Check, contentDescription = null, tint = Palette.Accent)
                tile.icon != null -> Icon(tile.icon, contentDescription = null, tint = if (current) colors.onPrimaryContainer else colors.primary, modifier = Modifier.size(22.dp))
                else -> Text(tile.text, style = MaterialTheme.typography.titleMedium, color = if (current) colors.onPrimaryContainer else colors.primary)
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(1.dp),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        ) {
            val name = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, color = if (current) colors.primary else colors.onSurface)
            Row {
                Text(title, style = name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (titleEnd.isNotEmpty()) Text(" · $titleEnd", style = name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
            }
            val small = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp)
            if (details.isNotEmpty()) Text(details, style = small, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (contents.isNotEmpty()) Text(contents, style = small, color = colors.onSurface.copy(alpha = 0.8f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        end()
    }
}

/** The ⋮ of a row, which opens the menu of [name]. */
@Composable
internal fun MenuButton(name: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.library_options_of, name)) }
}

/**
 * One song: what it is, the version a tap opens, and in words what all its versions hold. A long
 * press selects it, and then a tap selects the others.
 */
@Composable
internal fun SongRow(
    vm: LibraryViewModel,
    library: Library,
    song: SongGroup,
    player: PlayerUiState,
    selection: Set<String>,
    /** False while a take is being recorded: no song can be changed or selected. */
    free: Boolean,
    onMenu: (Song) -> Unit,
    modifier: Modifier = Modifier,
    /** Its place in a setlist, shown in the tile. */
    number: Int? = null,
    /** After the menu: the handle to move it. */
    handle: @Composable () -> Unit = {},
) {
    val shown = song.shown(player.songId)
    val current = song.versions.any { it.id == player.songId }
    val selecting = selection.isNotEmpty()
    LibraryRow(
        tile = when {
            current -> RowTile(icon = if (player.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow)
            else -> RowTile(number?.toString() ?: song.title.firstOrNull()?.uppercase() ?: "♪")
        },
        title = song.title,
        details = listOfNotNull(
            (listOf(shown) + song.versions).firstOrNull { it.artist.isNotBlank() }?.artist,
            shown.durationMs.takeIf { it > 0 }?.let(::formatTime),
            if (song.versions.size > 1) versionLabel(library, shown) else formatDay(shown.day),
        ).joinToString(" · "),
        contents = songContents(song, shown),
        current = current,
        selected = if (selecting) song.versions.any { it.id in selection } else null,
        onClick = { if (selecting) vm.toggleSelection(song) else vm.openSong(shown) },
        onLongClick = { if (free) vm.toggleSelection(song) },
        modifier = modifier,
    ) {
        if (selecting) {
            // The room of the menu (and of the handle): the rows keep their height, and the list does not move.
            Spacer(Modifier.width(if (number != null) 96.dp else 48.dp))
        } else {
            MenuButton(song.title, enabled = free) { onMenu(shown) }
            handle()
        }
    }
}

/** "3 versions · 3 loops · 2 takes · voice separated · speed 90%": all the versions, and the speed of the one [shown]. */
@Composable
private fun songContents(song: SongGroup, shown: Song): String {
    val versions = song.versions
    val loops = versions.sumOf { it.loops.size }
    val takes = versions.sumOf { it.takes.size }
    return listOfNotNull(
        versions.size.takeIf { it > 1 }?.let { pluralStringResource(R.plurals.library_versions, it, it) },
        loops.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.song_loops_count, it, it) },
        takes.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.package_takes, it, it) },
        stringResource(R.string.library_badge_stems).takeIf { versions.any { it.stemsFileName != null } },
        if (shown.speed != 1.0) stringResource(R.string.library_speed, (shown.speed * 100).roundToInt()) else null,
    ).joinToString(" · ")
}

/** "13 Oct 2026 - bridge": the day of a version, and what tells it apart if its title says it. */
internal fun versionLabel(library: Library, song: Song): String =
    formatDay(song.day) + (library.partOf(song)?.let { " - $it" } ?: "")

/** The state of a list found again where it was left ([place]), after a song's page or another tab of the app. */
@Composable
internal fun rememberListState(place: ListPlace): LazyListState {
    val state = remember(place) { LazyListState(place.index, place.offset) }
    DisposableEffect(state) {
        onDispose {
            place.index = state.firstVisibleItemIndex
            place.offset = state.firstVisibleItemScrollOffset
        }
    }
    return state
}
