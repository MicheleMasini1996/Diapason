package it.michele.diapason.ui.library

import android.content.res.Configuration
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Song
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.rememberAppSettings

/**
 * The page of one song. Its four parts (listen, voices, record, lyrics) take turns in the middle;
 * the player stays below them, so the song is always in reach.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SongScreen(
    vm: LibraryViewModel,
    song: Song,
    onBack: () -> Unit,
    /** Opens the choice of the song's folders. */
    onFolders: () -> Unit,
    /** A message for the user, shown just above the player. */
    notice: @Composable () -> Unit,
) {
    val player by vm.engine.state.collectAsStateWithLifecycle()
    val takeState by vm.takes.state.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val separation by vm.separation.state.collectAsStateWithLifecycle()
    val tab by vm.songTab.collectAsStateWithLifecycle()
    val settings by rememberAppSettings()
    var dialog by remember { mutableStateOf<SongDialog?>(null) }

    LaunchedEffect(song.id) { vm.engine.open(song) }
    // When the separated file appears (or is deleted), the player switches to it seamlessly.
    LaunchedEffect(song.stemsFileName) { vm.engine.refreshStems(song) }
    // Key, cuts to suggest and scores: worked out in the background when something is missing.
    LaunchedEffect(song) { vm.coach.refresh(song.id) }
    // With the app on screen the processor runs at full speed: the screen stays on while separating.
    if (separation.songId == song.id && separation.step != null) KeepScreenOn(settings.keepScreenOn)
    // Android stops the microphone for apps in the background: end the take cleanly instead.
    // Turning the phone also stops the page, for a moment, but the user is still there.
    val activity = LocalActivity.current
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (takeState.isRecording && activity?.isChangingConfigurations != true) vm.takes.stopRecording()
    }
    // A take just recorded opens by itself, to listen back at once.
    var knownTakes by rememberSaveable { mutableStateOf(song.takes.map { it.id }) }
    LaunchedEffect(song.takes) {
        song.takes.filter { it.id !in knownTakes }.maxByOrNull { it.createdAt }?.let { vm.openTake(it.id) }
        knownTakes = song.takes.map { it.id }
    }

    // Keyed by the file: a cut for good makes a new one.
    val peaks by produceState<FloatArray?>(null, song.id, song.fileName) { value = vm.waveform(song) }
    val duration = player.durationMs.takeIf { it > 0 && player.songId == song.id } ?: song.durationMs
    val versions = remember(library, song) { vm.versionsOf(library, song) }
    // Sung over the song, a take needs it to go straight on: nothing that moves or changes it is open.
    val overBase = takeState.isRecording && takeState.recordingWithBase

    // Asked to the phone, not to the room left on the page: the keyboard must not change it.
    val sideways = LocalConfiguration.current.let { it.orientation == Configuration.ORIENTATION_LANDSCAPE && it.screenHeightDp < 600 }
    // While writing the notes, the keyboard takes the place of the player.
    var writing by remember { mutableStateOf(false) }
    val keyboard = writing && WindowInsets.isImeVisible
    // Only then does the page make room for it: it stays still under a dialog that asks for a name.
    val page = Modifier.fillMaxSize().then(if (writing) Modifier.imePadding() else Modifier)

    val top: @Composable () -> Unit = {
        SongTopBar(
            title = if (versions.size > 1) library.groupTitle(versions) else song.title,
            artist = song.artist,
            menuEnabled = !takeState.isRecording,
            onBack = onBack,
            onEdit = { dialog = SongDialog.EditInfo },
            onMenu = { dialog = SongDialog.Menu },
        )
        if (versions.size > 1) {
            VersionBar(
                label = versionLabel(library, song),
                place = versions.indexOfFirst { it.id == song.id } + 1,
                count = versions.size,
                enabled = !takeState.isRecording,
                onClick = { dialog = SongDialog.Versions },
            )
        }
    }
    val tabs: @Composable () -> Unit = {
        SongTabs(tab, enabled = { !overBase || it == SongTab.RECORD || it == SongTab.TEXT }, onTab = vm::setSongTab)
    }
    val bottom: @Composable () -> Unit = {
        SongPlayer(
            engine = vm.engine,
            song = song,
            state = player,
            peaks = peaks,
            durationMs = duration,
            onSaveLoop = { dialog = SongDialog.SaveLoop(it) },
            enabled = !overBase,
            top = { if (takeState.isRecording && tab != SongTab.RECORD) RecordingLine(vm, takeState) },
        )
    }
    val parts = rememberSaveableStateHolder()
    val content: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier) {
            // Each part keeps its place while another one is in view.
            parts.SaveableStateProvider(tab) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (tab) {
                        SongTab.LISTEN -> ListenTab(vm, song, player, duration) { dialog = it }
                        SongTab.VOICES -> VoicesTab(vm, song, player)
                        SongTab.RECORD -> RecordTab(vm, song, player, takeState) { dialog = it }
                        SongTab.TEXT -> TextTab(vm, song, onTyping = { writing = it })
                    }
                }
            }
            Box(Modifier.align(Alignment.BottomCenter)) { notice() }
        }
    }

    if (sideways) {
        // Too low for one column: the song on the left, the part in view on the right.
        Row(page) {
            if (!keyboard) {
                // The player at the bottom; on a small phone, where all this is too tall, it scrolls.
                Column(
                    Modifier.weight(0.45f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column { top() }
                    bottom()
                }
            }
            Column(Modifier.weight(0.55f).fillMaxHeight()) {
                if (!keyboard) tabs()
                content(Modifier.weight(1f).fillMaxWidth())
            }
        }
    } else {
        Column(page) {
            top()
            tabs()
            content(Modifier.weight(1f).fillMaxWidth())
            if (!keyboard) bottom()
        }
    }

    SongDialogs(vm, song, duration, dialog, onFolders) { dialog = it }
}

@Composable
private fun SongTopBar(title: String, artist: String, menuEnabled: Boolean, onBack: () -> Unit, onEdit: () -> Unit, onMenu: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(4.dp)) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.song_back_to_library)) }
        Column(
            Modifier
                .weight(1f)
                .clickable(onClickLabel = stringResource(R.string.song_edit_info), onClick = onEdit)
                .padding(horizontal = 4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (artist.isNotBlank()) {
                Text(
                    artist,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onMenu, enabled = menuEnabled) { Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.song_options)) }
    }
}

/** Which version of the song is open ("13 Oct 2026 - bridge"), out of how many: a tap shows them all. */
@Composable
private fun VersionBar(label: String, place: Int, count: Int, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .alpha(if (enabled) 1f else 0.38f),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .heightIn(min = 44.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(stringResource(R.string.song_version), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.song_version_place, place, count), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)
                Icon(Icons.Outlined.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 2.dp))
            }
        }
    }
}

@Composable
private fun SongTabs(tab: SongTab, enabled: (SongTab) -> Boolean, onTab: (SongTab) -> Unit) {
    PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = MaterialTheme.colorScheme.background) {
        SongTab.entries.forEach { t ->
            Tab(
                selected = t == tab,
                onClick = { onTab(t) },
                enabled = enabled(t),
                unselectedContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled(t)) 0.8f else 0.3f),
            ) {
                // Narrower edges than the usual tab: "Enregistrer" fits too.
                FittingText(stringResource(t.label), MaterialTheme.typography.titleSmall, Modifier.padding(horizontal = 6.dp, vertical = 14.dp), smallest = 10.sp)
            }
        }
    }
}
