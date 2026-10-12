package it.michele.diapason.ui.library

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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Folder
import it.michele.diapason.library.Song
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime

/** A folder (setlist): its songs in order, drag to reorder, add or import songs into it. */
@Composable
internal fun FolderPage(vm: LibraryViewModel, folder: Folder, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val songs = folder.songIds.mapNotNull { library.song(it) }
    // While this page is open, imported files go straight into the folder.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }
    var menu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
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

        if (songs.isEmpty()) {
            Text(
                stringResource(R.string.folder_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
        } else {
            if (songs.size > 1) {
                Text(
                    stringResource(R.string.folder_drag_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            ReorderableSongs(
                songs = songs,
                currentId = player.songId,
                isPlaying = player.isPlaying,
                onOpen = vm::openSong,
                onRemove = { vm.removeFromFolder(folder.id, it) },
                onOrder = { vm.setFolderOrder(folder.id, it) },
                modifier = Modifier.weight(1f),
            )
        }
        if (player.songId != null) {
            MiniPlayer(
                state = player,
                onToggle = vm.engine::togglePlay,
                onOpen = { library.song(player.songId)?.let(vm::openSong) },
            )
        }
    }
}

/**
 * List whose rows can be dragged by their handle. While dragging, a local copy of the order
 * changes as the row passes its neighbours; the new order is saved when the finger lifts.
 */
@Composable
private fun ReorderableSongs(
    songs: List<Song>,
    currentId: String?,
    isPlaying: Boolean,
    onOpen: (Song) -> Unit,
    onRemove: (Song) -> Unit,
    onOrder: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val byId = songs.associateBy { it.id }
    val dragOrder = remember { mutableStateListOf<String>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val ids = if (draggingId != null) dragOrder.toList() else songs.map { it.id }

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
            val song = byId[id] ?: return@itemsIndexed
            val dragging = id == draggingId
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                    .then(if (dragging) Modifier.shadow(8.dp) else Modifier.animateItem()),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .pointerInput(id) {
                            detectDragGestures(
                                onDragStart = {
                                    dragOrder.clear()
                                    dragOrder.addAll(songs.map { it.id })
                                    draggingId = id
                                    dragOffset = 0f
                                },
                                onDragEnd = {
                                    onOrder(dragOrder.toList())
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
                SongRow(
                    song = song,
                    isCurrent = currentId == song.id,
                    isPlaying = currentId == song.id && isPlaying,
                    selected = false,
                    selectionMode = false,
                    onClick = { onOpen(song) },
                    onLongClick = null,
                    modifier = Modifier.weight(1f),
                    menu = {
                        IconButton(onClick = { onRemove(song) }) {
                            Icon(Icons.Outlined.RemoveCircleOutline, contentDescription = stringResource(R.string.folder_remove))
                        }
                    },
                )
            }
        }
    }
}

/** Choose songs of the library to add to a folder (search + check boxes). */
@Composable
internal fun SongPickerDialog(
    songs: List<Song>,
    alreadyIn: Set<String>,
    folderName: String,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    val shown = songs
        .filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) || it.artist.contains(query.trim(), ignoreCase = true) }
        .sortedBy { it.title.lowercase() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_add_to, folderName)) },
        text = {
            Column {
                if (songs.isEmpty()) {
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
                        items(shown, key = { it.id }) { song ->
                            val present = song.id in alreadyIn
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !present) { checked = if (song.id in checked) checked - song.id else checked + song.id },
                            ) {
                                Checkbox(checked = present || song.id in checked, onCheckedChange = null, enabled = !present, modifier = Modifier.padding(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = if (present) {
                                        stringResource(R.string.folder_already_in)
                                    } else {
                                        // Versions of a song have the same title: the date tells them apart.
                                        listOfNotNull(song.artist.ifBlank { null }, song.date.takeIf { it > 0 }?.let(::formatDay)).joinToString(" · ")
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
            TextButton(onClick = { onConfirm(checked.toList()) }, enabled = checked.isNotEmpty()) {
                Text(if (checked.isEmpty()) stringResource(R.string.library_add) else stringResource(R.string.library_add_count, checked.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
