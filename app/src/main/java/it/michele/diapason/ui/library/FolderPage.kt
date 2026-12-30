package it.michele.diapason.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import it.michele.diapason.library.Library
import it.michele.diapason.ui.components.ActionSheet
import it.michele.diapason.ui.components.SheetAction
import it.michele.diapason.ui.components.formatDay

/**
 * A folder (setlist): its songs in order, moved by their handle, with the same rows and menu as in
 * the list of songs. A long press selects songs, to send them together.
 */
@Composable
internal fun FolderPage(vm: LibraryViewModel, folder: Folder, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val entries = remember(library, folder) { library.entriesOf(folder) }
    var adding by remember { mutableStateOf(false) }
    // While this page is open, imported files go straight into the folder.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }

    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) {
            val chosen = library.songs.filter { it.id in selection }
            SelectionBar(
                count = library.groupsOf(chosen).size,
                onClose = vm::clearSelection,
                onAll = { vm.selectAll(entries.map { it.group }) },
                onSend = { onDialog(LibraryDialog.Send(chosen)) },
            )
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 60.dp).padding(horizontal = 4.dp)) {
                IconButton(onClick = { vm.openFolder(null) }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.folder_back)) }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(folder.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HintText(folderInfo(entries, player.songId))
                }
                MenuButton(folder.name) { onDialog(LibraryDialog.FolderMenu(folder)) }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            FilledTonalButton(onClick = { adding = true }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.library_add))
            }
            if (entries.size > 1) HintText(stringResource(R.string.folder_drag_hint), Modifier.padding(start = 12.dp))
        }

        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.folder_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(24.dp),
            )
        } else {
            ReorderableSongs(vm, library, folder, entries, onDialog, Modifier.weight(1f))
        }
        if (selection.isEmpty()) BottomPlayer(vm)
    }
    if (adding) {
        ActionSheet(
            title = stringResource(R.string.folder_add_to, folder.name),
            actions = listOf(
                SheetAction(Icons.Outlined.LibraryMusic, stringResource(R.string.folder_add_own), hint = stringResource(R.string.folder_add_own_hint)) {
                    onDialog(LibraryDialog.AddSongs(folder))
                },
                SheetAction(Icons.Outlined.Smartphone, stringResource(R.string.folder_add_files), hint = stringResource(R.string.folder_add_files_hint)) {
                    picker.launch(AUDIO_TYPES)
                },
            ),
            onDismiss = { adding = false },
        )
    }
}

/**
 * The songs of the folder; each can be dragged by its handle. While dragging, a local copy of
 * the order changes as the row passes its neighbours; the new order is saved when the finger
 * lifts.
 */
@Composable
private fun ReorderableSongs(
    vm: LibraryViewModel,
    library: Library,
    folder: Folder,
    entries: List<FolderEntry>,
    onDialog: (LibraryDialog) -> Unit,
    modifier: Modifier = Modifier,
) {
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    val listState = rememberListState(vm.placeOf(folder.id))
    val byId = entries.associateBy { it.songId }
    val dragOrder = remember { mutableStateListOf<String>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val ids = if (draggingId != null) dragOrder.toList() else entries.map { it.songId }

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

    LazyColumn(state = listState, modifier = modifier, contentPadding = PaddingValues(bottom = 12.dp)) {
        itemsIndexed(ids, key = { _, id -> id }) { index, id ->
            val entry = byId[id] ?: return@itemsIndexed
            val dragging = id == draggingId
            SongRow(
                vm = vm,
                library = library,
                song = entry.group,
                number = index + 1,
                player = player,
                selection = selection,
                free = !takeState.isRecording,
                onMenu = { onDialog(LibraryDialog.OfSong(it, SongDialog.Menu, folder)) },
                handle = {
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
                },
                modifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                    // Over the rows it passes, which must not show through it.
                    .then(if (dragging) Modifier.shadow(8.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier.animateItem()),
            )
        }
    }
}

/**
 * Choose songs of the library to add to a folder (search + check boxes), one row per song as in
 * the list of songs: a folder holds all the versions of a song together.
 */
@Composable
internal fun SongPickerDialog(
    vm: LibraryViewModel,
    library: Library,
    folder: Folder,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf<Map<String, SongGroup>>(emptyMap()) }
    val inFolder = remember(library, folder) { library.entriesOf(folder).mapTo(HashSet()) { it.group.key } }
    val shown = remember(library, query) { vm.songsByTitle(library, query) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_add_to, folder.name)) },
        text = {
            Column {
                if (library.songs.isEmpty()) {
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
                        items(shown, key = { it.key }) { song ->
                            val present = song.key in inFolder
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !present) { checked = if (song.key in checked) checked - song.key else checked + (song.key to song) },
                            ) {
                                Checkbox(checked = present || song.key in checked, onCheckedChange = null, enabled = !present, modifier = Modifier.padding(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val newest = song.versions.first()
                                    val sub = if (present) {
                                        stringResource(R.string.folder_already_in)
                                    } else {
                                        val which = if (song.versions.size > 1) {
                                            pluralStringResource(R.plurals.library_versions, song.versions.size, song.versions.size)
                                        } else {
                                            newest.date.takeIf { it > 0 }?.let(::formatDay)
                                        }
                                        listOfNotNull(song.versions.firstNotNullOfOrNull { it.artist.ifBlank { null } }, which).joinToString(" · ")
                                    }
                                    if (sub.isNotBlank()) HintText(sub)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                // The newest version takes the song's place; the others come with it.
                onClick = { onConfirm(checked.values.map { it.versions.first().id }) },
                enabled = checked.isNotEmpty(),
            ) {
                Text(if (checked.isEmpty()) stringResource(R.string.library_add) else stringResource(R.string.library_add_count, checked.size))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
