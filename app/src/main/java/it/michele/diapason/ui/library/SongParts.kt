package it.michele.diapason.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Small pieces shared by the pages of the library. */

/** A box around the controls of one thing: the speed, the voices heard, the recorder… */
@Composable
internal fun SongCard(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainerLow, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = color, shape = RoundedCornerShape(16.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), content = content)
    }
}

/** The title of a card or of a list. */
@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontSize = 15.sp,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * One of a row of choices, the one chosen highlighted. It takes less room than a chip, so a whole
 * row fits the width of a phone.
 */
@Composable
internal fun ChoiceButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    /** Room at the sides of the text, for choices as wide as their text. */
    sides: Dp = 4.dp,
    /** [Role.Checkbox] where several can be chosen together. */
    role: Role = Role.RadioButton,
    /** The main choice of a page: the one chosen stands out more. */
    strong: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (!selected) color else if (strong) colors.primary else colors.primaryContainer,
        contentColor = if (!selected) colors.onSurface.copy(alpha = 0.8f) else if (strong) colors.onPrimary else colors.onPrimaryContainer,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier
            .alpha(if (enabled) 1f else 0.38f)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.heightIn(min = 44.dp).padding(horizontal = sides)) {
            FittingText(text, MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium))
        }
    }
}

/** A short text on one line, a little smaller where it would not fit instead of being cut. */
@Composable
internal fun FittingText(text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = Color.Unspecified, smallest: TextUnit = 9.sp) {
    Text(
        text,
        style = style,
        color = color,
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = style.fontSize, stepSize = 0.5.sp),
        modifier = modifier,
    )
}

/** Something being worked out now. */
@Composable
internal fun BusyLine(text: String, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(8.dp))
        HintText(text)
    }
}

/** A small explanation under a control. */
@Composable
internal fun HintText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}
