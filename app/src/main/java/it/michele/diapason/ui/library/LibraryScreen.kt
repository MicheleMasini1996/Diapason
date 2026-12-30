package it.michele.diapason.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.recorder.TakeState
import it.michele.diapason.library.IncomingAudio
import it.michele.diapason.library.IncomingDocuments
import it.michele.diapason.library.SongRequests
import it.michele.diapason.ui.voice.RecordingPlayerPage
import it.michele.diapason.ui.voice.RecordingsViewModel
import kotlinx.coroutines.delay

/** The library: its lists, the page of a folder and the page of a song, one over the other. */
@Composable
fun LibraryScreen(onOpenSettings: () -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val recordings: RecordingsViewModel = viewModel()
    val openSongId by vm.openSongId.collectAsStateWithLifecycle()
    val folderId by vm.folderId.collectAsStateWithLifecycle()
    val library by vm.library.collectAsStateWithLifecycle()
    val openRecordingId by vm.openRecordingId.collectAsStateWithLifecycle()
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
    val openRecording = library.recordings.firstOrNull { it.id == openRecordingId }
    val openFolder = library.folders.firstOrNull { it.id == folderId }
    val openDocumentId by vm.openDocumentId.collectAsStateWithLifecycle()
    val openDocument = openSong?.let { library.documentsFor(it) }?.firstOrNull { it.id == openDocumentId }
    // What a song's page was showing, to find it the same after reading its lyrics.
    val songPages = rememberSaveableStateHolder()
    val notice: @Composable () -> Unit = { MessageBar(vm, recordings, onPutInFolder = { dialog = LibraryDialog.PutInFolders(it) }) }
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
            openRecording != null -> {
                val back = {
                    recordings.stopPlayback()
                    vm.openRecording(null)
                }
                BackHandler(onBack = back)
                RecordingPlayerPage(recordings, openRecording.id, onBack = back)
            }
            openFolder != null -> {
                BackHandler { vm.openFolder(null) }
                FolderPage(vm, openFolder) { dialog = it }
            }
            else -> LibraryHome(vm, recordings, onOpenSettings) { dialog = it }
        }
        // On a song's page it goes above the player, not over it.
        if (openSong == null || openDocument != null) Box(Modifier.align(Alignment.BottomCenter)) { notice() }
    }
    LibraryDialogs(vm, recordings, dialog) { dialog = it }
}

/**
 * Something that was just done with a song or a recording, for a few seconds, with what can be done
 * about it. Songs just imported wait for a page with [onPutInFolder].
 */
@Composable
internal fun MessageBar(vm: LibraryViewModel, recordings: RecordingsViewModel, onPutInFolder: ((List<String>) -> Unit)? = null) {
    val ofSongs by vm.message.collectAsStateWithLifecycle()
    val ofRecordings by recordings.message.collectAsStateWithLifecycle()
    val message = ofSongs?.takeIf { it.putInFolder.isEmpty() || onPutInFolder != null } ?: ofRecordings?.let { LibraryMessage(it) } ?: return
    val consume = { if (message === ofSongs) vm.consumeMessage() else recordings.consumeMessage() }
    LaunchedEffect(message) {
        delay(if (message.putInFolder.isNotEmpty() || message.undo != null) 6_000 else 3_500)
        consume()
    }
    Snackbar(
        modifier = Modifier.padding(16.dp),
        action = when {
            message.putInFolder.isNotEmpty() -> {
                {
                    TextButton(onClick = {
                        onPutInFolder?.invoke(message.putInFolder)
                        consume()
                    }) { Text(stringResource(R.string.library_put_in_folder)) }
                }
            }
            message.undo != null -> {
                {
                    TextButton(onClick = {
                        message.undo.invoke()
                        consume()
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
        if (takeState.isRecording) RecordingBar(vm, takeState)
        // While a take is sung over the song, the song must go straight on.
        if (!(takeState.isRecording && takeState.recordingWithBase)) SongMiniTransport(vm.engine)
    }
}

/** The recording going on, with its stop button, where the recorder is not in view. */
@Composable
internal fun RecordingBar(vm: LibraryViewModel, state: TakeState) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface) {
        RecordingLine(vm, state, Modifier.padding(start = 16.dp, end = 8.dp))
    }
}
