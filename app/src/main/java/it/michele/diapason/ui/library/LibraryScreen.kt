package it.michele.diapason.ui.library

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.CallSplit
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.automirrored.outlined.Send
import it.michele.diapason.library.day
import it.michele.diapason.library.Library
import it.michele.diapason.ui.components.shareAudioFiles
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Folder
import it.michele.diapason.library.IncomingAudio
import it.michele.diapason.library.IncomingDocuments
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongRequests
import it.michele.diapason.library.versionIndex
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.DetailsDialog
import it.michele.diapason.ui.components.MultiChoiceDialog
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.components.formatDay
import it.michele.diapason.ui.components.formatTime
import it.michele.diapason.ui.theme.Palette
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** File types offered by the picker: anything audio, plus videos (their soundtrack is used). */
internal val AUDIO_TYPES = arrayOf("audio/*", "video/*", "application/ogg", "application/octet-stream", "application/zip")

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

    // A song asked for by another tab.
    val request by SongRequests.request.collectAsStateWithLifecycle()
    LaunchedEffect(request, library) {
        val asked = request ?: return@LaunchedEffect
        val song = library.song(asked.songId) ?: return@LaunchedEffect
        if (asked.takeId != null) vm.openTakeOf(song, asked.takeId) else vm.openSong(song)
        SongRequests.done()
    }

    // A package from a friend: say what it holds and ask before adding it.
    val packages by vm.incomingPackages.collectAsStateWithLifecycle()
    packages.firstOrNull()?.let { pack ->
        IncomingPackageDialog(pack, onAdd = { vm.acceptPackage(pack) }, onDismiss = { vm.dismissPackage(pack) })
    }

    // PDFs shared from other apps: ask which song they belong to.
    val incomingDocuments by IncomingDocuments.uris.collectAsStateWithLifecycle()
    incomingDocuments.firstOrNull()?.let { uri ->
        AttachDocumentDialog(
            uri = uri,
            songs = library.songs,
            onPick = { song ->
                vm.attachDocument(song, uri)
                IncomingDocuments.done()
            },
            onDismiss = IncomingDocuments::done,
        )
    }

    val openSong = library.song(openSongId)
    val openFolder = library.folders.firstOrNull { it.id == folderId }
    val openDocumentId by vm.openDocumentId.collectAsStateWithLifecycle()
    val openDocument = openSong?.let { library.documentsFor(it) }?.firstOrNull { it.id == openDocumentId }
    // What a song's page was showing, to find it the same after reading its lyrics.
    val songPages = rememberSaveableStateHolder()
    val notice: @Composable () -> Unit = { message?.let { MessageBar(vm, it) { d -> dialog = d } } }
    Box(Modifier.fillMaxSize()) {
        when {
            openSong != null && openDocument != null -> DocumentViewer(
                document = openDocument,
                file = vm.repository.documentFile(openDocument),
                onBack = { vm.openDocument(null) },
                onScrollSpeed = { vm.setScrollSpeed(openDocument, it) },
                onZoom = { zoom, left -> vm.setZoom(openDocument, zoom, left) },
                transport = { ReaderTransport(vm) },
            )
            openSong != null -> {
                val back = {
                    songPages.removeState(openSong.id)
                    vm.closeSong()
                }
                BackHandler(onBack = back)
                songPages.SaveableStateProvider(openSong.id) {
                    SongScreen(vm, openSong, onBack = back, onFolders = { dialog = LibraryDialog.SongFolders(openSong) }, notice = notice)
                }
            }
            openFolder != null -> {
                BackHandler { vm.openFolder(null) }
                FolderPage(vm, openFolder) { dialog = it }
            }
            else -> LibraryHome(vm, onOpenSettings) { dialog = it }
        }
        // On a song's page it goes above the player, not over it.
        if (openSong == null || openDocument != null) Box(Modifier.align(Alignment.BottomCenter)) { notice() }
    }
    LibraryDialogs(vm, dialog) { dialog = it }
}

