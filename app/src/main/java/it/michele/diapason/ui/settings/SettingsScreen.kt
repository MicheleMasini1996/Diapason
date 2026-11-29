package it.michele.diapason.ui.settings

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.michele.diapason.R
import it.michele.diapason.audio.pitch.Accidentals
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.audio.pitch.NoteNaming
import it.michele.diapason.audio.pitch.OctaveNumbering
import it.michele.diapason.audio.recorder.RecordingFormat
import it.michele.diapason.data.AppLanguage
import it.michele.diapason.data.AppSettings
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.library.ShareLibraryDialog
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repo = remember { SettingsRepository.get(context) }
    val scope = rememberCoroutineScope()
    val settings by rememberAppSettings()
    val update: ((AppSettings) -> AppSettings) -> Unit = { t -> scope.launch { repo.update(t) } }
    val nf = settings.noteFormat

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.settings_back)) }
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge)
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section(stringResource(R.string.settings_language)) {
                LanguageChoice()
            }

            val noteC = NoteMath.label(60, nf).name
            val noteA = NoteMath.label(69, nf).name
            Section(stringResource(R.string.settings_notes)) {
                Choice(
                    stringResource(R.string.settings_naming),
                    listOf(NoteNaming.SOLFEGE to stringResource(R.string.settings_solfege), NoteNaming.LETTERS to stringResource(R.string.settings_letters)),
                    nf.naming,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(naming = v)) } }
                Choice(
                    stringResource(R.string.settings_accidentals),
                    listOf(Accidentals.SHARPS to stringResource(R.string.settings_sharps), Accidentals.FLATS to stringResource(R.string.settings_flats)),
                    nf.accidentals,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(accidentals = v)) } }
                Choice(
                    stringResource(R.string.settings_octave),
                    listOf(
                        OctaveNumbering.SCIENTIFIC to stringResource(R.string.settings_octave_scientific, noteC),
                        OctaveNumbering.FRANCO_BELGIAN to stringResource(R.string.settings_octave_franco, noteC),
                    ),
                    nf.octaves,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(octaves = v)) } }
                Hint(stringResource(R.string.settings_octave_hint, noteC, noteA))
            }

            Section(stringResource(R.string.settings_tuner)) {
                Stepper(
                    label = stringResource(R.string.settings_reference, noteA),
                    value = "${formatHz(settings.a4)} Hz",
                    onMinus = { update { it.copy(a4 = (it.a4 - 1).coerceAtLeast(415.0)) } },
                    onPlus = { update { it.copy(a4 = (it.a4 + 1).coerceAtMost(466.0)) } },
                )
                SliderSetting(
                    label = stringResource(R.string.settings_tuner_tolerance),
                    valueText = stringResource(R.string.settings_cents_value, settings.tunerToleranceCents),
                    value = settings.tunerToleranceCents.toFloat(),
                    range = 1f..10f,
                    steps = 8,
                ) { v -> update { it.copy(tunerToleranceCents = v.roundToInt()) } }
            }

            Section(stringResource(R.string.settings_voice)) {
                SliderSetting(
                    label = stringResource(R.string.settings_voice_tolerance),
                    valueText = stringResource(R.string.settings_cents_value, settings.voiceToleranceCents),
                    value = settings.voiceToleranceCents.toFloat(),
                    // Finer than 10 cents would judge the band's own unevenness, not the singing.
                    range = 10f..35f,
                    steps = 4,
                ) { v -> update { it.copy(voiceToleranceCents = v.roundToInt()) } }
                SliderSetting(
                    label = stringResource(R.string.settings_sensitivity),
                    valueText = stringResource(
                        when {
                            settings.micMarginDb <= 3 -> R.string.settings_sensitivity_high
                            settings.micMarginDb <= 9 -> R.string.settings_sensitivity_medium
                            else -> R.string.settings_sensitivity_low
                        },
                    ),
                    // The slider goes up with sensitivity, which means a smaller margin above the
                    // room noise: 18, 15 … 0 dB.
                    value = (-settings.micMarginDb).toFloat(),
                    range = -18f..0f,
                    steps = 5,
                ) { v -> update { it.copy(micMarginDb = -v.roundToInt()) } }
                Hint(stringResource(R.string.settings_sensitivity_hint))
            }

            Section(stringResource(R.string.settings_player)) {
                Choice(
                    stringResource(R.string.settings_stretch_quality),
                    listOf(true to stringResource(R.string.settings_quality_best), false to stringResource(R.string.settings_quality_battery)),
                    settings.highQualityStretch,
                ) { v -> update { it.copy(highQualityStretch = v) } }
                Hint(stringResource(R.string.settings_quality_hint))
                SwitchSetting(
                    label = stringResource(R.string.settings_formants),
                    description = stringResource(R.string.settings_formants_desc),
                    checked = settings.preserveFormants,
                ) { v -> update { it.copy(preserveFormants = v) } }
            }

            Section(stringResource(R.string.settings_recorder)) {
                Choice(
                    stringResource(R.string.settings_rec_format),
                    listOf(RecordingFormat.FLAC to stringResource(R.string.settings_rec_flac), RecordingFormat.M4A to stringResource(R.string.settings_rec_m4a)),
                    settings.recordingFormat,
                ) { v -> update { it.copy(recordingFormat = v) } }
                Hint(stringResource(R.string.settings_rec_hint))
            }

            Section(stringResource(R.string.settings_screen)) {
                SwitchSetting(
                    label = stringResource(R.string.settings_screen_on),
                    description = stringResource(R.string.settings_screen_on_desc),
                    checked = settings.keepScreenOn,
                ) { v -> update { it.copy(keepScreenOn = v) } }
            }

            Section(stringResource(R.string.settings_share)) {
                var sharing by remember { mutableStateOf(false) }
                Hint(stringResource(R.string.share_library_desc))
                FilledTonalButton(onClick = { sharing = true }) { Text(stringResource(R.string.share_library)) }
                if (sharing) ShareLibraryDialog(onDismiss = { sharing = false })
            }

            Section(stringResource(R.string.settings_about)) {
                val version = remember {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
                }
                Text(stringResource(R.string.settings_version, version), fontWeight = FontWeight.Medium)
                Hint(stringResource(R.string.settings_licence))
                Hint(stringResource(R.string.settings_credits))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Phone language or a fixed one; names are written in their own language, as is customary. */
@Composable
private fun LanguageChoice() {
    val context = LocalContext.current
    val current = remember { AppLanguage.current(context) }
    val names = mapOf("" to stringResource(R.string.settings_language_auto), "it" to "Italiano", "en" to "English", "fr" to "Français")
    Column {
        AppLanguage.CHOICES.forEach { tag ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = tag != current) { context.findActivity()?.let { AppLanguage.set(it, tag) } },
            ) {
                RadioButton(selected = tag == current, onClick = null, modifier = Modifier.padding(8.dp))
                Text(names.getValue(tag))
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun formatHz(hz: Double) = if (hz % 1.0 == 0.0) hz.toInt().toString() else "%.1f".format(hz)

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            options.forEachIndexed { i, (value, text) ->
                SegmentedButton(
                    selected = value == selected,
                    onClick = { onSelect(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(text, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        TextButton(onClick = onMinus) { Text("−", style = MaterialTheme.typography.titleLarge) }
        Text(value, fontWeight = FontWeight.Medium, modifier = Modifier.width(72.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        TextButton(onClick = onPlus) { Text("+", style = MaterialTheme.typography.titleLarge) }
    }
}

@Composable
private fun SliderSetting(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit,
) {
    Column {
        Row {
            Text(label, modifier = Modifier.weight(1f))
            Text(valueText, fontWeight = FontWeight.Medium)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun SwitchSetting(label: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
