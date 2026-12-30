package it.michele.diapason.ui.library

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.ActionSheet
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.SheetAction
import it.michele.diapason.ui.components.TextInputDialog
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop

/** How many documents there are in a row. */
private const val TILES = 3

/**
 * The "Lyrics" part of a song's page: its PDFs and photos, opened in the full-screen reader, and
 * the notes written by hand. Both are the song's, whichever version is open.
 */
@Composable
internal fun TextTab(vm: LibraryViewModel, song: Song, onTyping: (Boolean) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    // Also the ones added to other versions of the song (same title).
    val documents = remember(library, song) { library.documentsFor(song) }
    var menu by remember { mutableStateOf<SongDocument?>(null) }
    var renaming by remember { mutableStateOf<SongDocument?>(null) }
    var removing by remember { mutableStateOf<SongDocument?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.addDocuments(song, uris)
    }

    SectionTitle(stringResource(R.string.docs_open_lyrics))
    if (documents.isEmpty()) HintText(stringResource(R.string.docs_empty))
    // The last tile adds a document.
    (documents + null).chunked(TILES).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { document ->
                if (document == null) {
                    AddTile { picker.launch(arrayOf("application/pdf", "image/*")) }
                } else {
                    DocumentTile(
                        vm = vm,
                        document = document,
                        // Added to another version of the song: say which one.
                        from = library.ownerOf(document.id)?.takeIf { it.id != song.id }?.let { versionLabel(library, it) },
                        onOpen = { vm.openDocument(document) },
                        onMenu = { menu = document },
                    )
                }
            }
            repeat(TILES - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    if (documents.isNotEmpty() && library.songsTitled(song.title).size > 1) HintText(stringResource(R.string.docs_shared_hint))
    SectionTitle(stringResource(R.string.song_notes), Modifier.padding(top = 6.dp))
    NotesField(vm, song, onTyping)

    menu?.let { document ->
        ActionSheet(
            title = document.name,
            actions = listOf(
                SheetAction(Icons.Outlined.Edit, stringResource(R.string.docs_rename)) { renaming = document },
                SheetAction(Icons.Outlined.Delete, stringResource(R.string.docs_remove_from_song), deletes = true) { removing = document },
            ),
            onDismiss = { menu = null },
        )
    }
    renaming?.let { document ->
        TextInputDialog(
            title = stringResource(R.string.docs_rename_title),
            label = stringResource(R.string.docs_name),
            initial = document.name,
            onDismiss = { renaming = null },
            onConfirm = { name, _ ->
                vm.renameDocument(document, name)
                renaming = null
            },
        )
    }
    removing?.let { document ->
        ConfirmDialog(
            title = stringResource(R.string.docs_delete_title),
            message = stringResource(R.string.docs_delete_message, document.name) +
                if (library.songsTitled(song.title).size > 1) "\n\n" + stringResource(R.string.docs_delete_shared) else "",
            confirmText = stringResource(R.string.docs_remove),
            onDismiss = { removing = null },
            onConfirm = {
                vm.deleteDocument(document)
                removing = null
            },
        )
    }
}

private val TILE_SHAPE = RoundedCornerShape(12.dp)
private val TILE_HEIGHT = 112.dp

@Composable
private fun RowScope.DocumentTile(vm: LibraryViewModel, document: SongDocument, from: String?, onOpen: () -> Unit, onMenu: () -> Unit) {
    val widthPx = with(LocalDensity.current) { 160.dp.roundToPx() }
    val preview by produceState<Bitmap?>(null, document.fileName) {
        value = documentPreview(document, vm.repository.documentFile(document), widthPx)
    }
    Column(Modifier.weight(1f)) {
        Box {
            Surface(onClick = onOpen, color = Palette.Text, shape = TILE_SHAPE, modifier = Modifier.fillMaxWidth().height(TILE_HEIGHT)) {
                val picture = preview
                if (picture != null) {
                    // From the top of the page, where the title is.
                    Image(picture.asImageBitmap(), contentDescription = document.name, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
                } else {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (document.isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Image,
                            contentDescription = document.name,
                            tint = Palette.Outline,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            }
            IconButton(onClick = onMenu, modifier = Modifier.align(Alignment.TopEnd)) {
                // On a dark disc, to be seen over any page.
                Icon(
                    Icons.Outlined.MoreVert,
                    contentDescription = stringResource(R.string.docs_options),
                    tint = Palette.Text,
                    modifier = Modifier
                        .background(Palette.Background.copy(alpha = 0.7f), CircleShape)
                        .padding(4.dp)
                        .size(20.dp),
                )
            }
        }
        Text(
            document.name,
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        val kind = stringResource(if (document.isPdf) R.string.docs_kind_pdf else R.string.docs_kind_photo)
        HintText(if (from == null) kind else stringResource(R.string.docs_from_song, kind, from))
    }
}

@Composable
private fun RowScope.AddTile(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.primary,
        shape = TILE_SHAPE,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .weight(1f)
            .height(TILE_HEIGHT),
    ) {
        Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.docs_add))
            Text(
                stringResource(R.string.docs_add_short),
                style = MaterialTheme.typography.labelLarge,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

/** What the user wrote about the song. It saves by itself. */
@OptIn(FlowPreview::class)
@Composable
private fun NotesField(vm: LibraryViewModel, song: Song, onTyping: (Boolean) -> Unit) {
    val library by vm.library.collectAsStateWithLifecycle()
    // The version these notes are written on: the same one as long as they are in view, also if
    // the user deletes all the text to write it again.
    val ownerId = rememberSaveable(song.id) { library.notesOwner(song).id }
    val saved = library.song(ownerId)?.notes.orEmpty()
    var text by rememberSaveable(song.id) { mutableStateOf(saved) }
    // The notes as last read or saved: they change elsewhere when a friend's package brings some.
    var known by rememberSaveable(song.id) { mutableStateOf(saved) }
    LaunchedEffect(saved) {
        if (saved != known && text == known) {
            text = saved
            known = saved
        }
    }
    fun save() {
        if (text == known) return
        known = text
        vm.saveNotes(ownerId, text)
    }
    // Shortly after the user stops typing, and at once when they go elsewhere.
    LaunchedEffect(ownerId) { snapshotFlow { text }.drop(1).debounce(700).collect { save() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { save() }
    DisposableEffect(ownerId) {
        onDispose {
            save()
            onTyping(false)
        }
    }
    val title = stringResource(R.string.song_notes)
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        placeholder = { Text(stringResource(R.string.song_notes_placeholder)) },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            unfocusedBorderColor = Color.Transparent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 132.dp)
            .onFocusChanged { onTyping(it.isFocused) }
            .semantics { contentDescription = title },
    )
    HintText(stringResource(R.string.song_notes_autosave))
}