/** Something that was just done, for a few seconds, with what can be done about it. */
@Composable
private fun MessageBar(vm: LibraryViewModel, message: LibraryMessage, onDialog: (LibraryDialog) -> Unit) {
    LaunchedEffect(message) {
        delay(if (message.putInFolder.isNotEmpty() || message.undo != null) 6_000 else 3_500)
        vm.consumeMessage()
    }
    Snackbar(
        modifier = Modifier.padding(16.dp),
        action = when {
            message.putInFolder.isNotEmpty() -> {
                {
                    TextButton(onClick = {
                        onDialog(LibraryDialog.PutInFolders(message.putInFolder))
                        vm.consumeMessage()
                    }) { Text(stringResource(R.string.library_put_in_folder)) }
                }
            }
            message.undo != null -> {
                {
                    TextButton(onClick = {
                        message.undo.invoke()
                        vm.consumeMessage()
                    }) { Text(stringResource(R.string.library_undo)) }
                }
            }
            else -> null
        },
    ) { Text(message.text) }
}

/** Under the lyrics: the player, and the recording if one is going on. */
@Composable
private fun ReaderTransport(vm: LibraryViewModel) {
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    Column {
        if (takeState.isRecording) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
                RecordingLine(vm, takeState, Modifier.padding(start = 16.dp, end = 8.dp))
            }
        }
        // While a take is sung over the song, the song must go straight on.
        if (!(takeState.isRecording && takeState.recordingWithBase)) SongMiniTransport(vm.engine)
    }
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
            val context = LocalContext.current
            val sending by vm.preparingAudio.collectAsStateWithLifecycle()
            val title = sendTitle(selection.mapNotNull { library.song(it) })
            SelectionBar(
                count = selection.size,
                onClose = vm::clearSelection,
                onSend = {
                    vm.prepareSongsToSend(selection.mapNotNull { library.song(it) }) { files ->
                        context.shareAudioFiles(files, title)
                        vm.clearSelection()
                    }
                },
                sending = sending,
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
                Text(stringResource(R.string.library_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                FilledTonalButton(onClick = { picker.launch(AUDIO_TYPES) }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.library_add))
                }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.library_settings)) }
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
            ) { Text(stringResource(R.string.library_section_songs, library.songs.size)) }
            SegmentedButton(
                selected = section == LibrarySection.FOLDERS,
                onClick = { vm.setSection(LibrarySection.FOLDERS) },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp)) },
            ) { Text(stringResource(R.string.library_section_folders, library.folders.size)) }
        }

        progress?.let {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(
                    stringResource(R.string.library_importing, it.done + 1, it.total),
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
                onOpen = { library.song(player.songId)?.let(vm::showSong) },
            )
        }
    }
}

@Composable
private fun SelectionBar(count: Int, onClose: () -> Unit, onSend: () -> Unit, sending: Boolean, onFolders: () -> Unit, onDelete: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_selection)) }
            Text(
                pluralStringResource(R.plurals.library_selected_count, count, count),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            SendButton(sending, onSend)
            IconButton(onClick = onFolders) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = stringResource(R.string.library_to_folder)) }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.library_delete)) }
        }
    }
}

