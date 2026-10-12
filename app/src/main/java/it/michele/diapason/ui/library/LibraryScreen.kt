package it.michele.diapason.ui.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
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
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** File types offered by the picker: anything audio, plus videos (their soundtrack is used). */
internal val AUDIO_TYPES = arrayOf("audio/*", "video/*", "application/ogg", "application/octet-stream")

@Composable
fun LibraryScreen(onOpenSettings: () -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val openSongId by vm.openSongId.collectAsStateWithLifecycle()
    val folderId by vm.folderId.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<LibraryDialog?>(null) }

    // Files shared from other apps are imported as soon as the library is visible.
    val incoming by IncomingAudio.uris.collectAsStateWithLifecycle()
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) vm.import(IncomingAudio.take())
    }

    val openSong = library.song(openSongId)
    val openFolder = library.folders.firstOrNull { it.id == folderId }
    Box(Modifier.fillMaxSize()) {
        when {
            openSong != null -> {
                BackHandler { vm.closeSong() }
                SongScreen(vm = vm, song = openSong, onBack = vm::closeSong)
            }
            openFolder != null -> {
                BackHandler { vm.openFolder(null) }
                FolderPage(vm, openFolder) { dialog = it }
            }
            else -> LibraryHome(vm, onOpenSettings) { dialog = it }
        }
        message?.let { m ->
            LaunchedEffect(m) {
                delay(if (m.putInFolder.isNotEmpty() || m.undo != null) 6_000 else 3_500)
                vm.consumeMessage()
            }
            Snackbar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
                action = when {
                    m.putInFolder.isNotEmpty() -> {
                        {
                            TextButton(onClick = {
                                dialog = LibraryDialog.PutInFolders(m.putInFolder)
                                vm.consumeMessage()
                            }) { Text("Metti in cartella") }
                        }
                    }
                    m.undo != null -> {
                        {
                            TextButton(onClick = {
                                m.undo.invoke()
                                vm.consumeMessage()
                            }) { Text("Annulla") }
                        }
                    }
                    else -> null
                },
            ) { Text(m.text) }
        }
    }
    LibraryDialogs(vm, dialog) { dialog = it }
}

// --- Home: songs and folders ---

@Composable
private fun LibraryHome(vm: LibraryViewModel, onOpenSettings: () -> Unit, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val progress by vm.importProgress.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }

    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }

    Column(Modifier.fillMaxSize()) {
        if (selection.isNotEmpty()) {
            SelectionBar(
                count = selection.size,
                onClose = vm::clearSelection,
                onFolders = { onDialog(LibraryDialog.PutInFolders(selection.toList())) },
                onDelete = { onDialog(LibraryDialog.DeleteSelection(selection.size)) },
            )
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
            ) {
                Text("Libreria", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = { picker.launch(AUDIO_TYPES) }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Aggiungi")
                }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Impostazioni") }
            }
        }

        SingleChoiceSegmentedButtonRow(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        ) {
            SegmentedButton(
                selected = section == LibrarySection.SONGS,
                onClick = { vm.setSection(LibrarySection.SONGS) },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = { Icon(Icons.Outlined.LibraryMusic, null, Modifier.size(18.dp)) },
            ) { Text("Brani (${library.songs.size})") }
            SegmentedButton(
                selected = section == LibrarySection.FOLDERS,
                onClick = { vm.setSection(LibrarySection.FOLDERS) },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp)) },
            ) { Text("Cartelle (${library.folders.size})") }
        }

        progress?.let {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    "Importo ${it.done + 1} di ${it.total}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { (it.done + 0.5f) / it.total }, modifier = Modifier.fillMaxWidth())
            }
        }

        Box(Modifier.weight(1f)) {
            when (section) {
                LibrarySection.SONGS -> SongsSection(vm, onAdd = { picker.launch(AUDIO_TYPES) }, onDialog = onDialog)
                LibrarySection.FOLDERS -> FoldersSection(vm, onDialog)
            }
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

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onFolders: () -> Unit, onDelete: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = "Annulla selezione") }
            Text(
                if (count == 1) "1 selezionato" else "$count selezionati",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onFolders) {
                Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("In cartella")
            }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = "Elimina") }
        }
    }
}

