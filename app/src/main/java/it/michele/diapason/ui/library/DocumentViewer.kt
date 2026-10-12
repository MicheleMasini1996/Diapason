package it.michele.diapason.ui.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.formatTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Pages of a PDF, drawn on demand with Android's built-in renderer (nothing extra to install).
 * The renderer can open one page at a time, hence the lock.
 */
private class PdfPages(file: File) : AutoCloseable {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(descriptor)
    private val lock = Mutex()
    @Volatile private var closed = false
    val count: Int = renderer.pageCount
    /** Height / width of each page, to lay the list out before pages are drawn. */
    val ratios: List<Float> = (0 until count).map { i -> renderer.openPage(i).use { it.height.toFloat() / it.width } }

    /** Null if the reader was closed meanwhile (the user left the page). */
    suspend fun render(index: Int, widthPx: Int): Bitmap? = lock.withLock {
        if (closed) return@withLock null
        withContext(Dispatchers.IO) {
            renderer.openPage(index).use { page ->
                val height = (widthPx * page.height.toFloat() / page.width).roundToInt()
                Bitmap.createBitmap(widthPx, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    bitmap.eraseColor(android.graphics.Color.WHITE) // PDFs are drawn on transparent pages
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    /** Closes after any page being drawn has finished (closing mid-draw would crash). */
    override fun close() {
        closed = true
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock {
                renderer.close()
                descriptor.close()
            }
        }
    }
}

/** Inverts colours: white pages become dark, easier on the eyes on a dark stage. */
private val INVERT = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

/**
 * Full-screen reader for lyrics and chords: pinch to zoom, optional auto-scroll, and a small
 * player bar ([transport]) so the song or recording can play while reading.
 */
@Composable
fun DocumentViewer(
    document: SongDocument,
    file: File,
    onBack: () -> Unit,
    onScrollSpeed: (Float) -> Unit,
    transport: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    KeepScreenOn(true)
    val listState = rememberLazyListState()
    var zoom by remember { mutableFloatStateOf(1f) }
    var inverted by remember { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(false) }
    var speed by remember(document.id) { mutableFloatStateOf(document.scrollSpeed) }
    val transform = rememberTransformableState { _: Offset, change: Float, _: Offset, _: Float -> zoom = (zoom * change).coerceIn(1f, 4f) }

    val pdf by produceState<PdfPages?>(null, file) {
        value = if (document.isPdf) withContext(Dispatchers.IO) { runCatching { PdfPages(file) }.getOrNull() } else null
    }
    // Capture the instance: reading `pdf` inside onDispose would see the newer value.
    val pages = pdf
    DisposableEffect(pages) { onDispose { pages?.close() } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.docs_back)) }
            Text(document.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FilledTonalIconToggleButton(checked = inverted, onCheckedChange = { inverted = it }) {
                Icon(Icons.Outlined.InvertColors, contentDescription = stringResource(R.string.docs_invert))
            }
            FilledTonalIconToggleButton(checked = autoScroll, onCheckedChange = { autoScroll = it }) {
                Icon(Icons.Outlined.KeyboardDoubleArrowDown, contentDescription = stringResource(R.string.docs_auto_scroll))
            }
        }
        if (autoScroll) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.docs_speed), style = MaterialTheme.typography.bodySmall)
                IconButton(onClick = { speed = (speed - 0.25f).coerceAtLeast(0.25f); onScrollSpeed(speed) }) {
                    Icon(Icons.Outlined.Remove, contentDescription = stringResource(R.string.docs_slower))
                }
                Text("%.2f×".format(speed), style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(56.dp))
                IconButton(onClick = { speed = (speed + 0.25f).coerceAtMost(6f); onScrollSpeed(speed) }) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.docs_faster))
                }
            }
        }

        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // Two fingers zoom; one finger still scrolls the pages.
                .transformable(transform, canPan = { false }),
        ) {
            val viewportHeight = constraints.maxHeight
            // Auto-scroll: "1×" moves one screen height per minute.
            LaunchedEffect(autoScroll, speed, viewportHeight) {
                if (!autoScroll) return@LaunchedEffect
                var last = 0L
                var pendingScroll = 0f // fractions of a pixel left over between frames
                while (true) {
                    withFrameNanos { now ->
                        if (last != 0L) {
                            val seconds = (now - last) / 1e9f
                            last = now
                            pendingScroll += viewportHeight * speed / 60f * seconds
                        } else {
                            last = now
                        }
                    }
                    if (pendingScroll >= 1f) {
                        val step = pendingScroll
                        pendingScroll = 0f
                        listState.scrollBy(step)
                    }
                }
            }
            val pageWidth = maxWidth * zoom
            // Pages are drawn at most at about twice the screen width (≈ 25 MB each); beyond
            // that the picture is enlarged, so memory stays bounded however far you zoom.
            val widthPx = with(LocalDensity.current) { minOf(pageWidth, maxWidth * 2).roundToPx() }
            Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState())) {
                if (document.isPdf) {
                    val pages = pdf
                    if (pages == null) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    } else {
                        LazyColumn(state = listState, modifier = Modifier.width(pageWidth), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(pages.count) { index -> PdfPage(pages, index, widthPx, if (inverted) INVERT else null) }
                        }
                    }
                } else {
                    LazyColumn(state = listState, modifier = Modifier.width(pageWidth)) {
                        item { Picture(file, widthPx, if (inverted) INVERT else null) }
                    }
                }
            }
        }
        transport()
    }
}

@Composable
private fun PdfPage(pages: PdfPages, index: Int, widthPx: Int, filter: ColorFilter?) {
    // Re-draw at the new width only after zooming settles, in steps, to keep it cheap.
    val bucket = (widthPx / 256 + 1) * 256
    val bitmap by produceState<Bitmap?>(null, pages, index, bucket) { value = pages.render(index, bucket) }
    val ratio = pages.ratios[index]
    Box(Modifier.fillMaxWidth().aspectRatio(1f / ratio).background(Color.White)) {
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillWidth, colorFilter = filter, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun Picture(file: File, widthPx: Int, filter: ColorFilter?) {
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) {
            // Decode at a reduced size: a phone photo can be 12+ megapixels.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= widthPx * 2) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
    val b = bitmap
    if (b == null) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.75f)) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
    } else {
        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillWidth, colorFilter = filter, modifier = Modifier.fillMaxWidth())
    }
}

/** The library player (slowed down, in a loop…) under the document. */
@Composable
fun SongMiniTransport(engine: PlayerEngine) {
    val state by engine.state.collectAsStateWithLifecycle()
    if (state.songId == null) return
    MiniTransport(
        isPlaying = state.isPlaying,
        positionMs = { engine.positionMs },
        durationMs = state.durationMs,
        onTogglePlay = engine::togglePlay,
        onBack5 = { engine.seekBy(-5_000) },
        extra = "${(state.speed * 100).roundToInt()}%",
    )
}

/** Play/pause, back 5 s and the time, so the audio can be controlled without leaving the page. */
@Composable
fun MiniTransport(
    isPlaying: Boolean,
    positionMs: () -> Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onBack5: () -> Unit,
    extra: String? = null,
) {
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame.longValue = it } }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            IconButton(onClick = onBack5) { Icon(Icons.Outlined.Replay5, contentDescription = stringResource(R.string.docs_back5)) }
            FilledIconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(),
            ) {
                Icon(
                    if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (isPlaying) R.string.docs_pause else R.string.docs_play),
                )
            }
            Text(
                run { frame.longValue; "${formatTime(positionMs())} / ${formatTime(durationMs)}" },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp).weight(1f),
            )
            if (extra != null) {
                Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
