package it.michele.diapason.ui.components

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Hearing
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import it.michele.diapason.R
import it.michele.diapason.audio.edit.DetailedWaveform
import it.michele.diapason.audio.player.CutSkipper
import it.michele.diapason.library.Cuts
import it.michele.diapason.library.TrimRange
import it.michele.diapason.ui.theme.Palette
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** What the cut page works on: a song, a take or a recording. */
class CutTarget(
    /** Shown in the title ("Cut · Black and White"). */
    val name: String,
    val file: File,
    /** Where the detailed waveform is kept once worked out. */
    val waveformCache: File,
    val durationMs: Long,
    /** The parts removed now (a soft cut), in the file's time. */
    val removed: List<TrimRange>,
    /** The start and end the app suggests, if any. */
    val suggestion: TrimRange? = null,
    /** Set when the file can be split into new songs or recordings. */
    val split: SplitInfo? = null,
    /** Said before deleting for good, after the usual warning (e.g. what happens to the takes). */
    val forGoodNote: String? = null,
)

/** How pieces are called and named when splitting. */
class SplitInfo(
    /** The pieces become songs (else recordings). */
    val songs: Boolean,
    /** Title each piece starts with. */
    val defaultTitle: String,
    /** Said when the user chooses to delete the original (e.g. "its 3 takes are deleted too"). */
    val deleteNote: String? = null,
)

/**
 * Full-screen page to cut a recording: a big waveform to zoom into, the cursor (where the
 * buttons act), the removed parts (shaded; their edges have round handles to drag), the split
 * points. Playing jumps over the removed parts, so what is heard is the result.
 *
 * [onSave] keeps a soft cut (can be undone), [onCutForGood] removes the parts from the file,
 * [onSplit] makes new songs or recordings from the pieces. While [busy], a cut is being written.
 */
@Composable
fun CutEditor(
    target: CutTarget,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (removed: List<TrimRange>, durationMs: Long) -> Unit,
    onCutForGood: (removed: List<TrimRange>, durationMs: Long) -> Unit,
    onSplit: (removed: List<TrimRange>, splits: List<Long>, titles: List<String>, deleteOriginal: Boolean, durationMs: Long) -> Unit = { _, _, _, _, _ -> },
) {
    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            CutPage(target, busy, onDismiss, onSave, onCutForGood, onSplit)
        }
    }
}

private enum class EdgeKind { START, END, SPLIT }

/** One edge of a removed part (by its index in the list), or a split point. */
private data class EdgeRef(val kind: EdgeKind, val index: Int)

/** Everything the page edits, with undo. */
private class CutState(removed: List<TrimRange>, total: Long) {
    var total by mutableLongStateOf(total)
    var removed by mutableStateOf(Cuts.normalize(removed, total))
    var splits by mutableStateOf(listOf<Long>())
    var cursor by mutableLongStateOf(0L)
    var selected by mutableStateOf<EdgeRef?>(null)
    /** First end of a part being removed ("Remove from here"), waiting for the second. */
    var pendingFrom by mutableStateOf<Long?>(null)
    var viewStart by mutableDoubleStateOf(0.0)
    var viewSpan by mutableDoubleStateOf(total.toDouble().coerceAtLeast(MIN_SPAN_MS))
    private val history = mutableStateListOf<Pair<List<TrimRange>, List<Long>>>()

    val canUndo: Boolean get() = history.isNotEmpty()

    fun checkpoint() {
        history.add(removed to splits)
        if (history.size > 100) history.removeAt(0)
    }

    fun undo() {
        val (r, s) = history.removeAt(history.lastIndex)
        removed = r
        splits = s
        selected = null
        pendingFrom = null
    }

    fun setParts(parts: List<TrimRange>) {
        checkpoint()
        removed = Cuts.normalize(parts, total)
        selected = null
    }

    fun addPart(part: TrimRange) = setParts(removed + part)

    fun removePart(index: Int) = setParts(removed.filterIndexed { i, _ -> i != index })

    fun addSplit(ms: Long) {
        if (ms < SPLIT_GAP_MS || ms > total - SPLIT_GAP_MS || splits.any { abs(it - ms) < SPLIT_GAP_MS }) return
        checkpoint()
        splits = (splits + ms).sorted()
        selected = null
    }

