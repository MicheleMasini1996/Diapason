package it.michele.diapason.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Fixed dark palette: easy on the eyes on stage and in practice rooms. */
object Palette {
    val Background = Color(0xFF0E121B)
    val Surface = Color(0xFF161D2B)
    val SurfaceHigh = Color(0xFF1E2738)
    val Outline = Color(0xFF2E3A50)
    val Primary = Color(0xFF8C9EFF)
    val OnPrimary = Color(0xFF0E121B)
    val Text = Color(0xFFE8ECF4)
    val TextDim = Color(0xFF8A96AD)

    /** In tune. */
    val Good = Color(0xFF4ADE80)
    /** Close. */
    val Warn = Color(0xFFFBBF24)
    /** Far off. */
    val Bad = Color(0xFFF87171)
    val Accent = Color(0xFF7FE0B4)
}

private val colors = darkColorScheme(
    primary = Palette.Primary,
    onPrimary = Palette.OnPrimary,
    primaryContainer = Color(0xFF2A3460),
    onPrimaryContainer = Color(0xFFDDE1FF),
    secondary = Palette.Accent,
    onSecondary = Palette.OnPrimary,
    // Neutral, so slider tracks stay calm; selected chips still get the mint text.
    secondaryContainer = Color(0xFF263045),
    onSecondaryContainer = Palette.Accent,
    background = Palette.Background,
    onBackground = Palette.Text,
    surface = Palette.Background,
    onSurface = Palette.Text,
    surfaceVariant = Palette.SurfaceHigh,
    onSurfaceVariant = Palette.TextDim,
    surfaceContainerLowest = Palette.Background,
    surfaceContainerLow = Palette.Surface,
    surfaceContainer = Palette.Surface,
    surfaceContainerHigh = Palette.SurfaceHigh,
    surfaceContainerHighest = Color(0xFF263045),
    outline = Palette.Outline,
    outlineVariant = Color(0xFF232C3E),
    error = Palette.Bad,
)

private val base = Typography()

private val typography = base.copy(
    displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Light),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
)

/** Big numbers (note names, BPM, speed) use tabular digits so they do not jump around. */
val NumberStyle = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.Light,
    fontSize = 96.sp,
    fontFeatureSettings = "tnum",
)

@Composable
fun DiapasonTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = typography, content = content)
}
