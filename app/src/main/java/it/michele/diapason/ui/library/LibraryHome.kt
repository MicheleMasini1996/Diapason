package it.michele.diapason.ui.library

import android.icu.text.ListFormatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.player.PlayerUiState
import it.michele.diapason.library.Folder
import it.michele.diapason.ui.components.formatLength
import it.michele.diapason.ui.components.isPhoneSideways
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.voice.RecordingsSelectionBar
import it.michele.diapason.ui.voice.RecordingsViewModel
import kotlin.math.roundToInt

/** File types offered by the picker: anything audio, plus videos (their soundtrack is used). */
internal val AUDIO_TYPES = arrayOf("audio/*", "video/*", "application/ogg", "application/octet-stream", "application/zip")

/** The first page of the library: its lists, one at a time, and one search that looks in all of them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryHome(vm: LibraryViewModel, recordings: RecordingsViewModel, onOpenSettings: () -> Unit, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val section by vm.section.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val progress by vm.importProgress.collectAsStateWithLifecycle()
    val songs by vm.songList.collectAsStateWithLifecycle()
    val entries by recordings.entries.collectAsStateWithLifecycle()
    val recordingsSelected by recordings.selection.collectAsStateWithLifecycle()
    val folders = library.folders.filter { it.name.contains(vm.query.trim(), ignoreCase = true) }
    val sung = remember(entries, vm.query) { entries?.filter { it.answers(vm.query.trim()) } }
    val selectingRecordings = section == LibrarySection.RECORDINGS && recordingsSelected.isNotEmpty()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.import(it) }

    BackHandler(enabled = vm.query.isNotEmpty()) { vm.query = "" }
    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }
    BackHandler(enabled = selectingRecordings) { recordings.clearSelection() }

    val search: @Composable (Modifier) -> Unit = { modifier -> SearchBox(vm.query, onText = { vm.query = it }, modifier) }
    val sections: @Composable (Modifier) -> Unit = { modifier ->
        SectionSwitch(
            section = section,
            count = {
                when (it) {
                    LibrarySection.SONGS -> songs?.groups?.size
                    LibrarySection.FOLDERS -> folders.size
                    LibrarySection.RECORDINGS -> sung?.size
                }
            },
            onSection = {
                recordings.clearSelection()
                vm.setSection(it)
            },
            modifier = modifier,
        )
    }
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        when (section) {
            LibrarySection.SONGS -> songs?.takeIf { library.songs.isNotEmpty() }?.let { list ->
                SummaryLine(summaryOf(list), Icons.Outlined.Tune, stringResource(R.string.library_sort_and_filter), modifier) { onDialog(LibraryDialog.SortAndFilter) }
            }
            LibrarySection.FOLDERS -> SummaryLine(
                pluralStringResource(R.plurals.package_folders, folders.size, folders.size),
                Icons.Filled.Add, stringResource(R.string.library_new_folder), modifier,
            ) { onDialog(LibraryDialog.NewFolder) }
            LibrarySection.RECORDINGS -> sung?.let {
                SummaryLine(
                    pluralStringResource(R.plurals.recordings_count, it.size, it.size),
                    Icons.Outlined.Mic, stringResource(R.string.voice_rec_start), modifier, onAction = recordings::openRecorder,
                )
            }
        }
    }

    // The keyboard takes room from the list, which can then be scrolled to its end.
    Column(Modifier.fillMaxSize().imePadding()) {
        // Low and wide, with the phone on its side: two lines instead of four, to leave room for the list.
        val sideways = isPhoneSideways()
        if (selection.isNotEmpty()) {
            val chosen = library.songs.filter { it.id in selection }
            SelectionBar(
                count = library.groupsOf(chosen).size,
                onClose = vm::clearSelection,
                onAll = { songs?.let { vm.selectAll(it.groups) } },
                onSend = { onDialog(LibraryDialog.Send(chosen)) },
                onFolders = { onDialog(LibraryDialog.PutInFolders(chosen.map { it.id })) },
                onDelete = { onDialog(LibraryDialog.Delete(chosen)) },
            )
        } else if (selectingRecordings) {
            RecordingsSelectionBar(recordings, entries.orEmpty(), shown = sung.orEmpty())
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = BAR_HEIGHT)
                    .padding(start = 20.dp, end = 8.dp),
            ) {
                Text(stringResource(R.string.library_title), style = MaterialTheme.typography.titleLarge, modifier = if (sideways) Modifier else Modifier.weight(1f))
                if (sideways) search(Modifier.weight(1f).padding(horizontal = 16.dp))
                FilledTonalButton(onClick = { picker.launch(AUDIO_TYPES) }) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.library_add))
                }
                IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.library_settings)) }
            }
        }
        if (sideways) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                sections(Modifier.weight(1f).padding(start = 16.dp))
                summary(Modifier.weight(1f))
            }
        } else {
            search(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp))
            sections(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp))
            summary(Modifier.fillMaxWidth())
        }

        progress?.let {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                HintText(stringResource(R.string.library_importing, it.done + 1, it.total))
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { (it.done + 0.5f) / it.total }, modifier = Modifier.fillMaxWidth())
            }
        }

        Box(Modifier.weight(1f)) {
            when (section) {
                LibrarySection.SONGS -> SongsSection(vm, songs, onAdd = { picker.launch(AUDIO_TYPES) }, onDialog = onDialog)
                LibrarySection.FOLDERS -> FoldersSection(vm, folders, onDialog)
                LibrarySection.RECORDINGS -> RecordingsSection(vm, recordings, sung, empty = entries?.isEmpty() == true, onDialog)
            }
        }
        if (selection.isEmpty() && !selectingRecordings && !WindowInsets.isImeVisible) BottomPlayer(vm)
    }
}

/** The height of the bar at the top, the same while songs are selected: the lists do not move. */
private val BAR_HEIGHT = 60.dp

