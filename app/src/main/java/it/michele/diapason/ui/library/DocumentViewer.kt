package it.michele.diapason.ui.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.InvertColors
import androidx.compose.material.icons.outlined.KeyboardDoubleArrowDown
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Replay5
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.michele.diapason.R
import it.michele.diapason.audio.player.PlayerEngine
import it.michele.diapason.library.SongDocument
import it.michele.diapason.ui.components.KeepScreenOn
import it.michele.diapason.ui.components.formatTime
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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

    /** Where the writing is across each page (see [writtenAcross]), once looked for. */
    private val written = HashMap<Int, ClosedFloatingPointRange<Float>?>()

    /**
     * Where the writing is, for [index] or, in a short document, for all its pages: so the next
     * page is not cut when it has longer lines. Looked for on small pictures: they are enough.
     */
    suspend fun writing(index: Int): ClosedFloatingPointRange<Float>? {
        val found = (if (count <= FEW_PAGES) 0 until count else index..index).mapNotNull { i ->
            written.getOrPut(i) { render(i, WRITING_WIDTH)?.let { withContext(Dispatchers.Default) { it.writtenAcross() } } }
        }
        return if (found.isEmpty()) null else found.minOf { it.start }..found.maxOf { it.endInclusive }
    }

    /** Null if the reader was closed meanwhile (the user left the page). */
    suspend fun render(index: Int, widthPx: Int): Bitmap? = lock.withLock {
        if (closed) return@withLock null
        withContext(Dispatchers.IO) { renderer.openPage(index).use { it.draw(widthPx) } }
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

private fun PdfRenderer.Page.draw(widthPx: Int): Bitmap =
    Bitmap.createBitmap(widthPx, (widthPx * height.toFloat() / width).roundToInt(), Bitmap.Config.ARGB_8888).also { bitmap ->
        bitmap.eraseColor(android.graphics.Color.WHITE) // PDFs are drawn on transparent pages
        render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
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

/** How enlarged the document is and which part of it is on the screen; up and down, [list] says it. */
private class SheetState(val list: LazyListState, zoom: Float, left: Float) {
    var zoom by mutableFloatStateOf(zoom)
        private set

    /** Where the screen starts across the page, as a share of the page's width. */
    var left by mutableFloatStateOf(left)
        private set

    val view get() = SheetView(zoom, left, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset.toFloat())

    fun show(view: SheetView) {
        zoom = view.zoom
        left = view.left
        list.requestScrollToItem(view.page, view.offset.roundToInt())
    }
}

/**
 * Full-screen reader for lyrics and chords. Two fingers enlarge the page around the point between
 * them, one finger moves it in any direction; a double tap or the lens fills the screen with the
 * writing, and then shows the whole page again. There is an optional auto-scroll, and a small
 * player bar ([transport]) so the song or recording can play while reading.
 */
@Composable
fun DocumentViewer(
    document: SongDocument,
    file: File,
    onBack: () -> Unit,
    onScrollSpeed: (Float) -> Unit,
    /** The user enlarged or moved the page: kept with the document, so it opens the same way next time. */
    onZoom: (zoom: Float, left: Float) -> Unit,
    transport: @Composable () -> Unit,
) {
    BackHandler(onBack = onBack)
    KeepScreenOn(true)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val sheet = remember(document.id) { SheetState(listState, document.zoom, document.left) }
    val enlarged by remember(sheet) { derivedStateOf { sheet.zoom > 1f } }
    var inverted by remember { mutableStateOf(false) }
    var autoScroll by remember { mutableStateOf(false) }
    var speed by remember(document.id) { mutableFloatStateOf(document.scrollSpeed) }
    var screen by remember { mutableStateOf(IntSize.Zero) }

    val pdf by produceState<PdfPages?>(null, file) {
        value = if (document.isPdf) withContext(Dispatchers.IO) { runCatching { PdfPages(file) }.getOrNull() } else null
    }
    // Capture the instance: reading `pdf` inside onDispose would see the newer value.
    val pages = pdf
    DisposableEffect(pages) { onDispose { pages?.close() } }
    val picture by produceState<Bitmap?>(null, file) {
        if (!document.isPdf) value = withContext(Dispatchers.IO) { loadPicture(file) }
    }
    val gap = with(LocalDensity.current) { PAGE_GAP.roundToPx() }
    val places = remember(pages, picture, gap, screen) {
        val ratios = pages?.ratios ?: picture?.let { listOf(it.height.toFloat() / it.width) }
        if (ratios.isNullOrEmpty() || screen.width == 0) null else SheetPlaces(ratios, gap, screen.width, screen.height)
    }

    // Once the page stops growing, it is drawn again at its new size and its zoom is kept.
    var drawnZoom by remember(document.id) { mutableFloatStateOf(document.zoom) }
    val keepZoom by rememberUpdatedState(onZoom)
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.zoom to sheet.left }
            // Moved up or down only: the rest is rounding, not worth saving.
            .distinctUntilChanged { a, b -> a.first == b.first && abs(a.second - b.second) < 0.0001f }
            .drop(1)
            .collectLatest { (zoom, left) ->
                delay(SETTLED_MS)
                drawnZoom = zoom
                keepZoom(zoom, left)
            }
    }

    /** The page moving by itself: growing after a double tap, or sliding on after a finger left it. */
    var moving by remember { mutableStateOf<Job?>(null) }

    /** Fills the screen with the writing, or shows the whole page again; what is at [at] stays at its height. */
    fun enlargeOrWhole(at: Offset) {
        val where = places ?: return
        moving?.cancel()
        moving = scope.launch {
            val from = sheet.view
            val point = where.pointAt(from, at.x, at.y)
            var zoom = 1f
            var x = point.across * screen.width
            if (!enlarged) {
                val writing = pages?.writing(point.page)
                val left = (writing?.start ?: 0f) - WRITING_MARGIN
                zoom = (1 / ((writing?.endInclusive ?: 1f) + WRITING_MARGIN - left)).coerceAtMost(MAX_ZOOM)
                x = (point.across - left) * where.width(zoom)
                // The writing is already about as wide as the screen (or it is a photo): just larger.
                if (zoom < 1.15f) {
                    zoom = 2f
                    x = at.x
                }
            }
            animate(0f, 1f, animationSpec = tween(250)) { t, _ ->
                sheet.show(where.viewWith(point, at.x + (x - at.x) * t, at.y, from.zoom * (zoom / from.zoom).pow(t)))
            }
            sheet.show(where.viewWith(point, x, at.y, zoom)) // exactly there, with no rounding left
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.docs_back)) }
            Text(document.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            FilledTonalIconToggleButton(checked = enlarged, onCheckedChange = { enlargeOrWhole(Offset.Zero) }) {
                Icon(if (enlarged) Icons.Outlined.ZoomOut else Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.docs_enlarge))
            }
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

        var touched by remember { mutableStateOf(false) }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { screen = it }) {
            // Auto-scroll: "1×" moves one screen height per minute.
            LaunchedEffect(autoScroll, speed, screen.height) {
                if (!autoScroll) return@LaunchedEffect
                var last = 0L
                var pendingScroll = 0f // fractions of a pixel left over between frames
                while (true) {
                    withFrameNanos { now ->
                        // It waits while the user moves the page, then goes on from there.
                        if (last != 0L && !touched && !listState.isScrollInProgress && moving?.isActive != true) {
                            pendingScroll += screen.height * speed / 60f * ((now - last) / 1e9f)
                        }
                        last = now
                    }
                    if (pendingScroll >= 1f) {
                        // Not scrollBy: a finger on the page would end this loop for good.
                        listState.dispatchRawDelta(pendingScroll)
                        pendingScroll = 0f
                    }
                }
            }
            if (places == null) {
                CircularProgressIndicator(Modifier.align(Alignment.Center))
            } else {
                /** Shows the page with [point] at [at]; tells what is there now, another point if an edge stopped the page. */
                fun carry(point: SheetPoint, at: Offset, zoom: Float): SheetPoint {
                    val view = places.viewWith(point, at.x, at.y, (sheet.zoom * zoom).coerceIn(1f, MAX_ZOOM))
                    sheet.show(view)
                    return if (view.stopped) places.pointAt(view, at.x, at.y) else point
                }
                val decay = rememberSplineBasedDecay<Offset>()
                val widthPx = places.width(drawnZoom)
                val filter = if (inverted) INVERT else null
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(PAGE_GAP),
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(sheet, places) {
                            fingers(
                                canMove = { enlarged },
                                onTouch = {
                                    touched = it
                                    if (it) moving?.cancel()
                                    // Nearly the whole page is meant as the whole page.
                                    else if (enlarged && sheet.zoom < 1.05f) sheet.show(places.viewWith(places.pointAt(sheet.view, 0f, 0f), 0f, 0f, 1f))
                                },
                                pointAt = { places.pointAt(sheet.view, it.x, it.y) },
                                carry = ::carry,
                                onSlide = { from, at, speed ->
                                    moving = scope.launch {
                                        var point = from
                                        AnimationState(Offset.VectorConverter, Offset.Zero, Offset(speed.x, speed.y)).animateDecay(decay) {
                                            point = carry(point, at + value, 1f)
                                        }
                                    }
                                },
                            )
                        }
                        .pointerInput(places) { detectTapGestures(onDoubleTap = ::enlargeOrWhole) }
                        // As wide as the enlarged page, moved so that the screen starts at its left.
                        .layout { page, constraints ->
                            val width = places.width(sheet.zoom)
                            val placed = page.measure(constraints.copy(minWidth = width, maxWidth = width))
                            layout(constraints.maxWidth, placed.height) { placed.place(-(sheet.left * width).roundToInt(), 0) }
                        },
                ) {
                    if (pages != null) {
                        items(pages.count) { index -> PdfPage(pages, index, widthPx, filter) }
                    } else {
                        item { picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillWidth, colorFilter = filter, modifier = Modifier.fillMaxWidth()) } }
                    }
                }
            }
        }
        transport()
    }
}