    fun removeSplit(index: Int) {
        checkpoint()
        splits = splits.filterIndexed { i, _ -> i != index }
        selected = null
    }

    fun edgeMs(e: EdgeRef): Long? = when (e.kind) {
        EdgeKind.START -> removed.getOrNull(e.index)?.startMs
        EdgeKind.END -> removed.getOrNull(e.index)?.endMs
        EdgeKind.SPLIT -> splits.getOrNull(e.index)
    }

    /** Moves an edge, without passing its neighbours (so parts never swap or merge while moving). */
    fun moveEdge(e: EdgeRef, to: Long) {
        when (e.kind) {
            EdgeKind.START -> {
                val p = removed.getOrNull(e.index) ?: return
                val min = removed.getOrNull(e.index - 1)?.endMs ?: 0L
                val start = to.coerceIn(min, p.endMs - Cuts.MIN_MS)
                removed = removed.toMutableList().also { it[e.index] = p.copy(startMs = start) }
            }
            EdgeKind.END -> {
                val p = removed.getOrNull(e.index) ?: return
                val max = removed.getOrNull(e.index + 1)?.startMs ?: total
                val end = to.coerceIn(p.startMs + Cuts.MIN_MS, max)
                removed = removed.toMutableList().also { it[e.index] = p.copy(endMs = end) }
            }
            EdgeKind.SPLIT -> {
                if (e.index !in splits.indices) return
                val min = (splits.getOrNull(e.index - 1) ?: 0L) + SPLIT_GAP_MS
                val max = (splits.getOrNull(e.index + 1) ?: total) - SPLIT_GAP_MS
                if (max < min) return
                splits = splits.toMutableList().also { it[e.index] = to.coerceIn(min, max) }
            }
        }
    }

    /** After a drag or a nudge: parts that now touch are joined. */
    fun settle() {
        val joined = Cuts.normalize(removed, total)
        if (joined.size != removed.size) selected = null
        removed = joined
    }

    /** The edges that have a handle (not the very start or end of the file). */
    fun edges(): List<EdgeRef> = buildList {
        removed.forEachIndexed { i, p ->
            if (p.startMs > 0) add(EdgeRef(EdgeKind.START, i))
            if (p.endMs < total) add(EdgeRef(EdgeKind.END, i))
        }
        splits.indices.forEach { add(EdgeRef(EdgeKind.SPLIT, it)) }
    }

    // --- the visible window ---

    fun clampView() {
        viewSpan = viewSpan.coerceIn(MIN_SPAN_MS, max(MIN_SPAN_MS, total.toDouble()))
        viewStart = viewStart.coerceIn(0.0, max(0.0, total - viewSpan))
    }

    fun zoom(factor: Double, anchorMs: Double) {
        val span = (viewSpan / factor).coerceIn(MIN_SPAN_MS, max(MIN_SPAN_MS, total.toDouble()))
        viewStart = anchorMs - (anchorMs - viewStart) * span / viewSpan
        viewSpan = span
        clampView()
    }

    fun fit() {
        viewStart = 0.0
        viewSpan = max(MIN_SPAN_MS, total.toDouble())
    }

    /** Scrolls so [ms] is visible. */
    fun reveal(ms: Long) {
        if (ms < viewStart || ms > viewStart + viewSpan) {
            viewStart = ms - viewSpan / 2
            clampView()
        }
    }

    companion object {
        /** Most zoomed in: two seconds across the screen. */
        const val MIN_SPAN_MS = 2_000.0
        /** Pieces shorter than this cannot be split off. */
        const val SPLIT_GAP_MS = 1_000L
    }
}