/** While some rows are selected, in place of the title: how many, and what can be done with all of them. */
@Composable
internal fun SelectionBar(
    count: Int,
    onClose: () -> Unit,
    onAll: () -> Unit,
    onSend: () -> Unit,
    onFolders: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    /** The files to send are being made. */
    sending: Boolean = false,
) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = BAR_HEIGHT)
                .padding(horizontal = 4.dp),
        ) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_selection)) }
            Text(
                pluralStringResource(R.plurals.library_selected_count, count, count),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onAll) { Text(stringResource(R.string.library_select_all), color = MaterialTheme.colorScheme.onPrimaryContainer) }
            IconButton(onClick = onSend, enabled = !sending) {
                if (sending) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = stringResource(R.string.share_audio_send))
                }
            }
            if (onFolders != null) {
                IconButton(onClick = onFolders) { Icon(Icons.Outlined.CreateNewFolder, contentDescription = stringResource(R.string.library_put_in_folder)) }
            }
            if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.common_delete)) }
        }
    }
}

@Composable
private fun SearchBox(text: String, onText: (String) -> Unit, modifier: Modifier = Modifier) {
    val hint = stringResource(R.string.library_search_hint)
    val focus = LocalFocusManager.current
    val style = MaterialTheme.typography.bodyLarge
    BasicTextField(
        value = text,
        onValueChange = onText,
        singleLine = true,
        textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        // The list already follows what is typed: this only takes the keyboard away.
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        modifier = modifier.semantics { contentDescription = hint },
        decorationBox = { field ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurfaceVariant, shape = RoundedCornerShape(24.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 48.dp).padding(start = 16.dp)) {
                    Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                    Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        if (text.isEmpty()) Text(hint, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                    if (text.isNotEmpty()) IconButton(onClick = { onText("") }) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.library_clear_search)) }
                }
            }
        },
    )
}

/** Which list is in view. The numbers follow the search: they say where something was found. */
@Composable
private fun SectionSwitch(section: LibrarySection, count: (LibrarySection) -> Int?, onSection: (LibrarySection) -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(14.dp), modifier = modifier) {
        Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            LibrarySection.entries.forEach { s ->
                val label = stringResource(s.label)
                ChoiceButton(
                    text = listOfNotNull(label, count(s)).joinToString(" "),
                    selected = s == section,
                    onClick = { onSection(s) },
                    color = Color.Transparent,
                    strong = true,
                    role = Role.Tab,
                    // As wide as its words need, with room for the number and the margins.
                    modifier = Modifier.weight(label.length + 7f),
                )
            }
        }
    }
}

/** Above a list: what is in it, in words, and what can be done with all of it. */
@Composable
private fun SummaryLine(text: String, icon: ImageVector, action: String, modifier: Modifier = Modifier, onAction: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.heightIn(min = 48.dp).padding(start = 20.dp, end = 6.dp)) {
        HintText(text, Modifier.weight(1f))
        TextButton(onClick = onAction) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(action)
        }
    }
}

/** "3 songs with loops, most recent first". */
@Composable
private fun summaryOf(list: SongList): String {
    val locale = LocalConfiguration.current.locales[0]
    // The words of the "Sort and filter" sheet, inside a sentence.
    fun inside(label: String) = label.replaceFirstChar { it.lowercase(locale) }
    val count = pluralStringResource(R.plurals.library_song_count, list.groups.size, list.groups.size)
    val filters = SongFilter.entries.filter { it in list.filters }.map { inside(stringResource(it.label)) }
    val songs = if (filters.isEmpty()) count else count + " " + ListFormatter.getInstance(locale).format(filters)
    // One song has no order.
    return if (list.groups.size < 2) songs else songs + ", " + inside(stringResource(list.sort.label))
}