@Composable
private fun SongsSection(vm: LibraryViewModel, onAdd: () -> Unit, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val songs by vm.visibleSongs.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val filters by vm.filters.collectAsStateWithLifecycle()
    val sort by vm.sortOrder.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        if (library.songs.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                placeholder = { Text("Cerca titolo, artista o note") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = "Cancella ricerca") }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                item { SortChip(sort, vm::setSort) }
                items(SongFilter.entries) { f ->
                    FilterChip(selected = f in filters, onClick = { vm.toggleFilter(f) }, label = { Text(f.label) })
                }
            }
        }
        when {
            !loaded -> Unit
            library.songs.isEmpty() -> EmptyLibrary(onAdd)
            songs.isEmpty() -> Text(
                "Nessun brano corrisponde alla ricerca o ai filtri.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
            )
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(songs, key = { it.id }) { song ->
                    SongRow(
                        song = song,
                        isCurrent = player.songId == song.id,
                        isPlaying = player.songId == song.id && player.isPlaying,
                        selected = song.id in selection,
                        selectionMode = selection.isNotEmpty(),
                        onClick = { if (selection.isNotEmpty()) vm.toggleSelection(song) else vm.openSong(song) },
                        onLongClick = { vm.toggleSelection(song) },
                        menu = { SongMenu(song, inFolder = null, vm = vm, onDialog = onDialog) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }
    }
}

@Composable
private fun SortChip(sort: SortOrder, onSort: (SortOrder) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = false,
            onClick = { open = true },
            label = { Text("Ordina: ${sort.label}") },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = { Text(order.label, fontWeight = if (order == sort) FontWeight.Bold else FontWeight.Normal) },
                    onClick = {
                        open = false
                        onSort(order)
                    },
                )
            }
        }
    }
}