/**
 * The fingers on the page: what is under them stays under them while they move ([carry], with
 * where they are and how much more to enlarge). Two or more enlarge the page and move it. One
 * moves it in any direction if it [canMove], and leaves it sliding ([onSlide]); if not, it is left
 * to the list. [onTouch]: any finger is down.
 */
private suspend fun PointerInputScope.fingers(
    canMove: () -> Boolean,
    onTouch: (Boolean) -> Unit,
    pointAt: (Offset) -> SheetPoint,
    carry: (SheetPoint, at: Offset, zoom: Float) -> SheetPoint,
    onSlide: (SheetPoint, at: Offset, speed: Velocity) -> Unit,
) = awaitEachGesture {
    try {
        // In the first pass, before the page itself: the list would take any movement for a scroll
        // up or down, and the pinch, or the movement sideways, would be lost.
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        onTouch(true)
        val slop = viewConfiguration.touchSlop
        val speed = VelocityTracker().apply { addPointerInputChange(first) }
        var fingers = 1
        var held: SheetPoint? = null
        var at = first.position // where on the screen it is held
        var way = Offset.Zero // the last movements of one finger
        var straight = true // up or down, not sideways
        var twoUntil = 0L // when there were last two fingers
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // Also when it leaves: after a rest, the page must not slide on.
            event.changes.singleOrNull()?.let(speed::addPointerInputChange)
            val down = event.changes.filter { it.pressed }
            if (down.isEmpty()) break
            val now = down.fold(Offset.Zero) { sum, finger -> sum + finger.position } / down.size.toFloat()
            if (down.size > 1) {
                val point = held
                if (point == null || down.size != fingers) held = pointAt(now) else carry(point, now, event.calculateZoom())
                twoUntil = down[0].uptimeMillis
            } else {
                val finger = down[0]
                if (fingers > 1) held = null
                way = when {
                    // The second of two fingers is mostly about to leave too: it counts if it stays.
                    twoUntil > 0 && finger.uptimeMillis - twoUntil < LEAVING_MS -> Offset.Zero
                    twoUntil > 0 || canMove() -> (way + finger.positionChange()).atMost(WAY.toPx())
                    else -> Offset.Zero
                }
                // A finger never goes quite straight down the page. The page does, or its lines
                // would be cut at the side; unless the finger clearly goes sideways too.
                if (straight && abs(way.x) > maxOf(slop, abs(way.y) * SLANT)) {
                    straight = false
                    if (held != null) held = pointAt(Offset(now.x, at.y))
                }
                if (held == null && way.getDistance() > slop) {
                    at = now - way * (1 - slop / way.getDistance())
                    held = pointAt(at)
                }
                held?.let {
                    at = if (straight) Offset(at.x, now.y) else now
                    held = carry(it, at, 1f)
                }
            }
            if (held != null || twoUntil > 0) event.changes.forEach { it.consume() }
            fingers = down.size
        }
        val point = held
        if (point != null && twoUntil == 0L) {
            val left = speed.calculateVelocity(viewConfiguration.maximumFlingVelocity.let { Velocity(it, it) })
            onSlide(point, at, if (straight) Velocity(0f, left.y) else left)
        }
    } finally {
        onTouch(false)
    }
}

