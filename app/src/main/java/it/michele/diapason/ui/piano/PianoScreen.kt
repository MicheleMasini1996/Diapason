package it.michele.diapason.ui.piano

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import it.michele.diapason.R
import it.michele.diapason.audio.pitch.NoteFormat
import it.michele.diapason.audio.pitch.NoteMath
import it.michele.diapason.ui.components.ScreenHeader
import it.michele.diapason.ui.components.rememberAppSettings
import it.michele.diapason.ui.theme.Palette
import it.michele.diapason.ui.tuner.MIDI_A4
import it.michele.diapason.ui.tuner.ReferenceDialog
import it.michele.diapason.ui.tuner.formatHz
import it.michele.diapason.ui.tuner.formatReference
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

private val WhiteKey = Color(0xFFF1F3F8)
private val WhiteKeyPressed = Color(0xFFB4C0FF)
private val WhiteKeyText = Color(0xFF7A8396)
private val WhiteKeyTextC = Color(0xFF2A3460)
private val BlackKey = Color(0xFF1B2130)
private val BlackKeyFront = Color(0xFF2C3447)
private val BlackKeyPressed = Color(0xFF5C6BC0)
private val Felt = Color(0xFF6B1F2A)

@Composable
fun PianoScreen(onOpenSettings: () -> Unit) {
    val vm: PianoViewModel = viewModel()
    val settings by rememberAppSettings()
    val status by vm.status.collectAsStateWithLifecycle()
    val sustain by vm.sustain.collectAsStateWithLifecycle()
    val held by vm.held.collectAsStateWithLifecycle()
    val last by vm.last.collectAsStateWithLifecycle()
    val zoom by vm.zoom.collectAsStateWithLifecycle()
    val center by vm.center.collectAsStateWithLifecycle()
    var referenceDialog by remember { mutableStateOf(false) }
    val format = settings.noteFormat

    // The sound output is open only while this screen is visible.
    LifecycleResumeEffect(Unit) {
        vm.onShown()
        onPauseOrDispose { vm.onHidden() }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.tab_piano), onOpenSettings) {
            AssistChip(
                onClick = { referenceDialog = true },
                label = { Text("${NoteMath.label(MIDI_A4, format).name} = ${formatReference(settings.a4)} Hz") },
            )
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val keyWidth = PianoViewModel.KEY_WIDTHS_DP[zoom].dp.coerceAtLeast(maxWidth / KeyboardLayout.whiteCount)
            val visible = maxWidth / keyWidth
            val first = KeyboardLayout.clampCenter(center, visible) - visible / 2
            val wide = maxWidth >= 600.dp
            val heldSet = held.toSet()

            val sustainChip = @Composable {
                FilterChip(
                    selected = sustain,
                    onClick = vm::toggleSustain,
                    label = { Text(stringResource(R.string.piano_sustain)) },
                )
            }
            val zoomButtons = @Composable {
                IconButton(onClick = { vm.zoomBy(-1) }, enabled = zoom > 0) {
                    Icon(Icons.Outlined.ZoomOut, contentDescription = stringResource(R.string.piano_keys_smaller))
                }
                IconButton(onClick = { vm.zoomBy(1) }, enabled = zoom < PianoViewModel.KEY_WIDTHS_DP.lastIndex) {
                    Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.piano_keys_bigger))
                }
            }
            val overview = @Composable { modifier: Modifier ->
                IconButton(onClick = { vm.shiftOctave(-1, visible) }) {
                    Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.piano_octave_down))
                }
                KeyboardOverview(first, visible, heldSet, format, onMoveTo = { vm.moveTo(it, visible) }, modifier = modifier)
                IconButton(onClick = { vm.shiftOctave(1, visible) }) {
                    Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.piano_octave_up))
                }
            }

            Column(Modifier.fillMaxSize()) {
                if (wide) {
                    // Sideways: everything on one row, to leave the height to the keys.
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                        sustainChip()
                        Spacer(Modifier.width(8.dp))
                        overview(Modifier.weight(1f))
                        zoomButtons()
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp)) {
                        sustainChip()
                        Spacer(Modifier.weight(1f))
                        zoomButtons()
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { overview(Modifier.weight(1f)) }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    // Keys about as long as on a real piano, leaving room above for the note names.
                    val room = if (maxHeight >= 360.dp) maxHeight * 0.72f else maxHeight
                    val keyboardHeight = min(room.value, keyWidth.value * 6.5f).dp
                    Column(Modifier.fillMaxSize()) {
                        HeldNotes(
                            held = held,
                            last = last,
                            status = status,
                            format = format,
                            a4 = settings.a4,
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                        PianoKeyboard(
                            first = first,
                            keyWidth = keyWidth,
                            pressed = heldSet,
                            format = format,
                            onPress = vm::press,
                            onRelease = vm::release,
                            modifier = Modifier.fillMaxWidth().height(keyboardHeight),
                        )
                    }
                }
            }
        }
    }

    if (referenceDialog) {
        ReferenceDialog(
            current = settings.a4,
            noteName = NoteMath.label(MIDI_A4, format).name,
            onChange = vm::setReferencePitch,
            onDismiss = { referenceDialog = false },
        )
    }
}

