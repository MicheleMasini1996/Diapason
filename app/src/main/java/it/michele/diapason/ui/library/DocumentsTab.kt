package it.michele.diapason.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import it.michele.diapason.R
import it.michele.diapason.library.Song
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.ConfirmDialog
import it.michele.diapason.ui.components.TextInputDialog

/** Lyrics, chords and scores of a song: PDFs and photos, opened in the full-screen reader. */
@Composable
internal fun DocumentsTab(vm: LibraryViewModel, song: Song) {
    var renaming by remember { mutableStateOf<SongDocument?>(null) }
    var removing by remember { mutableStateOf<SongDocument?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.addDocuments(song, uris)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (song.documents.isEmpty()) {
            Text(
                stringResource(R.string.docs_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
            )
        }
        song.documents.forEach { document ->
            DocumentRow(
                document = document,
                onOpen = { vm.openDocument(document) },
                onRename = { renaming = document },
                onRemove = { removing = document },
            )
        }
        FilledTonalButton(onClick = { picker.launch(arrayOf("application/pdf", "image/*")) }) {
            Icon(Icons.AutoMirrored.Outlined.NoteAdd, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.docs_add))
        }
    }

    renaming?.let { document ->
        TextInputDialog(
            title = stringResource(R.string.docs_rename_title),
            label = stringResource(R.string.docs_name),
            initial = document.name,
            onDismiss = { renaming = null },
            onConfirm = { name, _ ->
                vm.renameDocument(song, document, name)
                renaming = null
            },
        )
    }
    removing?.let { document ->
        ConfirmDialog(
            title = stringResource(R.string.docs_delete_title),
            message = stringResource(R.string.docs_delete_message, document.name),
            confirmText = stringResource(R.string.docs_remove),
            onDismiss = { removing = null },
            onConfirm = {
                vm.deleteDocument(song, document)
                removing = null
            },
        )
    }
}

@Composable
private fun DocumentRow(document: SongDocument, onOpen: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp)) {
            Icon(
                if (document.isPdf) Icons.Outlined.PictureAsPdf else Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                Text(document.name, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    stringResource(if (document.isPdf) R.string.docs_kind_pdf else R.string.docs_kind_photo),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.docs_options))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.docs_rename)) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.docs_remove)) }, onClick = { menu = false; onRemove() })
                }
            }
        }
    }
}