@Composable
private fun SongsSection(vm: LibraryViewModel, songs: SongList?, onAdd: () -> Unit, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    val justImported by vm.justImported.collectAsStateWithLifecycle()
    val state = rememberListState(vm.placeOf("songs"))
    KeyboardGoesWithScroll(state)
    StaysAtTop(state, first = songs?.groups?.firstOrNull()?.key)

    // A new search, order or filter is read from its top; the list would stay on the song it
    // showed before, wherever that is now.
    val asked = songs?.let { Triple(it.query, it.filters, it.sort) }
    var answered by remember { mutableStateOf(asked) }
    LaunchedEffect(asked) {
        if (answered != null && asked != answered) state.scrollToItem(0)
        answered = asked
    }
    // In the same way the songs just imported, which go to the top, would be hidden above it.
    LaunchedEffect(justImported, songs) {
        val id = justImported ?: return@LaunchedEffect
        // The list can be one step behind the import.
        if (songs == null || songs.groups.none { g -> g.versions.any { it.id == id } }) return@LaunchedEffect
        if (songs.sort != SortOrder.TITLE) state.scrollToItem(0)
        vm.consumeJustImported()
    }

    when {
        !loaded || songs == null -> Unit
        library.songs.isEmpty() -> EmptyLibrary(onAdd)
        songs.groups.isEmpty() -> Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(24.dp)) {
            Text(stringResource(R.string.library_no_match), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            TextButton(onClick = vm::showAllSongs) { Text(stringResource(R.string.library_show_all)) }
        }
        else -> LazyColumn(state = state, contentPadding = PaddingValues(bottom = 12.dp)) {
            items(songs.groups, key = { it.key }) { song ->
                SongRow(
                    vm = vm,
                    library = library,
                    song = song,
                    player = player,
                    selection = selection,
                    free = !takeState.isRecording,
                    onMenu = { onDialog(LibraryDialog.OfSong(it, SongDialog.Menu)) },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/**
 * A list seen from its top stays there when another row becomes its [first], as the song in the
 * player does: it would keep in view the row that was first, and hide the new one above it.
 */
@Composable
private fun StaysAtTop(state: LazyListState, first: String?) {
    val seen = remember { arrayOf(first) }
    SideEffect {
        if (first != seen[0] && state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0) state.requestScrollToItem(0)
        seen[0] = first
    }
}

/** Moving the list with a finger takes the keyboard away: the user is reading what was found. */
@Composable
internal fun KeyboardGoesWithScroll(state: LazyListState) {
    val focus = LocalFocusManager.current
    val dragged by state.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) focus.clearFocus() }
}

@Composable
private fun FoldersSection(vm: LibraryViewModel, folders: List<Folder>, onDialog: (LibraryDialog) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val state = rememberListState(vm.placeOf("folders"))
    KeyboardGoesWithScroll(state)
    if (folders.isEmpty()) {
        Text(
            stringResource(if (library.folders.isEmpty()) R.string.library_folders_intro else R.string.library_no_folder_match),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        return
    }
    LazyColumn(state = state, contentPadding = PaddingValues(bottom = 12.dp)) {
        items(folders, key = { it.id }) { folder ->
            LibraryRow(
                tile = RowTile(icon = Icons.Outlined.Folder),
                title = folder.name,
                details = folderInfo(remember(library, folder) { library.entriesOf(folder) }, player.songId),
                onClick = { vm.openFolder(folder.id) },
                modifier = Modifier.animateItem(),
            ) {
                MenuButton(folder.name) { onDialog(LibraryDialog.FolderMenu(folder)) }
            }
        }
    }
}

/** "5 songs · 19 min": how long the setlist is, each song in the version a tap opens. */
@Composable
internal fun folderInfo(entries: List<FolderEntry>, playing: String?): String {
    val length = entries.sumOf { it.group.shown(playing).durationMs }
    return listOfNotNull(
        pluralStringResource(R.plurals.library_song_count, entries.size, entries.size),
        length.takeIf { it > 0 }?.let(::formatLength),
    ).joinToString(" · ")
}

@Composable
private fun EmptyLibrary(onAdd: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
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

/** Below the lists: the recording going on, if any, and the song in the player, whose page a tap opens. */
@Composable
internal fun BottomPlayer(vm: LibraryViewModel) {
    val library by vm.library.collectAsStateWithLifecycle()
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    Column {
        if (takeState.isRecording) RecordingBar(vm, takeState)
        if (player.songId != null) {
            MiniPlayer(
                state = player,
                // While a take is sung over the song, the song must go straight on.
                onToggle = vm.engine::togglePlay.takeUnless { takeState.isRecording && takeState.recordingWithBase },
                onOpen = { library.song(player.songId)?.let(vm::showSong) },
            )
        }
    }
}

@Composable
private fun MiniPlayer(state: PlayerUiState, onToggle: (() -> Unit)?, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.heightIn(min = 64.dp).padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                val semitones = stringResource(R.string.library_mini_semitones, "${if (state.semitones > 0) "+" else ""}${state.semitones}")
                val loop = stringResource(R.string.library_mini_loop)
                HintText(
                    listOfNotNull(
                        "${(state.speed * 100).roundToInt()}%",
                        semitones.takeIf { state.semitones != 0 },
                        loop.takeIf { state.loop != null },
                    ).joinToString(" · "),
                )
            }
            if (onToggle != null) {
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
}