/** Names of the keys held down, big; after they are released they stay, faded. */
@Composable
private fun HeldNotes(
    held: List<Int>,
    last: List<Int>,
    status: PianoViewModel.Status,
    format: NoteFormat,
    a4: Double,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        if (maxHeight < 48.dp) return@BoxWithConstraints
        val tall = maxHeight >= 140.dp
        val keys = held.ifEmpty { last }
        when {
            status == PianoViewModel.Status.FAILED -> Message(stringResource(R.string.piano_load_failed), Palette.Bad)
            status == PianoViewModel.Status.LOADING -> Message(stringResource(R.string.piano_loading), Palette.TextDim)
            keys.isEmpty() -> Message(stringResource(R.string.piano_hint), Palette.TextDim)
            else -> Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.alpha(if (held.isEmpty()) 0.35f else 1f),
            ) {
                val (big, small) = when {
                    keys.size == 1 && tall -> 80.sp to 30.sp
                    keys.size <= 3 -> 52.sp to 20.sp
                    else -> 34.sp to 14.sp
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)) {
                    keys.forEach { midi ->
                        val label = NoteMath.label(midi, format)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(label.name, fontSize = big, fontWeight = FontWeight.Light, color = Palette.Text)
                            Text(
                                "${label.octave}",
                                fontSize = small,
                                color = Palette.Text,
                                modifier = Modifier.padding(bottom = with(LocalDensity.current) { (big.toPx() * 0.18f).toDp() }, start = 2.dp),
                            )
                        }
                    }
                }
                if (keys.size == 1) {
                    Text(
                        formatHz(NoteMath.midiToFrequency(keys[0].toDouble(), a4)),
                        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = color, textAlign = TextAlign.Center)
}

/**
 * The keys, played with any number of fingers. Sliding a finger moves from key to key, like a
 * glissando. [first] is the position of the left edge, in white keys from A0.
 */
@Composable
private fun PianoKeyboard(
    first: Float,
    keyWidth: Dp,
    pressed: Set<Int>,
    format: NoteFormat,
    onPress: (Int) -> Unit,
    onRelease: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 96)
    val keyWidthPx = with(LocalDensity.current) { keyWidth.toPx() }
    // The touch handler keeps running while the keyboard moves: it reads the current values.
    val currentFirst by rememberUpdatedState(first)
    val currentWidth by rememberUpdatedState(keyWidthPx)
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val whiteStyle = TextStyle(fontSize = if (keyWidth >= 56.dp) 14.sp else 12.sp, color = WhiteKeyText)
    val cStyle = whiteStyle.copy(color = WhiteKeyTextC, fontWeight = FontWeight.SemiBold)
    val blackStyle = TextStyle(fontSize = 10.sp, color = Palette.TextDim)
    val showAllNames = keyWidth >= 40.dp
    val showBlackNames = keyWidth * KeyboardLayout.BLACK_WIDTH >= 30.dp

    Canvas(
        modifier.pointerInput(Unit) {
            val down = HashMap<PointerId, Int>()
            try {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        for (change in event.changes) {
                            val old = down[change.id]
                            val new = if (change.pressed) {
                                val x = change.position.x.coerceIn(0f, size.width - 1f)
                                KeyboardLayout.keyAt(currentFirst + x / currentWidth, change.position.y / size.height)
                            } else {
                                null
                            }
                            if (new != old) {
                                if (old != null) {
                                    down.remove(change.id)
                                    release(old)
                                }
                                if (new != null) {
                                    down[change.id] = new
                                    press(new)
                                }
                            }
                            change.consume()
                        }
                    }
                }
            } finally {
                down.values.forEach { release(it) }
                down.clear()
            }
        },
    ) {
        val w = keyWidthPx
        val gap = 1.5.dp.toPx()
        val radius = 6.dp.toPx()
        val from = floor(first).toInt().coerceAtLeast(0)
        val to = ceil(first + size.width / w).toInt().coerceAtMost(KeyboardLayout.whiteCount)

        for (i in from until to) {
            val midi = KeyboardLayout.whiteKeys[i]
            val left = (i - first) * w
            drawKey(left + gap / 2, w - gap, size.height, radius, if (midi in pressed) WhiteKeyPressed else WhiteKey)
            val isC = Math.floorMod(midi, 12) == 0
            if (isC || showAllNames) {
                val label = NoteMath.label(midi, format)
                val text = if (isC) "${label.name}${label.octave}" else label.name
                val layout = measurer.measure(text, if (isC) cStyle else whiteStyle)
                if (layout.size.width <= w - gap) {
                    drawText(
                        layout,
                        topLeft = Offset(left + (w - layout.size.width) / 2, size.height - layout.size.height - 10.dp.toPx()),
                    )
                }
            }
        }

        val blackWidth = KeyboardLayout.BLACK_WIDTH * w
        val blackHeight = KeyboardLayout.BLACK_DEPTH * size.height
        val lowest = KeyboardLayout.whiteKeys[from] - 1
        val highest = KeyboardLayout.whiteKeys[to - 1] + 1
        for (midi in lowest..highest) {
            if (midi !in KeyboardLayout.LOWEST..KeyboardLayout.HIGHEST || !NoteMath.isBlackKey(midi)) continue
            val left = (KeyboardLayout.blackCenter(midi) - first) * w - blackWidth / 2
            val isPressed = midi in pressed
            drawKey(left, blackWidth, blackHeight, radius / 2, if (isPressed) BlackKeyPressed else BlackKey)
            // A lighter front edge, as on a real black key.
            if (!isPressed) drawRect(BlackKeyFront, Offset(left + gap, blackHeight * 0.9f), Size(blackWidth - 2 * gap, blackHeight * 0.08f))
            if (showBlackNames) {
                val layout = measurer.measure(NoteMath.label(midi, format).name, blackStyle)
                if (layout.size.width <= blackWidth) {
                    drawText(layout, topLeft = Offset(left + (blackWidth - layout.size.width) / 2, blackHeight * 0.88f - layout.size.height))
                }
            }
        }

        // The felt strip above the keys.
        drawRect(Felt, size = Size(size.width, 3.dp.toPx()))
    }
}