@OptIn(UnstableApi::class)
private fun editorPlayer(context: Context, file: File): ExoPlayer {
    // Like the song player: FFmpeg for formats Android lacks, and for every FLAC (some phones'
    // decoders play no sound). MP3s are indexed while read, so a jump lands exactly where asked.
    val renderers = DefaultRenderersFactory(context)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setMediaCodecSelector { mime, secure, tunneling ->
            if (mime == MimeTypes.AUDIO_FLAC) emptyList() else MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
        }
    val extractors = DefaultExtractorsFactory().setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
    return ExoPlayer.Builder(context, renderers, DefaultMediaSourceFactory(context, extractors))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .build()
        .apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
        }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CutPage(
    target: CutTarget,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (List<TrimRange>, Long) -> Unit,
    onCutForGood: (List<TrimRange>, Long) -> Unit,
    onSplit: (List<TrimRange>, List<Long>, List<String>, Boolean, Long) -> Unit,
) {
    val context = LocalContext.current
    val state = remember { CutState(target.removed, target.durationMs) }
    var wave by remember { mutableStateOf<DetailedWaveform?>(null) }
    var waveFailed by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var confirmForGood by remember { mutableStateOf(false) }
    var splitting by remember { mutableStateOf(false) }

    LaunchedEffect(target.file) {
        val w = DetailedWaveform.load(target.file, target.waveformCache, target.durationMs) { progress = it }
        if (w == null) {
            waveFailed = true
        } else {
            wave = w
            // The decoded length is the exact one.
            if (w.durationMs > 0 && (state.total == 0L || abs(state.total - w.durationMs) > 200)) {
                state.total = w.durationMs
                state.removed = Cuts.normalize(state.removed, w.durationMs)
                state.fit()
            }
        }
    }

    // --- playing: jumps over the removed parts, so the result is heard ---
    val player = remember { editorPlayer(context, target.file) }
    val skipper = remember(player) { CutSkipper(player) }
    var playing by remember { mutableStateOf(false) }
    /** "Hear the cut" stops a little after the join. */
    var stopAt by remember { mutableStateOf<Long?>(null) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) player.pause()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(state.removed) { skipper.set(state.removed) }
    LaunchedEffect(player) {
        while (true) {
            withFrameNanos { }
            if (state.total == 0L && player.duration != C.TIME_UNSET && player.duration > 0) {
                state.total = player.duration
                state.fit()
            }
            if (player.isPlaying) {
                val pos = player.currentPosition
                state.cursor = pos
                stopAt?.let { if (pos >= it) { player.pause(); stopAt = null } }
                // The view follows the cursor.
                if (pos > state.viewStart + state.viewSpan * 0.92 || pos < state.viewStart) {
                    state.viewStart = pos - state.viewSpan * 0.1
                    state.clampView()
                }
            }
        }
    }
    fun play(from: Long, until: Long? = null) {
        state.cursor = from.coerceIn(0, state.total)
        stopAt = until
        player.seekTo(state.cursor)
        player.play()
    }
    fun togglePlay() {
        if (playing) player.pause() else play(if (state.cursor >= state.total - 200) 0 else state.cursor)
    }
    /** Plays across the selected edge: a little before, the join, a little after. */
    fun hearSelected() {
        val e = state.selected ?: return
        val lead = 2_500L
        if (e.kind == EdgeKind.SPLIT) {
            val at = state.edgeMs(e) ?: return
            play(at - lead, at + lead)
            return
        }
        val part = state.removed.getOrNull(e.index) ?: return
        when {
            part.startMs == 0L -> play(part.endMs, part.endMs + 3_000)
            part.endMs >= state.total -> play(part.startMs - 3_000)
            else -> play(part.startMs - lead, part.endMs + lead)
        }
    }
    /** The nudge buttons move the selected edge, or else the cursor. */
    fun nudge(delta: Long) {
        val e = state.selected
        if (e != null) {
            val at = state.edgeMs(e) ?: return
            state.checkpoint()
            state.moveEdge(e, at + delta)
            state.settle()
            state.edgeMs(e)?.let { state.reveal(it) }
        } else {
            state.cursor = (state.cursor + delta).coerceIn(0, state.total)
            state.reveal(state.cursor)
            if (playing) player.seekTo(state.cursor)
        }
    }

    val total = state.total
    val ready = total > 0 && !busy

    Column(Modifier.fillMaxSize()) {
        // Top bar.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onDismiss, enabled = !busy) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_cancel))
            }
            Text(
                stringResource(R.string.cut_title, target.name),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = state::undo, enabled = state.canUndo && !busy) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.cut_undo))
            }
        }

        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            when {
                wave == null && !waveFailed -> {
                    Text(stringResource(R.string.cut_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                }
                waveFailed -> Text(stringResource(R.string.cut_no_waveform), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Overview(state, wave)
            Spacer(Modifier.height(10.dp))

            // Where the cursor is, and the selected edge.
            Row(verticalAlignment = Alignment.Bottom) {
                Text(formatTimePrecise(state.cursor), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp))
                val sel = state.selected?.let { state.edgeMs(it) }
                Text(
                    if (sel != null) stringResource(R.string.cut_selected_edge, formatTimePrecise(sel)) else stringResource(R.string.cut_cursor),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (sel != null) Palette.Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            Spacer(Modifier.height(4.dp))
            MainWave(state, wave, enabled = ready) { if (playing) player.seekTo(it) }
            Row {
                Text(formatTimePrecise(state.viewStart.toLong()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                Text(formatTimePrecise((state.viewStart + state.viewSpan).toLong().coerceAtMost(total)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            // Zoom and play.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { state.zoom(0.5, state.viewStart + state.viewSpan / 2) }, enabled = ready) {
                    Icon(Icons.Outlined.ZoomOut, contentDescription = stringResource(R.string.cut_zoom_out))
                }
                IconButton(onClick = state::fit, enabled = ready) {
                    Icon(Icons.Outlined.ZoomOutMap, contentDescription = stringResource(R.string.cut_zoom_fit))
                }
                IconButton(onClick = {
                    val c = state.cursor.toDouble()
                    state.zoom(2.0, if (c >= state.viewStart && c <= state.viewStart + state.viewSpan) c else state.viewStart + state.viewSpan / 2)
                }, enabled = ready) {
                    Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.cut_zoom_in))
                }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = ::hearSelected, enabled = ready && state.selected != null, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    Icon(Icons.Outlined.Hearing, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.cut_hear))
                }
                Spacer(Modifier.width(8.dp))
                FilledIconButton(onClick = ::togglePlay, enabled = ready) {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (playing) R.string.cut_pause else R.string.cut_play),
                    )
                }
            }

            // Fine moves.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                listOf(-1_000L to "−1 s", -100L to "−0.1 s", 100L to "+0.1 s", 1_000L to "+1 s").forEach { (delta, label) ->
                    OutlinedButton(
                        onClick = { nudge(delta) },
                        enabled = ready,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.weight(1f),
                    ) { Text(label, maxLines = 1) }
                }
            }
            Text(
                stringResource(if (state.selected != null) R.string.cut_nudge_edge else R.string.cut_nudge_cursor),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(10.dp))

            // What to do at the cursor.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                AssistChip(onClick = { state.addPart(TrimRange(0, state.cursor)) }, enabled = ready && state.cursor > 0, label = { Text(stringResource(R.string.cut_start_here)) })
                AssistChip(onClick = { state.addPart(TrimRange(state.cursor, total)) }, enabled = ready && state.cursor < total, label = { Text(stringResource(R.string.cut_end_here)) })
                val pending = state.pendingFrom
                if (pending == null) {
                    AssistChip(onClick = { state.pendingFrom = state.cursor }, enabled = ready, label = { Text(stringResource(R.string.cut_remove_from)) })
                } else {
                    AssistChip(
                        onClick = {
                            state.addPart(TrimRange(minOf(pending, state.cursor), maxOf(pending, state.cursor)))
                            state.pendingFrom = null
                        },
                        enabled = ready && abs(state.cursor - pending) >= Cuts.MIN_MS,
                        label = { Text(stringResource(R.string.cut_remove_to, formatTimePrecise(pending)), fontWeight = FontWeight.Bold) },
                        trailingIcon = {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.common_cancel),
                                modifier = Modifier.size(18.dp).clickable { state.pendingFrom = null },
                            )
                        },
                    )
                }
                if (target.split != null) {
                    AssistChip(
                        onClick = { state.addSplit(state.cursor) },
                        enabled = ready,
                        label = { Text(stringResource(R.string.cut_split_here)) },
                        leadingIcon = { Icon(Icons.Outlined.ContentCut, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    )
                }
                target.suggestion?.let { s ->
                    AssistChip(
                        onClick = {
                            val middle = state.removed.filter { it.startMs > 0 && it.endMs < total }
                            state.setParts(Cuts.removed(s.startMs, s.endMs, middle, total))
                        },
                        enabled = ready,
                        label = { Text(stringResource(R.string.trim_suggested)) },
                    )
                }
                AssistChip(
                    onClick = {
                        state.checkpoint()
                        state.removed = emptyList()
                        state.splits = emptyList()
                        state.selected = null
                    },
                    enabled = ready && (state.removed.isNotEmpty() || state.splits.isNotEmpty()),
                    label = { Text(stringResource(R.string.cut_keep_all)) },
                )
            }
            Text(stringResource(R.string.cut_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))

            // The removed parts and split points, one chip each.
            if (state.removed.isNotEmpty()) {
                Text(
                    stringResource(R.string.cut_removed_total, formatTime(Cuts.length(state.removed))),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.removed.forEachIndexed { i, part ->
                        val edge = if (part.startMs > 0) EdgeRef(EdgeKind.START, i) else EdgeRef(EdgeKind.END, i)
                        InputChip(
                            selected = state.selected?.let { it.kind != EdgeKind.SPLIT && it.index == i } == true,
                            onClick = {
                                state.selected = edge.takeIf { part.startMs > 0 || part.endMs < total }
                                state.edgeMs(edge)?.let { state.reveal(it) }
                            },
                            enabled = ready,
                            label = { Text(stringResource(R.string.cut_part, formatTimePrecise(part.startMs), formatTimePrecise(part.endMs))) },
                            trailingIcon = {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.cut_restore),
                                    modifier = Modifier.size(18.dp).clickable(enabled = ready) { state.removePart(i) },
                                )
                            },
                        )
                    }
                }
            }
            if (state.splits.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.splits.forEachIndexed { i, at ->
                        InputChip(
                            selected = state.selected == EdgeRef(EdgeKind.SPLIT, i),
                            onClick = {
                                state.selected = EdgeRef(EdgeKind.SPLIT, i)
                                state.reveal(at)
                            },
                            enabled = ready,
                            label = { Text(stringResource(R.string.cut_split_at, formatTimePrecise(at))) },
                            leadingIcon = { Icon(Icons.Outlined.ContentCut, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            trailingIcon = {
                                Icon(
                                    Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.cut_restore),
                                    modifier = Modifier.size(18.dp).clickable(enabled = ready) { state.removeSplit(i) },
                                )
                            },
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        // Saving.
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                if (busy) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.cut_working))
                    }
                } else if (state.splits.isNotEmpty()) {
                    Text(stringResource(if (target.split?.songs == true) R.string.cut_split_hint_songs else R.string.cut_split_hint_recordings), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(6.dp))
                    Button(onClick = { splitting = true }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.cut_split_button, state.splits.size + 1))
                    }
                } else {
                    Text(stringResource(R.string.cut_save_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        // Long in some languages ("Supprimer définitivement"): it may take two lines.
                        OutlinedButton(
                            onClick = { confirmForGood = true },
                            enabled = ready && state.removed.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                stringResource(R.string.cut_for_good),
                                color = if (ready && state.removed.isNotEmpty()) MaterialTheme.colorScheme.error else Color.Unspecified,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                            )
                        }
                        Button(onClick = { player.pause(); onSave(state.removed, total) }, enabled = ready, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.common_save), maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    if (confirmForGood) {
        val message = stringResource(R.string.cut_for_good_message, formatTime(Cuts.length(state.removed))) +
            (target.forGoodNote?.let { "\n\n$it" } ?: "")
        ConfirmDialog(
            title = stringResource(R.string.cut_for_good_title),
            message = message,
            confirmText = stringResource(R.string.cut_for_good),
            onDismiss = { confirmForGood = false },
            onConfirm = {
                confirmForGood = false
                player.pause()
                onCutForGood(state.removed, total)
            },
        )
    }
    if (splitting) {
        val info = target.split!!
        SplitDialog(
            pieces = Cuts.pieces(state.splits, total),
            removed = state.removed,
            info = info,
            onDismiss = { splitting = false },
            onConfirm = { titles, deleteOriginal ->
                splitting = false
                player.pause()
                onSplit(state.removed, state.splits, titles, deleteOriginal, total)
            },
        )
    }
}

/** The whole file, small, with the part shown below boxed: tap or drag to move there. */
@Composable
private fun Overview(state: CutState, wave: DetailedWaveform?) {
    val bars = 300
    val coarse = remember(wave) { wave?.let { w -> FloatArray(bars) { i -> w.peak(i * w.durationMs.toDouble() / bars, (i + 1) * w.durationMs.toDouble() / bars) } } }
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun go(x: Float) {
                        val total = state.total
                        if (total <= 0) return
                        state.viewStart = (x / size.width) * total - state.viewSpan / 2
                        state.clampView()
                    }
                    go(down.position.x)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.pressed } ?: break
                        go(change.position.x)
                        change.consume()
                    }
                }
            },
    ) {
        val total = state.total.toFloat()
        if (total <= 0f) return@Canvas
        val w = size.width
        val h = size.height
        val step = w / bars
        coarse?.forEachIndexed { i, p ->
            val t = (i + 0.5f) / bars * total
            val skipped = Cuts.isRemoved(t.toLong(), state.removed)
            val bh = max(1f, p * h)
            drawRect(if (skipped) outline else primary.copy(alpha = 0.7f), Offset(i * step, (h - bh) / 2), Size(max(1f, step * 0.8f), bh))
        }
        state.splits.forEach { s -> drawLine(Palette.Accent, Offset(s / total * w, 0f), Offset(s / total * w, h), strokeWidth = 2f) }
        val x0 = (state.viewStart / total * w).toFloat()
        val x1 = ((state.viewStart + state.viewSpan) / total * w).toFloat()
        drawRect(Color.White, Offset(x0, 1f), Size(max(3f, x1 - x0), h - 2f), style = Stroke(width = 2f))
        val cx = state.cursor / total * w
        drawLine(Color.White, Offset(cx, 0f), Offset(cx, h), strokeWidth = 1.5f)
    }
}