private fun Offset.atMost(length: Float): Offset = if (getDistance() > length) this * (length / getDistance()) else this

@Composable
private fun PdfPage(pages: PdfPages, index: Int, widthPx: Int, filter: ColorFilter?) {
    val ratio = pages.ratios[index]
    // Drawn as large as it is shown, up to a size: beyond that the picture is enlarged, so memory
    // stays bounded however far you zoom, also with the phone held sideways.
    val drawnWidth = minOf(widthPx, sqrt(MAX_PAGE_PIXELS / ratio).toInt())
    val bitmap by produceState<Bitmap?>(null, pages, index, drawnWidth) { value = pages.render(index, drawnWidth) }
    Box(Modifier.fillMaxWidth().aspectRatio(1f / ratio).background(Color.White)) {
        bitmap?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.FillWidth, colorFilter = filter, modifier = Modifier.fillMaxSize())
        }
    }
}

/**
 * How a document looks, small, to recognise it before opening it: the photo, or the first page of
 * the PDF, [widthPx] wide. Null if the file cannot be read.
 */
internal suspend fun documentPreview(document: SongDocument, file: File, widthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        if (document.isPdf) {
            // Its own short visit to the file, so a long PDF is not measured page by page.
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer -> renderer.openPage(0).use { it.draw(widthPx) } }
            }
        } else {
            loadPicture(file, maxPixels = widthPx.toLong() * widthPx * 4)
        }
    }.getOrNull()
}