/** A key with rounded front corners. */
private fun DrawScope.drawKey(left: Float, width: Float, height: Float, radius: Float, color: Color) {
    val path = Path().apply {
        addRoundRect(
            RoundRect(
                left = left, top = 0f, right = left + width, bottom = height,
                topLeftCornerRadius = CornerRadius.Zero, topRightCornerRadius = CornerRadius.Zero,
                bottomRightCornerRadius = CornerRadius(radius), bottomLeftCornerRadius = CornerRadius(radius),
            ),
        )
    }
    drawPath(path, color)
}

/**
 * The whole 88-key keyboard in small, with a frame on the part shown below. Touching or dragging
 * moves the frame there.
 */
@Composable
private fun KeyboardOverview(
    first: Float,
    visible: Float,
    held: Set<Int>,
    format: NoteFormat,
    onMoveTo: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val move by rememberUpdatedState(onMoveTo)
    val labelStyle = TextStyle(fontSize = 10.sp, color = Palette.TextDim)
    Canvas(
        modifier
            .height(44.dp)
            .pointerInput(Unit) {
                fun moveTo(x: Float) = move(x / size.width * KeyboardLayout.whiteCount)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    moveTo(down.position.x)
                    down.consume()
                    drag(down.id) { change ->
                        moveTo(change.position.x)
                        change.consume()
                    }
                }
            },
    ) {
        val w = size.width / KeyboardLayout.whiteCount
        val keysHeight = size.height - 14.dp.toPx()
        val gap = 0.5.dp.toPx()
        KeyboardLayout.whiteKeys.forEachIndexed { i, midi ->
            drawRect(
                if (midi in held) Palette.Primary else Color(0xFFB8BFCC),
                Offset(i * w + gap / 2, 0f),
                Size(w - gap, keysHeight),
            )
            if (Math.floorMod(midi, 12) == 0) {
                val label = NoteMath.label(midi, format)
                val layout = measurer.measure("${label.name}${label.octave}", labelStyle)
                drawText(layout, topLeft = Offset(i * w + (w - layout.size.width) / 2, keysHeight + 1.dp.toPx()))
            }
        }
        for (midi in KeyboardLayout.LOWEST..KeyboardLayout.HIGHEST) {
            if (!NoteMath.isBlackKey(midi)) continue
            val bw = KeyboardLayout.BLACK_WIDTH * w
            drawRect(
                if (midi in held) Palette.Primary else BlackKey,
                Offset((KeyboardLayout.blackCenter(midi)) * w - bw / 2, 0f),
                Size(bw, keysHeight * KeyboardLayout.BLACK_DEPTH),
            )
        }
        val frameLeft = first * w
        val frameWidth = visible * w
        drawRect(Palette.Primary.copy(alpha = 0.22f), Offset(frameLeft, 0f), Size(frameWidth, keysHeight))
        drawRect(Palette.Primary, Offset(frameLeft, 0f), Size(frameWidth, keysHeight), style = Stroke(2.dp.toPx()))
    }
}