/**
 * The zoomed waveform. Tap: cursor there (or select the edge whose handle is tapped). Drag a
 * handle: move that edge. Drag elsewhere: scroll. Two fingers: zoom.
 */
@Composable
private fun MainWave(state: CutState, wave: DetailedWaveform?, enabled: Boolean, onCursorMoved: (Long) -> Unit) {
    val density = LocalDensity.current
    val handleZone = with(density) { 26.dp.toPx() }
    val grabDistance = with(density) { 22.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary
    val dim = MaterialTheme.colorScheme.outline
    val surface = MaterialTheme.colorScheme.surfaceContainerLow
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(190.dp)
            .background(surface)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val width = size.width.toFloat()
                    fun msAt(x: Float) = (state.viewStart + x / width * state.viewSpan).roundToLong().coerceIn(0, state.total)
                    fun xOf(ms: Long) = ((ms - state.viewStart) / state.viewSpan * width).toFloat()
                    val grabbed = state.edges()
                        .map { it to abs(xOf(state.edgeMs(it) ?: 0L) - down.position.x) }
                        .filter { it.second <= grabDistance }
                        .minByOrNull { it.second }?.first
                    var dragging = false
                    var zooming = false
                    var moved = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size >= 2) {
                            zooming = true
                            val zoom = event.calculateZoom()
                            val centroid = event.calculateCentroid(useCurrent = true)
                            val anchor = state.viewStart + centroid.x / width * state.viewSpan
                            if (zoom != 1f) state.zoom(zoom.toDouble(), anchor)
                            state.viewStart -= event.calculatePan().x / width * state.viewSpan
                            state.clampView()
                            event.changes.forEach { it.consume() }
                        } else if (!zooming) {
                            val change = pressed[0]
                            moved += change.positionChange().x
                            if (!dragging && abs(moved) > viewConfiguration.touchSlop) {
                                dragging = true
                                if (grabbed != null) {
                                    state.checkpoint()
                                    state.selected = grabbed
                                }
                            }
                            if (dragging) {
                                if (grabbed != null) {
                                    state.moveEdge(grabbed, msAt(change.position.x))
                                } else {
                                    state.viewStart -= change.positionChange().x / width * state.viewSpan
                                    state.clampView()
                                }
                                change.consume()
                            }
                        }
                    }
                    when {
                        dragging && grabbed != null -> state.settle()
                        !dragging && !zooming && grabbed != null -> state.selected = grabbed
                        !dragging && !zooming -> {
                            state.selected = null
                            state.cursor = msAt(down.position.x)
                            onCursorMoved(state.cursor)
                        }
                    }
                }
            },
    ) {
        val total = state.total
        if (total <= 0) return@Canvas
        val w = size.width
        val waveH = size.height - handleZone
        val mid = waveH / 2
        fun xOf(ms: Double) = ((ms - state.viewStart) / state.viewSpan * w).toFloat()
        fun msAt(x: Float) = state.viewStart + x / w * state.viewSpan

        // Removed parts, shaded.
        state.removed.forEach { p ->
            val x0 = xOf(p.startMs.toDouble()).coerceIn(0f, w)
            val x1 = xOf(p.endMs.toDouble()).coerceIn(0f, w)
            if (x1 > x0) drawRect(Palette.Bad.copy(alpha = 0.13f), Offset(x0, 0f), Size(x1 - x0, waveH))
        }
        // The sound: one bar every 2 dp.
        val step = 2.dp.toPx()
        var x = 0f
        while (x < w) {
            val t0 = msAt(x)
            val t1 = msAt(x + step)
            val peak = wave?.peak(t0, t1) ?: 0.04f
            val bh = max(1.5f, peak * (waveH - 8f))
            val skipped = Cuts.isRemoved(((t0 + t1) / 2).toLong(), state.removed)
            drawRect(if (skipped) dim else primary, Offset(x, mid - bh / 2), Size(step * 0.65f, bh))
            x += step
        }
        // Where a part to remove starts (waiting for "…to here").
        state.pendingFrom?.let { p ->
            val px = xOf(p.toDouble())
            drawLine(Palette.Bad, Offset(px, 0f), Offset(px, waveH), strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)))
        }
        // Split points.
        state.splits.forEach { s ->
            val sx = xOf(s.toDouble())
            drawLine(Palette.Accent, Offset(sx, 0f), Offset(sx, waveH), strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 8f)))
        }
        // Handles of the edges.
        val handleY = waveH + handleZone / 2
        state.edges().forEach { e ->
            val ex = xOf((state.edgeMs(e) ?: return@forEach).toDouble())
            if (ex < -20f || ex > w + 20f) return@forEach
            val color = if (e.kind == EdgeKind.SPLIT) Palette.Accent else Palette.Bad
            drawLine(color.copy(alpha = 0.8f), Offset(ex, 0f), Offset(ex, handleY), strokeWidth = 1.5.dp.toPx())
            val selected = state.selected == e
            drawCircle(if (selected) color else surface, radius = 9.dp.toPx(), center = Offset(ex, handleY))
            drawCircle(color, radius = 9.dp.toPx(), center = Offset(ex, handleY), style = Stroke(width = 2.dp.toPx()))
        }
        // The cursor.
        val cx = xOf(state.cursor.toDouble())
        drawLine(Color.White, Offset(cx, 0f), Offset(cx, waveH), strokeWidth = 2.dp.toPx())
    }
}

