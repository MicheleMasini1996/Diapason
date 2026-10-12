package it.michele.diapason.ui.settings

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import it.michele.diapason.audio.pitch.Accidentals
import it.michele.diapason.audio.pitch.NoteNaming
import it.michele.diapason.audio.pitch.OctaveNumbering
import it.michele.diapason.audio.recorder.RecordingFormat
import it.michele.diapason.data.AppSettings
import it.michele.diapason.data.SettingsRepository
import it.michele.diapason.ui.components.rememberAppSettings
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Indietro") }
            Text("Impostazioni", style = MaterialTheme.typography.titleLarge)
        }
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Nomi delle note") {
                Choice(
                    "Sistema",
                    listOf(NoteNaming.SOLFEGE to "Do Re Mi", NoteNaming.LETTERS to "C D E"),
                    nf.naming,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(naming = v)) } }
                Choice(
                    "Alterazioni",
                    listOf(Accidentals.SHARPS to "Diesis ♯", Accidentals.FLATS to "Bemolle ♭"),
                    nf.accidentals,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(accidentals = v)) } }
                Choice(
                    "Numero di ottava",
                    listOf(OctaveNumbering.SCIENTIFIC to "Do centrale = Do4", OctaveNumbering.FRANCO_BELGIAN to "Do centrale = Do3"),
                    nf.octaves,
                ) { v -> update { it.copy(noteFormat = it.noteFormat.copy(octaves = v)) } }
                Hint(
                    "Do4 è l'uso internazionale. Do3 è l'indice tradizionale italiano/francese: " +
                        "con questa scelta il La a 440 Hz si chiama La3.",
                )
            }

            Section("Accordatore") {
                Stepper(
                    label = "La di riferimento",
                    value = "${formatHz(settings.a4)} Hz",
                    onMinus = { update { it.copy(a4 = (it.a4 - 1).coerceAtLeast(415.0)) } },
                    onPlus = { update { it.copy(a4 = (it.a4 + 1).coerceAtMost(466.0)) } },
                )
                SliderSetting(
                    label = "Considera intonato entro",
                    valueText = "±${settings.tunerToleranceCents} cent",
                    value = settings.tunerToleranceCents.toFloat(),
                    range = 1f..10f,
                    steps = 8,
                ) { v -> update { it.copy(tunerToleranceCents = v.roundToInt()) } }
            }

            Section("Voce e microfono") {
                SliderSetting(
                    label = "Nota cantata intonata entro",
                    valueText = "±${settings.voiceToleranceCents} cent",
                    value = settings.voiceToleranceCents.toFloat(),
                    range = 5f..35f,
                    steps = 5,
                ) { v -> update { it.copy(voiceToleranceCents = v.roundToInt()) } }
                SliderSetting(
                    label = "Sensibilità del microfono",
                    valueText = when {
                        settings.micGateDb <= -62 -> "alta"
                        settings.micGateDb <= -48 -> "media"
                        else -> "bassa"
                    },
                    // The slider goes up with sensitivity, which means a lower noise gate.
                    value = (-settings.micGateDb).toFloat(),
                    range = 35f..75f,
                    steps = 7,
                ) { v -> update { it.copy(micGateDb = -v.roundToInt()) } }
                Hint("Abbassa la sensibilità se l'app reagisce ai rumori di fondo; alzala se non sente suoni deboli.")
            }

            Section("Player") {
                Choice(
                    "Qualità del rallentamento",
                    listOf(true to "Massima", false to "Risparmio batteria"),
                    settings.highQualityStretch,
                ) { v -> update { it.copy(highQualityStretch = v) } }
                Hint("\"Massima\" suona meglio, soprattutto su voci e mix completi, ma consuma più batteria. Vale dal prossimo brano o salto nel brano.")
                SwitchSetting(
                    label = "Mantieni il timbro della voce",
                    description = "Quando cambi tonalità, la voce non suona \"da cartone animato\".",
                    checked = settings.preserveFormants,
                ) { v -> update { it.copy(preserveFormants = v) } }
            }

            Section("Registratore") {
                Choice(
                    "Formato delle nuove registrazioni",
                    listOf(RecordingFormat.FLAC to "FLAC (senza perdita)", RecordingFormat.M4A to "M4A (leggero)"),
                    settings.recordingFormat,
                ) { v -> update { it.copy(recordingFormat = v) } }
                Hint(
                    "FLAC conserva ogni dettaglio (circa 10 MB al minuto) e resta leggibile anche se il telefono si spegne " +
                        "durante la registrazione. M4A occupa circa 2 MB al minuto.",
                )
            }

            Section("Schermo") {
                SwitchSetting(
                    label = "Tieni lo schermo acceso",
                    description = "In accordatore, voce e metronomo lo schermo non si spegne.",
                    checked = settings.keepScreenOn,
                ) { v -> update { it.copy(keepScreenOn = v) } }
            }

            Section("Informazioni") {
                Text("Diapason 1.0", fontWeight = FontWeight.Medium)
                Hint(
                    "Rallentamento e tonalità: Rubber Band Library (GPL). Lettura dei formati audio: " +
                        "AndroidX Media3 ed FFmpeg (LGPL). App per uso personale.",
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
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
