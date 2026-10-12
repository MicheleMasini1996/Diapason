package it.michele.diapason.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Folder
import it.michele.diapason.library.IncomingAudio
import it.michele.diapason.library.Song
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.MultiChoiceDialog
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlin.math.roundToInt

/** File types offered by the picker: anything audio, plus videos (their soundtrack is used). */
private val AUDIO_TYPES = arrayOf("audio/*", "video/*", "application/ogg", "application/octet-stream")

@Composable
fun LibraryScreen(onOpenSettings: () -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val openSongId by vm.openSongId.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()

    // Files shared from other apps are imported as soon as the library is visible.
    val incoming by IncomingAudio.uris.collectAsStateWithLifecycle()
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) vm.import(IncomingAudio.take())
    }

    val openSong = library.song(openSongId)
    if (openSong != null) {
        BackHandler { vm.closeSong() }
        SongScreen(vm = vm, song = openSong, onBack = vm::closeSong)
    } else {
        LibraryList(vm, onOpenSettings)
    }
}

private sealed interface ListDialog {
    data object NewFolder : ListDialog
    data class RenameFolder(val folder: Folder) : ListDialog
    data class DeleteFolder(val folder: Folder) : ListDialog
    data class EditSong(val song: Song) : ListDialog
    data class DeleteSong(val song: Song) : ListDialog
    data class SongFolders(val song: Song) : ListDialog
    data class NewFolderFor(val song: Song) : ListDialog
}

