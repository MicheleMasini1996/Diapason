package it.michele.diapason.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.launch

/** One line of an [ActionSheet]. */
class SheetAction(
    /** Null: a check box, on or off as [ticked] says. */
    val icon: ImageVector?,
    val label: String,
    /** A second line: what it does, or how things stand now. */
    val hint: String? = null,
    /** On, or the one chosen, which has a green tick (null: nothing to tick). */
    val ticked: Boolean? = null,
    /** Deletes something: written in red. */
    val deletes: Boolean = false,
    /** Being done now: a spinner in place of the icon. */
    val busy: Boolean = false,
    /** The sheet stays open after the tap: the work goes on in it (see [busy]), or there is more to choose. */
    val staysOpen: Boolean = false,
    /** A title above this line, where another kind of choice begins. */
    val heading: String? = null,
    val onClick: () -> Unit,
)

/**
 * A menu or a choice that comes up from the bottom of the screen, where the thumb is: what it is
 * about at the top, then one line for each action.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionSheet(title: String, actions: List<SheetAction>, onDismiss: () -> Unit, subtitle: String? = null) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // A second tap while the sheet is going away does nothing.
    var leaving by remember { mutableStateOf(false) }
    val busy = actions.any { it.busy }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        // The app is always dark, also on a phone set to light: Android's bars must match it.
        properties = ModalBottomSheetProperties(isAppearanceLightStatusBars = false, isAppearanceLightNavigationBars = false),
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(bottom = 12.dp),
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            actions.forEach { action ->
                action.heading?.let { title ->
                    Text(
                        title,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp)
                            .semantics { heading() },
                    )
                }
                SheetLine(action, enabled = !leaving && !busy) {
                    if (action.staysOpen) {
                        action.onClick()
                    } else {
                        leaving = true
                        scope.launch { sheet.hide() }.invokeOnCompletion {
                            onDismiss()
                            action.onClick()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetLine(action: SheetAction, enabled: Boolean, onClick: () -> Unit) {
    val color = if (action.deletes) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .then(if (action.ticked != null) Modifier.semantics { selected = action.ticked } else Modifier)
            .heightIn(min = 52.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        if (action.busy) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        } else {
            Icon(
                action.icon ?: if (action.ticked == true) Icons.Outlined.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                contentDescription = null,
                tint = if (action.deletes) color else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(action.label, style = MaterialTheme.typography.bodyLarge, color = color)
            if (!action.hint.isNullOrBlank()) {
                Text(action.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (action.icon != null && action.ticked == true) Icon(Icons.Filled.Check, contentDescription = null, tint = Palette.Accent, modifier = Modifier.size(22.dp))
    }
}