@Composable
private fun SongsSection(vm: LibraryViewModel, onAdd: () -> Unit, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val songs by vm.visibleSongs.collectAsStateWithLifecycle()
    val groups by vm.visibleGroups.collectAsStateWithLifecycle()
    val expanded by vm.expanded.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val filters by vm.filters.collectAsStateWithLifecycle()
    val sort by vm.sortOrder.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val justImported by vm.justImported.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    // Songs just imported go to the top, but the list would stay on the song it showed before,
    // with the new ones hidden above it.
    LaunchedEffect(justImported, groups) {
        val id = justImported ?: return@LaunchedEffect
        // The list can be one step behind the import.
        if (groups.none { g -> g.versions.any { it.id == id } }) return@LaunchedEffect
        if (sort != SortOrder.TITLE) listState.scrollToItem(0)
        vm.consumeJustImported()
    }

    Column(Modifier.fillMaxSize()) {
        if (library.songs.isNotEmpty()) {
            OutlinedTextField(
                value = query,
                onValueChange = vm::setQuery,
                placeholder = { Text(stringResource(R.string.library_search_hint)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { vm.setQuery("") }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_search)) }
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
                    FilterChip(selected = f in filters, onClick = { vm.toggleFilter(f) }, label = { Text(stringResource(f.label)) })
                }
            }
        }
        when {
            !loaded -> Unit
            library.songs.isEmpty() -> EmptyLibrary(onAdd)
            songs.isEmpty() -> Text(
                stringResource(R.string.library_no_match),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
            )
            else -> LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                groups.forEach { group ->
                    val single = group.versions.singleOrNull()
                    if (single != null) {
                        item(key = single.id) {
                            SongRow(
                                song = single,
                                isCurrent = player.songId == single.id,
                                isPlaying = player.songId == single.id && player.isPlaying,
                                selected = single.id in selection,
                                selectionMode = selection.isNotEmpty(),
                                onClick = { if (selection.isNotEmpty()) vm.toggleSelection(single) else vm.openSong(single) },
                                onLongClick = { vm.toggleSelection(single) },
                                menu = { SongMenu(single, inFolder = null, vm = vm, onDialog = onDialog) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                        return@forEach
                    }
                    val open = group.key in expanded
                    item(key = "group:" + group.key) {
                        VersionsRow(
                            group = group,
                            expanded = open,
                            isCurrent = group.versions.any { it.id == player.songId },
                            selected = group.versions.all { it.id in selection },
                            selectionMode = selection.isNotEmpty(),
                            onClick = { if (selection.isNotEmpty()) vm.toggleSelection(group.versions) else vm.toggleExpanded(group) },
                            onLongClick = { vm.toggleSelection(group.versions) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                    if (open) {
                        items(group.versions, key = { it.id }) { song ->
                            SongRow(
                                song = song,
                                title = versionLabel(library, song),
                                titleLines = 2,
                                details = versionDetails(library, song, group),
                                isCurrent = player.songId == song.id,
                                isPlaying = player.songId == song.id && player.isPlaying,
                                selected = song.id in selection,
                                selectionMode = selection.isNotEmpty(),
                                onClick = { if (selection.isNotEmpty()) vm.toggleSelection(song) else vm.openSong(song) },
                                onLongClick = { vm.toggleSelection(song) },
                                leading = { Spacer(Modifier.width(28.dp)) },
                                menu = { SongMenu(song, inFolder = null, vm = vm, onDialog = onDialog) },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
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
            label = { Text(stringResource(R.string.library_sort_label, stringResource(sort.label))) },
            trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SortOrder.entries.forEach { order ->
                DropdownMenuItem(
                    text = { Text(stringResource(order.label), fontWeight = if (order == sort) FontWeight.Bold else FontWeight.Normal) },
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
                    Text(stringResource(R.string.library_new_folder), fontWeight = FontWeight.Medium)
                }
            }
        }
        if (library.folders.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.library_folders_intro),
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
                val count = pluralStringResource(R.plurals.library_song_count, songCount, songCount)
                Text(
                    buildString {
                        append(count)
                        if (totalMs > 0) append(" · ${formatTime(totalMs)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.library_folder_options)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.library_rename)) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.library_delete_folder)) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

// --- Rows, menus, small pieces ---

/** "Send" in a selection bar: the share sheet with the audio files; a spinner while they are made ready. */
@Composable
internal fun SendButton(sending: Boolean, onSend: () -> Unit) {
    TextButton(onClick = onSend, enabled = !sending) {
        if (sending) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.share_audio_send))
    }
}

/** Title of the share sheet: the song's name, or "3 audio files". */
@Composable
internal fun sendTitle(songs: List<Song>): String =
    songs.singleOrNull()?.title ?: stringResource(R.string.share_audio_chooser_many, songs.size)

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
    title: String = song.title,
    /** Lines the title may take (2 for "13 Oct 2026 - bridge without solo"). */
    titleLines: Int = 1,
    /** Second line; by default artist, length and date. */
    details: String? = null,
    /** Shown instead of the second line's text (e.g. the choice of version in a folder). */
    subtitle: (@Composable () -> Unit)? = null,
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
                selectionMode && selected -> Icon(Icons.Filled.CheckCircle, contentDescription = stringResource(R.string.library_selected), tint = Palette.Accent)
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
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = titleLines,
                overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val line = details ?: listOfNotNull(
                    song.artist.takeIf { it.isNotBlank() },
                    song.durationMs.takeIf { it > 0 }?.let(::formatTime),
                    song.date.takeIf { it > 0 }?.let(::formatDay),
                ).joinToString(" · ")
                if (subtitle != null) {
                    Box(Modifier.weight(1f, fill = false)) { subtitle() }
                } else if (line.isNotEmpty()) {
                    Text(
                        line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (song.loops.isNotEmpty()) Badge(Icons.Outlined.Repeat, "${song.loops.size}", stringResource(R.string.library_badge_loops))
                if (song.takes.isNotEmpty()) Badge(Icons.Outlined.Mic, "${song.takes.size}", stringResource(R.string.library_badge_takes))
                if (song.stemsFileName != null) Badge(Icons.AutoMirrored.Outlined.CallSplit, null, stringResource(R.string.library_badge_stems))
                if (song.speed != 1.0) Badge(Icons.Outlined.Speed, "${(song.speed * 100).roundToInt()}%", stringResource(R.string.library_badge_speed))
            }
        }
        if (!selectionMode) menu()
    }
}

/** "13 Oct 2026 - bridge": the day of a version, and what tells it apart if its title says it. */
internal fun versionLabel(library: Library, song: Song): String =
    formatDay(song.day) + (library.partOf(song)?.let { " - $it" } ?: "")

/** Second line of a version: its length, and its full title when the label does not say enough. */
internal fun versionDetails(library: Library, song: Song, group: SongGroup): String =
    listOfNotNull(
        song.durationMs.takeIf { it > 0 }?.let(::formatTime),
        song.title.takeIf { library.partOf(song) == null && it != group.title },
    ).joinToString(" · ")

/** A song with several versions: tap to show or hide them. [trailing] sits next to the arrow. */
@Composable
internal fun VersionsRow(
    group: SongGroup,
    expanded: Boolean,
    isCurrent: Boolean,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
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
            if (selectionMode && selected) {
                Icon(Icons.Filled.CheckCircle, contentDescription = stringResource(R.string.library_selected), tint = Palette.Accent)
            } else {
                Icon(Icons.Outlined.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                group.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            val count = pluralStringResource(R.plurals.library_versions, group.versions.size, group.versions.size)
            Text(
                listOf(group.artist, count).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!selectionMode) {
            Icon(
                if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.library_hide_versions else R.string.library_show_versions),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                // Less room around the arrow when a button follows (in a folder).
                modifier = Modifier.padding(if (trailing != null) 4.dp else 12.dp),
            )
            trailing?.invoke()
        }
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
        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.library_options)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.library_edit_title_artist)) }, onClick = { menu = false; onDialog(LibraryDialog.EditSong(song)) })
            DropdownMenuItem(text = { Text(stringResource(R.string.library_folders_menu)) }, onClick = { menu = false; onDialog(LibraryDialog.SongFolders(song)) })
            if (inFolder != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_remove_from, inFolder.name)) },
                    onClick = { menu = false; vm.removeFromFolder(inFolder.id, song) },
                )
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.library_delete)) }, onClick = { menu = false; onDialog(LibraryDialog.DeleteSong(song)) })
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
        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_empty_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        FilledTonalButton(onClick = onAdd) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.library_add_songs))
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
                val semitones = stringResource(R.string.library_mini_semitones, "${if (state.semitones > 0) "+" else ""}${state.semitones}")
                val loop = stringResource(R.string.library_mini_loop)
                Text(
                    buildString {
                        append("${(state.speed * 100).roundToInt()}%")
                        if (state.semitones != 0) append(" · $semitones")
                        if (state.loop != null) append(" · $loop")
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
                    contentDescription = stringResource(if (state.isPlaying) R.string.library_pause else R.string.library_play),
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
            title = stringResource(R.string.library_new_folder),
            label = stringResource(R.string.library_folder_name_hint),
            confirmText = stringResource(R.string.library_create),
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolder(name); close() },
        )
        is LibraryDialog.NewFolderFor -> TextInputDialog(
            title = stringResource(R.string.library_new_folder),
            label = stringResource(R.string.library_name),
            confirmText = stringResource(R.string.library_create),
            onDismiss = close,
            onConfirm = { name, _ -> vm.createFolderWith(name, dialog.songIds); close() },
        )
        is LibraryDialog.RenameFolder -> TextInputDialog(
            title = stringResource(R.string.library_rename_folder),
            label = stringResource(R.string.library_name),
            initial = dialog.folder.name,
            onDismiss = close,
            onConfirm = { name, _ -> vm.renameFolder(dialog.folder.id, name); close() },
        )
        is LibraryDialog.DeleteFolder -> ConfirmDialog(
            title = stringResource(R.string.library_delete_folder_title),
            message = stringResource(R.string.library_delete_folder_msg, dialog.folder.name),
            onDismiss = close,
            onConfirm = { vm.deleteFolder(dialog.folder.id); close() },
        )
        is LibraryDialog.EditSong -> DetailsDialog(
            heading = stringResource(R.string.library_edit_song),
            initialTitle = dialog.song.title,
            initialArtist = dialog.song.artist,
            initialDate = dialog.song.date.takeIf { it > 0 } ?: dialog.song.addedAt,
            suggestions = { vm.titleSuggestions(it, exceptId = dialog.song.id) },
            onDismiss = close,
            onSave = { title, artist, date -> vm.editSongInfo(dialog.song, title.ifBlank { dialog.song.title }, artist, date); close() },
        )
        is LibraryDialog.DeleteSong -> ConfirmDialog(
            title = stringResource(R.string.library_delete_song_title),
            message = stringResource(R.string.library_delete_song_msg, dialog.song.title),
            onDismiss = close,
            onConfirm = { vm.deleteSong(dialog.song); close() },
        )
        is LibraryDialog.DeleteSelection -> ConfirmDialog(
            title = if (dialog.count == 1) {
                stringResource(R.string.library_delete_song_title)
            } else {
                pluralStringResource(R.plurals.library_delete_songs_title, dialog.count, dialog.count)
            },
            message = stringResource(R.string.library_delete_songs_msg),
            onDismiss = close,
            onConfirm = { vm.deleteSelection(); close() },
        )
        is LibraryDialog.SongFolders -> MultiChoiceDialog(
            title = stringResource(R.string.library_song_folders_title, dialog.song.title),
            items = library.folders,
            label = { it.name },
            // A folder holds a song through any of its versions.
            initiallyChecked = library.folders.filter { library.versionIndex(it, dialog.song) >= 0 }.toSet(),
            emptyText = stringResource(R.string.library_no_folders),
            extraAction = stringResource(R.string.library_new_folder_plus) to { setDialog(LibraryDialog.NewFolderFor(listOf(dialog.song.id))) },
            onDismiss = close,
            onConfirm = { chosen -> vm.setSongFolders(dialog.song, chosen.map { it.id }.toSet()); close() },
        )
        is LibraryDialog.PutInFolders -> MultiChoiceDialog(
            title = if (dialog.songIds.size == 1) {
                stringResource(R.string.library_put_in_folder)
            } else {
                pluralStringResource(R.plurals.library_put_songs_in_folder, dialog.songIds.size, dialog.songIds.size)
            },
            items = library.folders,
            label = { it.name },
            initiallyChecked = emptySet(),
            emptyText = stringResource(R.string.library_no_folders),
            extraAction = stringResource(R.string.library_new_folder_plus) to { setDialog(LibraryDialog.NewFolderFor(dialog.songIds)) },
            onDismiss = close,
            onConfirm = { chosen -> vm.addToFolders(dialog.songIds, chosen.map { it.id }.toSet()); close() },
        )
        is LibraryDialog.AddSongs -> SongPickerDialog(
            library = library,
            folder = dialog.folder,
            onDismiss = close,
            onConfirm = { ids -> vm.addToFolders(ids, setOf(dialog.folder.id)); close() },
        )
    }
}

/** Asks which song a PDF opened from another app belongs to. */
@Composable
private fun AttachDocumentDialog(uri: Uri, songs: List<Song>, onPick: (Song) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val name = remember(uri) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
    }
    var query by remember { mutableStateOf("") }
    val shown = songs
        .filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) || it.artist.contains(query.trim(), ignoreCase = true) }
        .sortedBy { it.title.lowercase() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.docs_attach_title, name)) },
        text = {
            if (songs.isEmpty()) {
                Text(stringResource(R.string.docs_attach_none))
            } else {
                Column {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(shown, key = { it.id }) { song ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(song) }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                            ) {
                                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (song.artist.isNotBlank()) {
                                    Text(song.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