@Composable
private fun LibraryList(vm: LibraryViewModel, onOpenSettings: () -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val songs by vm.visibleSongs.collectAsStateWithLifecycle()
    val folderId by vm.folderId.collectAsStateWithLifecycle()
    val sort by vm.sortOrder.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val progress by vm.importProgress.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()

    var searching by rememberSaveable { mutableStateOf(false) }
    var reordering by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<ListDialog?>(null) }
    val folder = library.folders.firstOrNull { it.id == folderId }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.import(uris)
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader("Libreria", onOpenSettings) {
                IconButton(onClick = {
                    searching = !searching
                    if (!searching) vm.setQuery("")
                }) { Icon(Icons.Outlined.Search, contentDescription = "Cerca") }
            }
            AnimatedVisibility(searching) {
                OutlinedTextField(
                    value = query,
                    onValueChange = vm::setQuery,
                    placeholder = { Text("Cerca titolo, artista o note") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { vm.setQuery(""); searching = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Chiudi ricerca")
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            FolderChips(
                folders = library.folders,
                selected = folderId,
                onSelect = { vm.selectFolder(it); reordering = false },
                onNew = { dialog = ListDialog.NewFolder },
            )

            ListToolbar(
                folder = folder,
                sort = sort,
                count = songs.size,
                reordering = reordering,
                onSort = vm::setSort,
                onToggleReorder = { reordering = !reordering },
                onRenameFolder = { folder?.let { dialog = ListDialog.RenameFolder(it) } },
                onDeleteFolder = { folder?.let { dialog = ListDialog.DeleteFolder(it) } },
            )

            progress?.let {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        "Importo ${it.done + 1} di ${it.total}…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { (it.done + 0.5f) / it.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            when {
                !loaded -> Unit
                songs.isEmpty() -> EmptyState(
                    inFolder = folder != null,
                    searching = query.isNotBlank(),
                    onAdd = { picker.launch(AUDIO_TYPES) },
                )
                else -> LazyColumn(
                    contentPadding = PaddingValues(bottom = if (player.songId != null) 168.dp else 96.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    itemsIndexed(songs, key = { _, s -> s.id }) { index, song ->
                        SongRow(
                            song = song,
                            isCurrent = player.songId == song.id,
                            isPlaying = player.songId == song.id && player.isPlaying,
                            reorder = if (reordering && folder != null) {
                                Pair(
                                    { vm.move(folder.id, song, -1) }.takeIf { index > 0 },
                                    { vm.move(folder.id, song, +1) }.takeIf { index < songs.lastIndex },
                                )
                            } else null,
                            inFolder = folder,
                            onClick = { vm.openSong(song) },
                            onEdit = { dialog = ListDialog.EditSong(song) },
                            onFolders = { dialog = ListDialog.SongFolders(song) },
                            onRemoveFromFolder = { folder?.let { vm.removeFromFolder(it.id, song) } },
                            onDelete = { dialog = ListDialog.DeleteSong(song) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }

        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            horizontalAlignment = Alignment.End,
        ) {
            if (songs.isNotEmpty() || folder != null) {
                ExtendedFloatingActionButton(
                    onClick = { picker.launch(AUDIO_TYPES) },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text("Aggiungi brani") },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.padding(16.dp),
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

        message?.let { text ->
            LaunchedEffect(text) {
                kotlinx.coroutines.delay(3_000)
                vm.consumeMessage()
            }
            Snackbar(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(16.dp),
            ) { Text(text) }
        }
    }

    when (val d = dialog) {
        null -> Unit
        ListDialog.NewFolder -> TextInputDialog(
            title = "Nuova cartella",
            label = "Nome (es. Concerto di maggio)",
            confirmText = "Crea",
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.createFolder(name); dialog = null },
        )
        is ListDialog.NewFolderFor -> TextInputDialog(
            title = "Nuova cartella",
            label = "Nome",
            confirmText = "Crea",
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.createFolder(name, thenAddSong = d.song); dialog = null },
        )
        is ListDialog.RenameFolder -> TextInputDialog(
            title = "Rinomina cartella",
            label = "Nome",
            initial = d.folder.name,
            onDismiss = { dialog = null },
            onConfirm = { name, _ -> vm.renameFolder(d.folder.id, name); dialog = null },
        )
        is ListDialog.DeleteFolder -> ConfirmDialog(
            title = "Eliminare la cartella?",
            message = "I brani restano nella libreria: viene eliminata solo la cartella \"${d.folder.name}\".",
            onDismiss = { dialog = null },
            onConfirm = { vm.deleteFolder(d.folder.id); dialog = null },
        )
        is ListDialog.EditSong -> TextInputDialog(
            title = "Modifica brano",
            label = "Titolo",
            initial = d.song.title,
            secondLabel = "Artista",
            secondInitial = d.song.artist,
            onDismiss = { dialog = null },
            onConfirm = { title, artist -> vm.editSongInfo(d.song, title, artist); dialog = null },
        )
        is ListDialog.DeleteSong -> ConfirmDialog(
            title = "Eliminare il brano?",
            message = "\"${d.song.title}\" verrà tolto dalla libreria insieme a loop, note e registrazioni. Il file originale sul telefono non viene toccato.",
            onDismiss = { dialog = null },
            onConfirm = { vm.deleteSong(d.song); dialog = null },
        )
        is ListDialog.SongFolders -> MultiChoiceDialog(
            title = "Cartelle",
            items = library.folders,
            label = { it.name },
            initiallyChecked = library.folders.filter { d.song.id in it.songIds }.toSet(),
            emptyText = "Non hai ancora cartelle.",
            extraAction = "+ Nuova cartella" to { dialog = ListDialog.NewFolderFor(d.song) },
            onDismiss = { dialog = null },
            onConfirm = { chosen -> vm.setSongFolders(d.song, chosen.map { it.id }.toSet()); dialog = null },
        )
    }
}

@Composable
private fun FolderChips(folders: List<Folder>, selected: String?, onSelect: (String?) -> Unit, onNew: () -> Unit) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text("Tutti i brani") },
                leadingIcon = { Icon(Icons.Outlined.LibraryMusic, null, Modifier.size(18.dp)) },
            )
        }
        items(folders, key = { it.id }) { f ->
            FilterChip(
                selected = selected == f.id,
                onClick = { onSelect(f.id) },
                label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp)) },
            )
        }
        item {
            FilterChip(
                selected = false,
                onClick = onNew,
                label = { Text("Nuova cartella") },
                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(18.dp)) },
            )
        }
    }
}

