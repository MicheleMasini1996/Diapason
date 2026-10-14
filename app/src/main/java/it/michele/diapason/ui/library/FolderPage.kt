package it.michele.diapason.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Folder
import it.michele.diapason.library.Library
import it.michele.diapason.library.Song
import it.michele.diapason.library.day
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.components.shareAudioFiles

/**
 * A folder (setlist): its songs in order, drag to reorder, add or import songs into it. A song
 * with several versions shows like in the Songs list: one row that opens to show every version
 * in the library. A long press selects songs (or single versions), to send their audio files.
 */
@Composable
internal fun FolderPage(vm: LibraryViewModel, folder: Folder, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val expanded by vm.expanded.collectAsStateWithLifecycle()
    val sending by vm.preparingAudio.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val entries = remember(library, folder) { vm.folderGroups(library, folder) }
    val songs = entries.mapNotNull { library.song(it.songId) }
    // While this page is open, imported files go straight into the folder.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }
    var menu by remember { mutableStateOf(false) }

    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) {
            val everything = entries.flatMap { it.group.versions }
            val chosen = everything.filter { it.id in selection }
            val title = sendTitle(chosen)
            Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(4.dp)) {
                    IconButton(onClick = vm::clearSelection) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_selection)) }
                    Text(
                        pluralStringResource(R.plurals.library_selected_count, chosen.size, chosen.size),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.selectAll(everything) }) { Text(stringResource(R.string.library_select_all)) }
                    SendButton(sending) {
                        vm.prepareSongsToSend(chosen) { files ->
                            context.shareAudioFiles(files, title)
                            vm.clearSelection()
                        }
                    }
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = { vm.openFolder(null) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.folder_back)) }
            Column(Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val count = pluralStringResource(R.plurals.library_song_count, songs.size, songs.size)
                Text(
                    buildString {
                        append(count)
                        val total = songs.sumOf { it.durationMs }
                        if (total > 0) append(" · ${formatTime(total)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.library_folder_options)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.library_rename_folder)) }, onClick = { menu = false; onDialog(LibraryDialog.RenameFolder(folder)) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.library_delete_folder)) }, onClick = { menu = false; onDialog(LibraryDialog.DeleteFolder(folder)) })
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            FilledTonalButton(onClick = { onDialog(LibraryDialog.AddSongs(folder)) }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.library_add_songs))
            }
            OutlinedButton(onClick = { picker.launch(AUDIO_TYPES) }) {
                Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.folder_from_phone))
            }
        }

        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.folder_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
        } else {
            if (entries.size > 1) {
                Text(
                    stringResource(R.string.folder_drag_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            ReorderableEntries(
                entries = entries,
                library = library,
                expanded = expanded,
                selection = selection,
                currentId = player.songId,
                isPlaying = player.isPlaying,
                vm = vm,
                folder = folder,
                onDialog = onDialog,
                modifier = Modifier.weight(1f),
            )
        }
        if (player.songId != null && selection.isEmpty()) {
            MiniPlayer(
                state = player,
                onToggle = vm.engine::togglePlay,
                onOpen = { library.song(player.songId)?.let(vm::openSong) },
            )
        }
    }
}

/**
 * The places of the folder; each can be dragged by its handle. While dragging, a local copy of
 * the order changes as the row passes its neighbours; the new order is saved when the finger
 * lifts. A song with versions opens below its row, as in the Songs list.
 */
@Composable
private fun ReorderableEntries(
    entries: List<FolderEntry>,
    library: Library,
    expanded: Set<String>,
    selection: Set<String>,
    currentId: String?,
    isPlaying: Boolean,
    vm: LibraryViewModel,
    folder: Folder,
    onDialog: (LibraryDialog) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val byId = entries.associateBy { it.songId }
    val dragOrder = remember { mutableStateListOf<String>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val ids = if (draggingId != null) dragOrder.toList() else entries.map { it.songId }
    val selecting = selection.isNotEmpty()

    fun moveIfNeeded() {
        val key = draggingId ?: return
        val visible = listState.layoutInfo.visibleItemsInfo
        val current = visible.firstOrNull { it.key == key } ?: return
        val center = current.offset + dragOffset + current.size / 2
        val target = visible.firstOrNull { it.key != key && center > it.offset && center < it.offset + it.size } ?: return
        val from = dragOrder.indexOf(key)
        val to = dragOrder.indexOf(target.key)
        if (from < 0 || to < 0) return
        dragOrder.removeAt(from)
        dragOrder.add(to, key)
        // The row now sits where its neighbour was: compensate so it stays under the finger.
        dragOffset += current.offset - target.offset
    }

    LazyColumn(state = listState, modifier = modifier, contentPadding = PaddingValues(bottom = 24.dp)) {
        itemsIndexed(ids, key = { _, id -> id }) { index, id ->
            val entry = byId[id] ?: return@itemsIndexed
            val group = entry.group
            val dragging = id == draggingId
            Column(
                Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                    .then(if (dragging) Modifier.shadow(8.dp) else Modifier.animateItem()),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .pointerInput(id) {
                                detectDragGestures(
                                    onDragStart = {
                                        dragOrder.clear()
                                        dragOrder.addAll(entries.map { it.songId })
                                        draggingId = id
                                        dragOffset = 0f
                                    },
                                    onDragEnd = {
                                        vm.setFolderOrder(folder.id, dragOrder.toList())
                                        draggingId = null
                                        dragOffset = 0f
                                    },
                                    onDragCancel = {
                                        draggingId = null
                                        dragOffset = 0f
                                    },
                                ) { change, amount ->
                                    change.consume()
                                    dragOffset += amount.y
                                    moveIfNeeded()
                                }
                            },
                    ) {
                        Icon(Icons.Outlined.DragHandle, contentDescription = stringResource(R.string.folder_drag_handle), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        "${index + 1}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(22.dp),
                    )
                    val remove: @Composable () -> Unit = {
                        IconButton(onClick = { vm.removeFromFolder(folder.id, library.song(id) ?: group.versions.first()) }) {
                            Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = stringResource(R.string.folder_remove))
                        }
                    }
                    val single = group.versions.singleOrNull()
                    if (single != null) {
                        SongRow(
                            song = single,
                            isCurrent = currentId == single.id,
                            isPlaying = currentId == single.id && isPlaying,
                            selected = single.id in selection,
                            selectionMode = selecting,
                            onClick = { if (selecting) vm.toggleSelection(single) else vm.openSong(single) },
                            onLongClick = { vm.toggleSelection(single) },
                            modifier = Modifier.weight(1f),
                            menu = remove,
                        )
                    } else {
                        VersionsRow(
                            group = group,
                            expanded = group.key in expanded,
                            isCurrent = group.versions.any { it.id == currentId },
                            selected = group.versions.all { it.id in selection },
                            selectionMode = selecting,
                            onClick = { if (selecting) vm.toggleSelection(group.versions) else vm.toggleExpanded(group) },
                            onLongClick = { vm.toggleSelection(group.versions) },
                            modifier = Modifier.weight(1f),
                            trailing = remove,
                        )
                    }
                }
                // The versions, below the song (not while it is being moved).
                if (group.versions.size > 1 && group.key in expanded && draggingId == null) {
                    group.versions.forEach { song ->
                        SongRow(
                            song = song,
                            title = versionLabel(library, song),
                            titleLines = 2,
                            details = versionDetails(library, song, group),
                            isCurrent = currentId == song.id,
                            isPlaying = currentId == song.id && isPlaying,
                            selected = song.id in selection,
                            selectionMode = selecting,
                            onClick = { if (selecting) vm.toggleSelection(song) else vm.openSong(song) },
                            onLongClick = { vm.toggleSelection(song) },
                            // Under the song's row, a little in (like the Songs list).
                            leading = { Spacer(Modifier.width(84.dp)) },
                            menu = { SongMenu(song, inFolder = null, vm = vm, onDialog = onDialog) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Choose songs of the library to add to a folder (search + check boxes), one row per song as in
 * the Songs list: the folder shows all its versions anyway.
 */
@Composable
internal fun SongPickerDialog(
    library: Library,
    folder: Folder,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    val groups = remember(library) {
        library.songs.groupBy { library.groupOf(it) }.map { (key, versions) ->
            val newestFirst = versions.sortedByDescending { it.day }
            PickerGroup(key, if (versions.size == 1) versions[0].title else library.groupTitle(newestFirst), versions.firstNotNullOfOrNull { it.artist.ifBlank { null } }.orEmpty(), newestFirst)
        }.sortedBy { it.title.lowercase() }
    }
    val inFolder = remember(library, folder) { folder.songIds.mapNotNull { library.song(it) }.mapTo(HashSet()) { library.groupOf(it) } }
    val needle = query.trim()
    val shown = groups.filter { g -> needle.isEmpty() || g.title.contains(needle, ignoreCase = true) || g.artist.contains(needle, ignoreCase = true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_add_to, folder.name)) },
        text = {
            Column {
                if (groups.isEmpty()) {
                    Text(stringResource(R.string.folder_picker_empty))
                } else {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.folder_search)) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(shown, key = { it.key }) { group ->
                            val present = group.key in inFolder
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !present) { checked = if (group.key in checked) checked - group.key else checked + group.key },
                            ) {
                                Checkbox(checked = present || group.key in checked, onCheckedChange = null, enabled = !present, modifier = Modifier.padding(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(group.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = when {
                                        present -> stringResource(R.string.folder_already_in)
                                        group.versions.size > 1 -> listOfNotNull(
                                            group.artist.ifBlank { null },
                                            pluralStringResource(R.plurals.library_versions, group.versions.size, group.versions.size),
                                        ).joinToString(" · ")
                                        else -> listOfNotNull(group.artist.ifBlank { null }, group.versions[0].date.takeIf { it > 0 }?.let(::formatDay)).joinToString(" · ")
                                    }
                                    if (sub.isNotBlank()) {
                                        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                // The newest version takes the song's place; the folder shows the others under it.
                onClick = { onConfirm(groups.filter { it.key in checked }.map { it.versions.first().id }) },
                enabled = checked.isNotEmpty(),
            ) {
                Text(if (checked.isEmpty()) stringResource(R.string.library_add) else stringResource(R.string.library_add_count, checked.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/** A song of the picker, with all its versions (newest first). */
private class PickerGroup(val key: String, val title: String, val artist: String, val versions: List<Song>)