/**
 * A photo of a sheet, decoded at a reduced size when it is very large, and turned upright: a phone
 * saves the photo as its sensor saw it, with a note of how it was held.
 */
private fun loadPicture(file: File, maxPixels: Long = MAX_PHOTO_PIXELS): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (bounds.outWidth.toLong() * bounds.outHeight / (sample * sample) > maxPixels) sample *= 2
    val photo = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val turn = when (runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> return photo
    }
    return Bitmap.createBitmap(photo, 0, 0, photo.width, photo.height, Matrix().apply { setRotate(turn) }, true)
}

private fun Bitmap.writtenAcross(): ClosedFloatingPointRange<Float>? {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return writtenAcross(pixels, width)
}

private const val MAX_ZOOM = 4f

/** Largest picture of a page (32 MB) and of a photo (64 MB). */
private const val MAX_PAGE_PIXELS = 8_000_000f
private const val MAX_PHOTO_PIXELS = 16_000_000L
private val PAGE_GAP = 8.dp

/** The page counts as still this long after the last movement. */
private const val SETTLED_MS = 200L

/** Two fingers leave the page within about this time of each other. */
private const val LEAVING_MS = 100L

/**
 * One finger goes sideways if it does so by more than this share of its way up or down (about 19
 * degrees), in the last stretch of its movement.
 */
private const val SLANT = 0.35f
private val WAY = 64.dp

/** Paper left at each side when the writing fills the screen, as a share of the page's width. */
private const val WRITING_MARGIN = 0.015f

/** Documents this short are looked at whole to find the writing; the pictures used for it are this wide. */
private const val FEW_PAGES = 10
private const val WRITING_WIDTH = 540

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