@Composable
private fun ListToolbar(
    folder: Folder?,
    sort: SortOrder,
    count: Int,
    reordering: Boolean,
    onSort: (SortOrder) -> Unit,
    onToggleReorder: () -> Unit,
    onRenameFolder: () -> Unit,
    onDeleteFolder: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 4.dp),
    ) {
        Text(
            text = when {
                folder != null -> "$count ${if (count == 1) "brano" else "brani"} · ordine della scaletta"
                else -> "$count ${if (count == 1) "brano" else "brani"}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (folder != null) {
            TextButton(onClick = onToggleReorder) { Text(if (reordering) "Fatto" else "Riordina") }
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(
                    if (folder != null) Icons.Outlined.MoreVert else Icons.AutoMirrored.Outlined.Sort,
                    contentDescription = if (folder != null) "Opzioni cartella" else "Ordina",
                )
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (folder != null) {
                    DropdownMenuItem(text = { Text("Rinomina cartella") }, onClick = { menu = false; onRenameFolder() })
                    DropdownMenuItem(text = { Text("Elimina cartella") }, onClick = { menu = false; onDeleteFolder() })
                } else {
                    SortOrder.entries.forEach { order ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    order.label,
                                    fontWeight = if (order == sort) FontWeight.Bold else FontWeight.Normal,
                                    color = if (order == sort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = { menu = false; onSort(order) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SongRow(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    reorder: Pair<(() -> Unit)?, (() -> Unit)?>?,
    inFolder: Folder?,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onFolders: () -> Unit,
    onRemoveFromFolder: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .background(
                    if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    RoundedCornerShape(12.dp),
                ),
        ) {
            if (isCurrent) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            } else {
                Text(
                    song.title.firstOrNull()?.uppercase() ?: "♪",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            val details = buildList {
                if (song.artist.isNotBlank()) add(song.artist)
                if (song.durationMs > 0) add(formatTime(song.durationMs))
                if (song.speed != 1.0) add("${(song.speed * 100).roundToInt()}%")
                if (song.semitones != 0) add("${if (song.semitones > 0) "+" else ""}${song.semitones} st")
                if (song.loops.isNotEmpty()) add("${song.loops.size} loop")
                if (song.takes.isNotEmpty()) add("${song.takes.size} reg.")
            }
            if (details.isNotEmpty()) {
                Text(
                    details.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (reorder != null) {
            IconButton(onClick = { reorder.first?.invoke() }, enabled = reorder.first != null) {
                Icon(Icons.Outlined.ArrowUpward, contentDescription = "Sposta su")
            }
            IconButton(onClick = { reorder.second?.invoke() }, enabled = reorder.second != null) {
                Icon(Icons.Outlined.ArrowDownward, contentDescription = "Sposta giù")
            }
        } else {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Opzioni") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Modifica titolo e artista") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Cartelle…") }, onClick = { menu = false; onFolders() })
                    if (inFolder != null) {
                        DropdownMenuItem(
                            text = { Text("Togli da \"${inFolder.name}\"") },
                            onClick = { menu = false; onRemoveFromFolder() },
                        )
                    }
                    DropdownMenuItem(text = { Text("Elimina") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

@Composable
private fun EmptyState(inFolder: Boolean, searching: Boolean, onAdd: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
    ) {
        Icon(
            Icons.Outlined.LibraryMusic, contentDescription = null,
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            when {
                searching -> "Nessun brano trovato."
                inFolder -> "Questa cartella è vuota."
                else -> "La tua libreria è vuota."
            },
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        if (!searching) {
            Text(
                if (inFolder) {
                    "Aggiungi brani da qui, oppure usa il menu ⋮ di un brano → Cartelle."
                } else {
                    "Aggiungi le registrazioni su cui ti eserciti: mp3, m4a, wav, flac, ogg e quasi ogni altro formato. " +
                        "Puoi anche aprire un file da WhatsApp o dal file manager con \"Apri con Diapason\"."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = onAdd) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Aggiungi brani")
            }
        }
    }
}

@Composable
private fun MiniPlayer(state: PlayerUiState, onToggle: () -> Unit, onOpen: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text(
                    buildString {
                        append("${(state.speed * 100).roundToInt()}%")
                        if (state.semitones != 0) append(" · ${if (state.semitones > 0) "+" else ""}${state.semitones} st")
                        if (state.loop != null) append(" · loop")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onToggle,
                modifier = Modifier
                    .size(48.dp)
                    .background(Palette.Primary, CircleShape),
            ) {
                Icon(
                    if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (state.isPlaying) "Pausa" else "Riproduci",
                    tint = Palette.OnPrimary,
                )
            }
        }
    }
}