@Composable
private fun FoldersSection(vm: LibraryViewModel, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Surface(
                onClick = { onDialog(LibraryDialog.NewFolder) },
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(16.dp)) {
                    Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, tint = Palette.Accent)
                    Spacer(Modifier.width(12.dp))
                    Text("Nuova cartella", fontWeight = FontWeight.Medium)
                }
            }
        }
        if (library.folders.isEmpty()) {
            item {
                Text(
                    "Le cartelle raggruppano i brani, per esempio \"Concerto di maggio\" o \"Lezioni di canto\". " +
                        "L'ordine dei brani dentro una cartella è la tua scaletta.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
        items(library.folders, key = { it.id }) { folder ->
            val songs = folder.songIds.mapNotNull { library.song(it) }
            FolderCard(
                folder = folder,
                songCount = songs.size,
                totalMs = songs.sumOf { it.durationMs },
                onOpen = { vm.openFolder(folder.id) },
                onRename = { onDialog(LibraryDialog.RenameFolder(folder)) },
                onDelete = { onDialog(LibraryDialog.DeleteFolder(folder)) },
            )
        }
    }
}

@Composable
private fun FolderCard(folder: Folder, songCount: Int, totalMs: Long, onOpen: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        onClick = onOpen,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    buildString {
                        append(if (songCount == 1) "1 brano" else "$songCount brani")
                        if (totalMs > 0) append(" · ${formatTime(totalMs)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Opzioni cartella") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rinomina") }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Elimina cartella") }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

// --- Rows, menus, small pieces ---

/** One song: what it is, and at a glance what it contains (loops, recordings, separation, speed). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongRow(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    menu: @Composable () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    ) {
        leading?.invoke()
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(44.dp)
                .background(
                    if (isCurrent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    RoundedCornerShape(12.dp),
                ),
        ) {
            when {
                selectionMode && selected -> Icon(Icons.Filled.CheckCircle, contentDescription = "Selezionato", tint = Palette.Accent)
                isCurrent -> Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                else -> Text(
                    song.title.firstOrNull()?.uppercase() ?: "♪",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val details = listOfNotNull(song.artist.takeIf { it.isNotBlank() }, song.durationMs.takeIf { it > 0 }?.let(::formatTime))
                if (details.isNotEmpty()) {
                    Text(
                        details.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (song.loops.isNotEmpty()) Badge(Icons.Outlined.Repeat, "${song.loops.size}", "loop salvati")
                if (song.takes.isNotEmpty()) Badge(Icons.Outlined.Mic, "${song.takes.size}", "registrazioni")
                if (song.stemsFileName != null) Badge(Icons.AutoMirrored.Outlined.CallSplit, null, "voce separata")
                if (song.speed != 1.0) Badge(Icons.Outlined.Speed, "${(song.speed * 100).roundToInt()}%", "velocità")
            }
        }
        if (!selectionMode) menu()
    }
}

@Composable
private fun Badge(icon: ImageVector, text: String?, description: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        if (text != null) {
            Spacer(Modifier.width(2.dp))
            Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SongMenu(song: Song, inFolder: Folder?, vm: LibraryViewModel, onDialog: (LibraryDialog) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = "Opzioni") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Modifica titolo e artista") }, onClick = { menu = false; onDialog(LibraryDialog.EditSong(song)) })
            DropdownMenuItem(text = { Text("Cartelle…") }, onClick = { menu = false; onDialog(LibraryDialog.SongFolders(song)) })
            if (inFolder != null) {
                DropdownMenuItem(
                    text = { Text("Togli da \"${inFolder.name}\"") },
                    onClick = { menu = false; vm.removeFromFolder(inFolder.id, song) },
                )
            }
            DropdownMenuItem(text = { Text("Elimina") }, onClick = { menu = false; onDialog(LibraryDialog.DeleteSong(song)) })
        }
    }
}

@Composable
private fun EmptyLibrary(onAdd: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
    ) {
        Icon(Icons.Outlined.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text("La tua libreria è vuota.", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            "Aggiungi le registrazioni su cui ti eserciti: mp3, m4a, wav, flac, ogg, opus e l'audio dei video. " +
                "Puoi anche aprire un file da WhatsApp o dal file manager con \"Apri con Diapason\".",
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

@Composable
internal fun MiniPlayer(state: PlayerUiState, onToggle: () -> Unit, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = Modifier.fillMaxWidth(),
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

// --- Dialogs ---

internal sealed interface LibraryDialog {
    data object NewFolder : LibraryDialog
    data class RenameFolder(val folder: Folder) : LibraryDialog
    data class DeleteFolder(val folder: Folder) : LibraryDialog
    data class EditSong(val song: Song) : LibraryDialog
    data class DeleteSong(val song: Song) : LibraryDialog
    data class SongFolders(val song: Song) : LibraryDialog
    data class NewFolderFor(val songIds: List<String>) : LibraryDialog
    data class PutInFolders(val songIds: List<String>) : LibraryDialog
    data class DeleteSelection(val count: Int) : LibraryDialog
    data class AddSongs(val folder: Folder) : LibraryDialog
}

@Composable
private fun LibraryDialogs(vm: LibraryViewModel, dialog: LibraryDialog?, setDialog: (LibraryDialog?) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val close = { setDialog(null) }
    when (dialog) {
        null -> Unit
        LibraryDialog.NewFolder -> TextInputDialog(
            title = "Nuova cartella",
            label = "Nome (es. Concerto di maggio)",
            confirmText = "Crea",
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolder(name); close() },
        )
        is LibraryDialog.NewFolderFor -> TextInputDialog(
            title = "Nuova cartella",
            label = "Nome",
            confirmText = "Crea",
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolderWith(name, dialog.songIds); close() },
        )
        is LibraryDialog.RenameFolder -> TextInputDialog(
            title = "Rinomina cartella",
            label = "Nome",
            initial = dialog.folder.name,
            onDismiss = close,
            onConfirm = { name, _ -> vm.renameFolder(dialog.folder.id, name); close() },
        )
        is LibraryDialog.DeleteFolder -> ConfirmDialog(
            title = "Eliminare la cartella?",
            message = "I brani restano nella libreria: viene eliminata solo la cartella \"${dialog.folder.name}\".",
            onDismiss = close,
            onConfirm = { vm.deleteFolder(dialog.folder.id); close() },
        )
        is LibraryDialog.EditSong -> TextInputDialog(
            title = "Modifica brano",
            label = "Titolo",
            initial = dialog.song.title,
            secondLabel = "Artista",
            secondInitial = dialog.song.artist,
            onDismiss = close,
            onConfirm = { title, artist -> vm.editSongInfo(dialog.song, title, artist); close() },
        )
        is LibraryDialog.DeleteSong -> ConfirmDialog(
            title = "Eliminare il brano?",
            message = "\"${dialog.song.title}\" verrà tolto dalla libreria insieme a loop, note e registrazioni. Il file originale sul telefono non viene toccato.",
            onDismiss = close,
            onConfirm = { vm.deleteSong(dialog.song); close() },
        )
        is LibraryDialog.DeleteSelection -> ConfirmDialog(
            title = if (dialog.count == 1) "Eliminare il brano?" else "Eliminare ${dialog.count} brani?",
            message = "Verranno tolti dalla libreria insieme a loop, note e registrazioni. I file originali sul telefono non vengono toccati.",
            onDismiss = close,
            onConfirm = { vm.deleteSelection(); close() },
        )
        is LibraryDialog.SongFolders -> MultiChoiceDialog(
            title = "Cartelle di \"${dialog.song.title}\"",
            items = library.folders,
            label = { it.name },
            initiallyChecked = library.folders.filter { dialog.song.id in it.songIds }.toSet(),
            emptyText = "Non hai ancora cartelle.",
            extraAction = "+ Nuova cartella" to { setDialog(LibraryDialog.NewFolderFor(listOf(dialog.song.id))) },
            onDismiss = close,
            onConfirm = { chosen -> vm.setSongFolders(dialog.song, chosen.map { it.id }.toSet()); close() },
        )
        is LibraryDialog.PutInFolders -> MultiChoiceDialog(
            title = if (dialog.songIds.size == 1) "Metti in cartella" else "Metti ${dialog.songIds.size} brani in cartella",
            items = library.folders,
            label = { it.name },
            initiallyChecked = emptySet(),
            emptyText = "Non hai ancora cartelle.",
            extraAction = "+ Nuova cartella" to { setDialog(LibraryDialog.NewFolderFor(dialog.songIds)) },
            onDismiss = close,
            onConfirm = { chosen -> vm.addToFolders(dialog.songIds, chosen.map { it.id }.toSet()); close() },
        )
        is LibraryDialog.AddSongs -> SongPickerDialog(
            songs = library.songs,
            alreadyIn = dialog.folder.songIds.toSet(),
            folderName = dialog.folder.name,
            onDismiss = close,
            onConfirm = { ids -> vm.addToFolders(ids, setOf(dialog.folder.id)); close() },
        )
    }
}