/** Names of the pieces, and whether the original goes. */
@Composable
private fun SplitDialog(
    pieces: List<TrimRange>,
    removed: List<TrimRange>,
    info: SplitInfo,
    onDismiss: () -> Unit,
    onConfirm: (titles: List<String>, deleteOriginal: Boolean) -> Unit,
) {
    val titles = remember { mutableStateListOf(*Array(pieces.size) { info.defaultTitle }) }
    var deleteOriginal by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(if (info.songs) R.plurals.cut_split_title_songs else R.plurals.cut_split_title_recordings, pieces.size, pieces.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                pieces.forEachIndexed { i, piece ->
                    val kept = Cuts.length(Cuts.keptIn(piece, removed))
                    Text(
                        stringResource(R.string.cut_piece, i + 1, formatTime(piece.startMs), formatTime(piece.endMs), formatTime(kept)),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (kept == 0L) {
                        Text(stringResource(R.string.cut_piece_empty), style = MaterialTheme.typography.bodySmall)
                    } else {
                        OutlinedTextField(
                            value = titles[i],
                            onValueChange = { titles[i] = it },
                            label = { Text(stringResource(R.string.cut_piece_title)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { deleteOriginal = !deleteOriginal }) {
                    Checkbox(checked = deleteOriginal, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp, top = 8.dp, bottom = 8.dp))
                    Text(stringResource(R.string.cut_delete_original))
                }
                if (deleteOriginal && info.deleteNote != null) {
                    Text(info.deleteNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(titles.toList(), deleteOriginal) }) { Text(stringResource(R.string.cut_split_confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}
