package it.michele.diapason.ui.metronome

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.metronome.BeatAccent
import it.michele.diapason.audio.metronome.ClickSound
import it.michele.diapason.audio.metronome.MAX_BEATS
import it.michele.diapason.audio.metronome.MAX_BPM
import it.michele.diapason.audio.metronome.MIN_BPM
import it.michele.diapason.audio.metronome.MetronomeSettings
import it.michele.diapason.audio.metronome.NOTE_VALUES
import it.michele.diapason.audio.metronome.Subdivision
import it.michele.diapason.audio.metronome.TickKind
import it.michele.diapason.audio.metronome.VisualTick
import it.michele.diapason.audio.metronome.tempoMarking
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.NumberStyle
import it.michele.diapason.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun MetronomeScreen(onOpenSettings: () -> Unit) {
    val vm: MetronomeViewModel = viewModel()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val playing by vm.isPlaying.collectAsStateWithLifecycle()
    val liveBpm by vm.liveBpm.collectAsStateWithLifecycle()
    val appSettings by rememberAppSettings()
    KeepScreenOn(playing && appSettings.keepScreenOn)

    // Follow the tick the listener hears, once per display frame.
    var tick by remember { mutableStateOf<VisualTick?>(null) }
    LaunchedEffect(playing) {
        tick = null
        while (playing) {
            withFrameNanos { }
            val t = vm.audibleTick()
            if (t?.seq != tick?.seq) tick = t
        }
    }

    // Android 13+ needs permission to show the "metronome playing" notification; ask once.
    val context = LocalContext.current
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val onToggle = {
        if (!playing && !askedNotifications && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        vm.toggle()
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        ScreenHeader(stringResource(R.string.tab_metronome), onOpenSettings)
        BeatDots(
            accents = settings.accents,
            tick = tick,
            onTap = vm::cycleAccent,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Text(
            stringResource(R.string.metronome_dots_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        TempoDisplay(
            bpm = if (playing) liveBpm else settings.bpm,
            tick = tick,
            trainerTarget = settings.trainer.targetBpm.takeIf { settings.trainer.enabled },
            bar = tick?.bar?.plus(1),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            RepeatButton(Icons.Outlined.Remove, stringResource(R.string.metronome_slower)) { vm.nudgeBpm(-1) }
            Slider(
                value = settings.bpm.toFloat(),
                onValueChange = { vm.setBpm(it.roundToInt()) },
                valueRange = MIN_BPM.toFloat()..MAX_BPM.toFloat(),
                modifier = Modifier.weight(1f),
            )
            RepeatButton(Icons.Outlined.Add, stringResource(R.string.metronome_faster)) { vm.nudgeBpm(+1) }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 16.dp),
        ) {
            OutlinedButton(onClick = vm::tap, modifier = Modifier.size(width = 112.dp, height = 56.dp)) {
                Icon(Icons.Outlined.TouchApp, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.metronome_tap))
            }
            FilledIconButton(
                onClick = onToggle,
                modifier = Modifier.size(88.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (playing) Palette.Bad else Palette.Primary,
                    contentColor = Palette.OnPrimary,
                ),
            ) {
                Icon(
                    if (playing) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.common_stop else R.string.metronome_start),
                    modifier = Modifier.size(44.dp),
                )
            }
            Box(Modifier.size(width = 112.dp, height = 56.dp), contentAlignment = Alignment.Center) {
                Text(
                    "${settings.beatsPerBar}/${settings.noteValue}",
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(horizontal = 16.dp),
        ) {
            SignatureCard(settings, vm::setSignature)
            SubdivisionCard(settings.subdivision, vm::setSubdivision)
            SoundCard(settings, vm::setSound, vm::setVolume)
            TrainerCard(settings, vm)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun BeatDots(accents: List<BeatAccent>, tick: VisualTick?, onTap: (Int) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val gap = 8.dp
        val size = ((maxWidth - gap * (accents.size - 1)) / accents.size).coerceIn(20.dp, 44.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            accents.forEachIndexed { i, accent ->
                val current = tick != null && tick.beat == i
                val scale by animateFloatAsState(if (current) 1.2f else 1f, tween(60), label = "dot")
                val fill = when {
                    current && accent != BeatAccent.MUTED -> Palette.Accent
                    accent == BeatAccent.ACCENT -> Palette.Primary
                    accent == BeatAccent.NORMAL -> Palette.Primary.copy(alpha = 0.35f)
                    else -> Color.Transparent
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(size)
                        .scale(scale)
                        .background(fill, CircleShape)
                        .border(
                            BorderStroke(2.dp, if (current) Palette.Accent else Palette.Primary.copy(alpha = 0.6f)),
                            CircleShape,
                        )
                        .clickable { onTap(i) },
                ) {
                    if (accent == BeatAccent.ACCENT) {
                        Text(">", color = Palette.OnPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

/** Big tempo number with a ring that flashes on every beat (brighter on accents). */
@Composable
private fun TempoDisplay(bpm: Int, tick: VisualTick?, trainerTarget: Int?, bar: Int?) {
    val flash = remember { Animatable(0f) }
    var accent by remember { mutableStateOf(false) }
    LaunchedEffect(tick?.seq) {
        val t = tick ?: return@LaunchedEffect
        if (t.sub != 0 || t.kind == TickKind.MUTED) return@LaunchedEffect
        accent = t.kind == TickKind.ACCENT
        flash.snapTo(1f)
        flash.animateTo(0f, tween(durationMillis = 280))
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(230.dp),
    ) {
        val ringColor = if (accent) Palette.Accent else Palette.Primary
        Canvas(Modifier.size(220.dp)) {
            val f = flash.value
            drawCircle(ringColor.copy(alpha = 0.10f + 0.25f * f), radius = size.minDimension / 2 * (0.92f + 0.08f * f))
            drawCircle(
                ringColor.copy(alpha = 0.35f + 0.65f * f),
                radius = size.minDimension / 2 * (0.92f + 0.08f * f),
                style = Stroke(width = (3 + 5 * f).dp.toPx()),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$bpm", style = NumberStyle)
            Text(
                "BPM · ${tempoMarking(bpm)}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val extra = listOfNotNull(
                bar?.let { stringResource(R.string.metronome_bar_number, it) },
                trainerTarget?.let { stringResource(R.string.metronome_target, it) },
            )
            if (extra.isNotEmpty()) {
                Text(
                    extra.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Round button that repeats while held, getting faster, for quick tempo changes. */
@Composable
private fun RepeatButton(icon: ImageVector, description: String, onStep: () -> Unit) {
    val step by rememberUpdatedState(onStep)
    var pressed by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (!pressed) return@LaunchedEffect
        step()
        delay(400)
        var interval = 120L
        while (pressed) {
            step()
            delay(interval)
            interval = (interval * 0.9).toLong().coerceAtLeast(30)
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(52.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    pressed = true
                    waitForUpOrCancellation()
                    pressed = false
                }
            },
    ) {
        Icon(icon, contentDescription = description)
    }
}

@Composable
private fun SettingCard(title: String, trailing: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                trailing()
            }
            content()
        }
    }
}

@Composable
private fun SignatureCard(settings: MetronomeSettings, onChange: (Int, Int) -> Unit) {
    SettingCard(stringResource(R.string.metronome_signature)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.metronome_beats_per_bar), modifier = Modifier.weight(1f))
            SmallStep(Icons.Outlined.Remove, stringResource(R.string.metronome_fewer_beats), enabled = settings.beatsPerBar > 1) {
                onChange(settings.beatsPerBar - 1, settings.noteValue)
            }
            Text(
                "${settings.beatsPerBar}",
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(48.dp),
            )
            SmallStep(Icons.Outlined.Add, stringResource(R.string.metronome_more_beats), enabled = settings.beatsPerBar < MAX_BEATS) {
                onChange(settings.beatsPerBar + 1, settings.noteValue)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.metronome_note_unit), modifier = Modifier.width(72.dp))
            SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                NOTE_VALUES.forEachIndexed { i, value ->
                    SegmentedButton(
                        selected = settings.noteValue == value,
                        onClick = { onChange(settings.beatsPerBar, value) },
                        shape = SegmentedButtonDefaults.itemShape(i, NOTE_VALUES.size),
                        icon = {},
                    ) { Text("$value", maxLines = 1) }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 8, 7 to 8, 9 to 8, 12 to 8).forEach { (b, n) ->
                FilterChip(
                    selected = settings.beatsPerBar == b && settings.noteValue == n,
                    onClick = { onChange(b, n) },
                    label = { Text("$b/$n") },
                )
            }
        }
    }
}

@Composable
private fun SubdivisionCard(selected: Subdivision, onSelect: (Subdivision) -> Unit) {
    val labels = mapOf(
        Subdivision.NONE to stringResource(R.string.metronome_sub_none),
        Subdivision.EIGHTHS to stringResource(R.string.metronome_sub_eighths),
        Subdivision.TRIPLETS to stringResource(R.string.metronome_sub_triplets),
        Subdivision.SIXTEENTHS to stringResource(R.string.metronome_sub_sixteenths),
    )
    SettingCard(stringResource(R.string.metronome_subdivision)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Subdivision.entries.forEachIndexed { i, sub ->
                SegmentedButton(
                    selected = sub == selected,
                    onClick = { onSelect(sub) },
                    shape = SegmentedButtonDefaults.itemShape(i, Subdivision.entries.size),
                    icon = {},
                ) { Text(labels.getValue(sub), maxLines = 1, style = MaterialTheme.typography.labelMedium) }
            }
        }
    }
}

@Composable
private fun SoundCard(settings: MetronomeSettings, onSound: (ClickSound) -> Unit, onVolume: (Float) -> Unit) {
    val names = mapOf(
        ClickSound.CLASSICO to stringResource(R.string.metronome_sound_classic),
        ClickSound.LEGNO to stringResource(R.string.metronome_sound_wood),
        ClickSound.BEEP to stringResource(R.string.metronome_sound_beep),
        ClickSound.CLAVE to stringResource(R.string.metronome_sound_clave),
    )
    SettingCard(stringResource(R.string.metronome_sound)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ClickSound.entries.forEach { sound ->
                FilterChip(
                    selected = settings.sound == sound,
                    onClick = { onSound(sound) },
                    label = { Text(names.getValue(sound)) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.metronome_volume), modifier = Modifier.width(72.dp))
            Slider(value = settings.volume, onValueChange = onVolume, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun TrainerCard(settings: MetronomeSettings, vm: MetronomeViewModel) {
    val trainer = settings.trainer
    SettingCard(
        stringResource(R.string.metronome_trainer),
        trailing = { Switch(checked = trainer.enabled, onCheckedChange = { on -> vm.setTrainer { it.copy(enabled = on) } }) },
    ) {
        Text(
            if (trainer.enabled) {
                val everyBars = if (trainer.everyBars == 1) {
                    stringResource(R.string.metronome_trainer_every_bar)
                } else {
                    pluralStringResource(R.plurals.metronome_trainer_every_bars, trainer.everyBars, trainer.everyBars)
                }
                stringResource(R.string.metronome_trainer_summary, settings.bpm, trainer.stepBpm, everyBars, trainer.targetBpm)
            } else {
                stringResource(R.string.metronome_trainer_intro)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (trainer.enabled) {
            TrainerStepper(stringResource(R.string.metronome_trainer_step), "+${trainer.stepBpm} BPM") { d -> vm.setTrainer { it.copy(stepBpm = it.stepBpm + d) } }
            TrainerStepper(
                stringResource(R.string.metronome_trainer_every),
                pluralStringResource(R.plurals.metronome_bars, trainer.everyBars, trainer.everyBars),
            ) { d -> vm.setTrainer { it.copy(everyBars = it.everyBars + d) } }
            TrainerStepper(stringResource(R.string.metronome_trainer_up_to), "${trainer.targetBpm} BPM") { d -> vm.setTrainer { it.copy(targetBpm = it.targetBpm + 5 * d) } }
        }
    }
}

@Composable
private fun TrainerStepper(label: String, value: String, onDelta: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        SmallStep(Icons.Outlined.Remove, stringResource(R.string.metronome_decrease, label)) { onDelta(-1) }
        Text(value, textAlign = TextAlign.Center, modifier = Modifier.width(110.dp), fontWeight = FontWeight.Medium)
        SmallStep(Icons.Outlined.Add, stringResource(R.string.metronome_increase, label)) { onDelta(+1) }
    }
}

@Composable
private fun SmallStep(icon: ImageVector, description: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(40.dp)
            .background(
                MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = if (enabled) 1f else 0.4f),
                CircleShape,
            )
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Icon(icon, contentDescription = description, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.4f))
    }
}
