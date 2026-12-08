package xo.android

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xo.core.remote.ControlTarget
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.IncomingFrame
import xo.core.screen.PointerShape
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenTarget
import xo.core.screen.StreamSettings
import xo.core.screen.StreamStats
import xo.core.screen.ViewerPointer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The computer's screen, full screen and landscape: the phone as a second monitor.
 * Touch acts on the computer where the finger is (if that computer allows control):
 * tap = click, hold = right-click, drag = drag with the left button, two fingers = scroll.
 */
@Composable
fun ScreenViewer(
    screen: ScreenShareService,
    remote: RemoteControlService,
    control: ControlTarget?,
    target: ScreenTarget?,
    settings: AndroidSettings,
    peerId: String,
    peerName: String,
    displayId: String,
    displayName: String,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val session by screen.session.collectAsStateWithLifecycle()
    val stats by screen.stats.collectAsStateWithLifecycle()
    val painter = remember { FramePainter(screen) }
    val cursor = remember { CursorLayer() }
    var showBar by remember { mutableStateOf(true) }
    var showPanel by remember { mutableStateOf(false) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val haptic = LocalHapticFeedback.current
    val canTouch = control?.usable == true
    BackHandler { if (showPanel) showPanel = false else onClose() }

    val phoneHz = remember { context.maxRefreshRate() }
    val display = target?.displays?.firstOrNull { it.id == displayId }
    val limit = FrameRateLimit.of(target, display?.refreshHz, phoneHz)
    // Never ask for more than both ends can show.
    fun effective(s: StreamSettings) = s.copy(fps = effectiveFps(s.fps, limit.offered))
    val activity = remember { context.findActivity() }

    // Landscape, edge to edge, screen kept on; all restored when leaving.
    DisposableEffect(Unit) {
        val oldOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insets = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            insets?.show(WindowInsetsCompat.Type.systemBars())
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.preferRefreshRate(null)
            if (oldOrientation != null) activity.requestedOrientation = oldOrientation
        }
    }

    // The stream: chunks go to the painter in order; it acknowledges each frame once drawn.
    DisposableEffect(peerId, displayId) {
        val dm = context.resources.displayMetrics
        val w = max(dm.widthPixels, dm.heightPixels)
        val h = min(dm.widthPixels, dm.heightPixels)
        val start = effective(settings.stream)
        if (start.fps > 60) activity?.preferRefreshRate(start.fps)
        screen.frameListener = painter::submit
        screen.pointerListener = cursor::remote
        screen.start(peerId, displayId, w, h, start)
        onDispose {
            screen.frameListener = null
            screen.pointerListener = null
            screen.stop(peerId)
            painter.close()
        }
    }

    fun change(s: StreamSettings) {
        settings.changeStream(s)
        val e = effective(s)
        activity?.preferRefreshRate(if (e.fps > 60) e.fps else null)
        screen.updateSettings(peerId, e)
    }

    // Hide the bar a few seconds after it was shown (not while the settings panel is open).
    LaunchedEffect(showBar, showPanel) {
        if (showBar && !showPanel) {
            kotlinx.coroutines.delay(4_000)
            showBar = false
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { viewSize = it }) {
        // The picture, letterboxed to keep the computer's aspect ratio.
        Canvas(
            Modifier.fillMaxSize().pointerInput(peerId, displayId, canTouch) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startedAt = down.uptimeMillis
                    val start = down.position
                    var maxPointers = 1
                    var travel = 0f
                    var dragging = false
                    var longPressed = false
                    var scrollAcc = 0f
                    var scrollAccX = 0f
                    val slop = viewConfiguration.touchSlop
                    // Moves the pointer on the computer and, at once, the one drawn here.
                    fun point(p: Offset): Boolean {
                        val (x, y) = painter.toScreen(p, viewSize) ?: return false
                        cursor.predict(x, y)
                        remote.pointAt(peerId, displayId, x, y)
                        return true
                    }
                    while (true) {
                        val event = withTimeoutOrNull(40) { awaitPointerEvent() }
                        if (event == null) {
                            // Holding still = right-click (like a long press on a touch screen).
                            if (canTouch && !dragging && !longPressed && maxPointers == 1 && travel < slop &&
                                SystemClock.uptimeMillis() - startedAt > LONG_PRESS_MS
                            ) {
                                longPressed = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                point(start)
                                remote.click(peerId, MouseButton.RIGHT)
                            }
                            continue
                        }
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        maxPointers = max(maxPointers, pressed.size)
                        if (canTouch && pressed.size >= 2 && !dragging) {
                            val dy = pressed.map { it.positionChange().y }.average().toFloat()
                            val dx = pressed.map { it.positionChange().x }.average().toFloat()
                            travel += abs(dx) + abs(dy)
                            scrollAcc += dy
                            scrollAccX += dx
                            val notches = (scrollAcc / 40f).toInt()
                            if (notches != 0) {
                                remote.scroll(peerId, notches)
                                scrollAcc -= notches * 40f
                            }
                            val notchesX = (scrollAccX / 52f).toInt()
                            if (notchesX != 0) {
                                remote.scroll(peerId, 0, -notchesX)
                                scrollAccX -= notchesX * 52f
                            }
                        } else if (canTouch && maxPointers == 1 && !longPressed) {
                            val c = pressed.first()
                            travel += abs(c.positionChange().x) + abs(c.positionChange().y)
                            if (!dragging && travel > slop) {
                                // A drag: press where the finger went down, then follow it.
                                dragging = true
                                point(start)
                                remote.buttonDown(peerId, MouseButton.LEFT, true)
                            }
                            if (dragging) point(c.position)
                        }
                        event.changes.forEach { it.consume() }
                    }
                    val duration = SystemClock.uptimeMillis() - startedAt
                    when {
                        dragging -> remote.buttonDown(peerId, MouseButton.LEFT, false)
                        longPressed -> Unit
                        travel < slop * 1.5f && duration < LONG_PRESS_MS -> {
                            if (!canTouch || maxPointers >= 2) {
                                showBar = !showBar // Two-finger tap (or any tap when view only) shows or hides the bar.
                            } else if (point(start)) {
                                remote.click(peerId, MouseButton.LEFT)
                            }
                        }
                    }
                }
            },
        ) {
            painter.version // Read so that every new frame redraws this layer only.
            val bmp = painter.image ?: return@Canvas
            val r = painter.fit(IntSize(size.width.toInt(), size.height.toInt())) ?: return@Canvas
            drawImage(bmp, dstOffset = IntOffset(r.left, r.top), dstSize = IntSize(r.width(), r.height()), filterQuality = FilterQuality.Medium)
        }

        // The computer's pointer, on its own layer so moving it never redraws the picture.
        Canvas(Modifier.fillMaxSize()) {
            val p = cursor.shown ?: return@Canvas
            if (!p.visible) return@Canvas
            val r = painter.fit(IntSize(size.width.toInt(), size.height.toInt())) ?: return@Canvas
            val shape = p.shape ?: return@Canvas
            val img = cursor.image(shape) ?: return@Canvas
            val scale = r.width().toFloat() / shape.displayWidth.coerceAtLeast(1)
            val w = (shape.width * scale).roundToInt().coerceAtLeast(8)
            val h = (shape.height * scale).roundToInt().coerceAtLeast(8)
            val x = r.left + p.x * r.width() - shape.hotX * scale
            val y = r.top + p.y * r.height() - shape.hotY * scale
            drawImage(img, dstOffset = IntOffset(x.roundToInt(), y.roundToInt()), dstSize = IntSize(w, h), filterQuality = FilterQuality.Medium)
        }

        val s = session
        if (painter.image == null && s?.endedReason == null) {
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = Muted)
                Spacer(Modifier.width(12.dp))
                Text("Connecting to $peerName…", style = Xo.Body, color = Muted)
            }
        }

        // A dropped connection keeps the last picture and says so, rather than freezing silently.
        if (s?.reconnecting == true && s.endedReason == null && painter.image != null) {
            Row(
                Modifier.align(Alignment.Center).clip(Xo.Pill).background(Xo.Surface.copy(alpha = 0.9f)).padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = Warn)
                Spacer(Modifier.width(12.dp))
                Text("Connection lost · reconnecting to $peerName…", style = Xo.Emphasis)
            }
        }

        s?.endedReason?.let { reason ->
            Column(
                Modifier.align(Alignment.Center).clip(Xo.Card).background(Xo.Surface.copy(alpha = 0.92f)).padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Badge("Ended", Warn, Xo.Canvas)
                Text("Screen sharing ended", style = Xo.Title)
                Text(reason.replaceFirstChar { it.uppercase() }, style = Xo.Caption, color = Muted)
                Spacer(Modifier.height(4.dp))
                Button(onClick = onClose) { Text("Close") }
            }
        }

        StatsOverlay(stats, painter, settings, s?.reconnecting == true, Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp))

        if (showBar && s?.endedReason == null && !showPanel) {
            Row(
                Modifier.align(Alignment.TopCenter).padding(top = 12.dp).clip(Xo.Pill)
                    .background(Xo.Surface.copy(alpha = 0.88f)).padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onClose, icon = XoIcons.Close) { Text("Close") }
                Column(Modifier.padding(horizontal = 14.dp).widthIn(max = 420.dp)) {
                    Text("$peerName · $displayName", style = Xo.Label, color = Xo.Ink, maxLines = 1)
                    Text(
                        if (canTouch) "Tap, hold, drag · two fingers scroll · two-finger tap: this bar" else
                            "View only · allow control on $peerName to use touch",
                        style = Xo.Small, color = if (canTouch) Muted else Warn, maxLines = 1,
                    )
                }
                IconButton(onClick = { showPanel = true }, Modifier.size(Xo.ControlHeight)) {
                    Icon(XoIcons.Settings, contentDescription = "Stream settings", tint = Xo.Ink, modifier = Modifier.size(24.dp))
                }
            }
        }

        // Stream settings while watching: every change applies to the running stream.
        AnimatedVisibility(
            showPanel, Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it }, exit = slideOutHorizontally { it },
        ) {
            Column(
                Modifier.fillMaxHeight().width(400.dp).background(Xo.Surface.copy(alpha = 0.96f))
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Stream settings", style = Xo.Heading, modifier = Modifier.weight(1f))
                    IconButton(onClick = { showPanel = false }, Modifier.size(Xo.ControlHeight)) {
                        Icon(XoIcons.Close, contentDescription = "Close settings", tint = Xo.Ink)
                    }
                }
                StreamStatsDetail(stats)
                StreamSettingsControls(settings.stream, limit, target?.method, settings, ::change)
            }
        }
    }
}

/** Small always-on readout of what the user chose to see. Every number is measured, none estimated. */
@Composable
private fun StatsOverlay(stats: StreamStats?, painter: FramePainter, settings: AndroidSettings, reconnecting: Boolean, modifier: Modifier) {
    if (!settings.showFps && !settings.showLatency && !settings.showBitrate) return
    val parts = buildList {
        if (settings.showFps) add("${painter.fps} fps")
        if (settings.showLatency) add(stats?.let { "${it.latencyMs} ms" } ?: "– ms")
        if (settings.showBitrate) add(stats?.let { formatKbps(it.kbps) } ?: "– Mb/s")
        if (stats?.usb == true) add("USB")
    }
    Row(
        modifier.clip(Xo.Pill).background(Xo.Surface.copy(alpha = 0.75f)).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(Xo.Pill).background(stability(stats, reconnecting)))
        Spacer(Modifier.width(10.dp))
        Text(parts.joinToString(" · "), style = Xo.Label, color = Xo.Ink)
    }
}

/** The full measured picture of the stream, at the top of the settings panel. */
@Composable
private fun StreamStatsDetail(stats: StreamStats?) {
    if (stats == null) {
        Text("Measuring…", style = Xo.Caption, color = Muted)
        return
    }
    Column(
        Modifier.clip(Xo.Field).background(Xo.Canvas).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        StatusDot(stability(stats, false), stabilityLabel(stats), Xo.Emphasis)
        Text(
            "${stats.fps} of ${stats.targetFps} frames/s sent · ${stats.width}×${stats.height} · quality ${stats.qualityPercent}%",
            style = Xo.Caption, color = Muted,
        )
        Text(
            "Latency ${stats.latencyMs} ms (best recently ${stats.baseLatencyMs} ms) · ${formatKbps(stats.kbps)} · " +
                "capture and encode ${stats.frameCostMs} ms",
            style = Xo.Caption, color = Muted,
        )
        Text(
            (if (stats.usb) "USB profile: over the cable, starting at the highest quality" else "Wireless profile: over the local network") +
                " · ${stats.inFlight} frames in flight · ${stats.method}",
            style = Xo.Small, color = Muted,
        )
    }
}

private fun stability(stats: StreamStats?, reconnecting: Boolean): Color {
    if (reconnecting) return Xo.Bad
    val s = stats ?: return Xo.Faint
    val queue = s.latencyMs - s.baseLatencyMs
    return when {
        queue < 30 -> Xo.Ok
        queue < 90 -> Xo.Warn
        else -> Xo.Bad
    }
}

private fun stabilityLabel(s: StreamStats): String {
    val queue = s.latencyMs - s.baseLatencyMs
    return when {
        queue < 30 -> "Stable"
        queue < 90 -> if (s.usb) "Busy · adapting" else "Busy network · adapting"
        else -> "Congested · adapting"
    }
}

private fun formatKbps(kbps: Long): String =
    if (kbps >= 1000) "%.1f Mb/s".format(kbps / 1000.0) else "$kbps kb/s"

private const val LONG_PRESS_MS = 500L
/** After a touch moves the pointer, the computer's echo of older positions is ignored for this long. */
private const val PREDICTION_MS = 200L

/**
 * The computer's pointer as drawn here. Moves reported by the computer arrive on their own
 * channel (up to 125 a second, ahead of picture data). While the finger drives the pointer it
 * is drawn where the finger is at once, without waiting for the round trip.
 */
private class CursorLayer {
    private val main = Handler(Looper.getMainLooper())
    var shown: ViewerPointer? by mutableStateOf(null)
        private set
    private var predictedAt = 0L
    private val images = HashMap<PointerShape, ImageBitmap?>()

    /** From the network thread. */
    fun remote(p: ViewerPointer) {
        main.post {
            val cur = shown
            shown = if (cur != null && SystemClock.uptimeMillis() - predictedAt < PREDICTION_MS) {
                // Keep the predicted spot, but take the shape (e.g. a text cursor over a field).
                cur.copy(shape = p.shape ?: cur.shape, visible = p.visible)
            } else {
                p
            }
        }
    }

    /** From touch handling (main thread). */
    fun predict(x: Double, y: Double) {
        predictedAt = SystemClock.uptimeMillis()
        shown = shown?.copy(x = x, y = y, visible = true)
    }

    fun image(shape: PointerShape): ImageBitmap? = images.getOrPut(shape) {
        BitmapFactory.decodeByteArray(shape.png, 0, shape.png.size)?.asImageBitmap()
    }
}

/**
 * Paints received tiles onto the full picture, in order. Each chunk's tiles are decoded in
 * parallel on a small pool (JPEG decoding is the phone's main cost), then drawn in order on
 * one thread. A frame is acknowledged once its last chunk is drawn: the computer only keeps a
 * couple of frames on the way, so a slow moment drops frames rather than piling up delay.
 */
private class FramePainter(private val screen: ScreenShareService) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-screen-paint") }
    private val decoders: ExecutorService = Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
    ) { r -> Thread(r, "xo-screen-decode") }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    var image: ImageBitmap? by mutableStateOf(null)
        private set
    var version by mutableIntStateOf(0)
        private set
    /** Frames drawn on this phone in the last second. */
    var fps by mutableIntStateOf(0)
        private set

    private var current: Bitmap? = null
    private var frames = 0
    private var windowStart = SystemClock.uptimeMillis()
    private var fresh = false
    private var failed = false

    fun submit(f: IncomingFrame) {
        if (!closed) runCatching { worker.execute { paint(f) } }
    }

    private fun decode(jpeg: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)

    private fun paint(f: IncomingFrame) {
        if (closed) return
        val frame = f.frame
        var target = current
        if (target == null || target.width != frame.width || target.height != frame.height) {
            target = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
            current = target
            fresh = true
        }
        val tiles = frame.tiles
        val decoded: List<Bitmap?> = if (tiles.size <= 1) {
            tiles.map { decode(it.jpeg) }
        } else {
            runCatching { decoders.invokeAll(tiles.map { t -> Callable { decode(t.jpeg) } }).map { it.get() } }
                .getOrElse { return } // Closed while decoding.
        }
        val canvas = Canvas(target)
        tiles.forEachIndexed { i, t ->
            val tile = decoded[i]
            if (tile == null) {
                failed = true
            } else {
                canvas.drawBitmap(tile, t.x.toFloat(), t.y.toFloat(), null)
                tile.recycle()
            }
        }
        if (!f.last) return // The rest of this frame is still coming.
        if (failed) {
            failed = false
            screen.requestFullFrame(f.peerId)
        }
        val shown = target
        val replaced = fresh
        fresh = false
        main.post {
            if (closed) return@post
            if (replaced || image == null) image = shown.asImageBitmap()
            version++
            frames++
            val now = SystemClock.uptimeMillis()
            if (now - windowStart >= 1000) {
                fps = (frames * 1000 / (now - windowStart)).toInt()
                frames = 0
                windowStart = now
            }
        }
        screen.shown(f.peerId, f.seq)
    }

    /** Where the picture sits inside a view of [view] size (letterboxed). */
    fun fit(view: IntSize): android.graphics.Rect? {
        val b = image ?: return null
        if (view.width == 0 || view.height == 0) return null
        val s = min(view.width.toFloat() / b.width, view.height.toFloat() / b.height)
        val w = (b.width * s).toInt()
        val h = (b.height * s).toInt()
        val left = (view.width - w) / 2
        val top = (view.height - h) / 2
        return android.graphics.Rect(left, top, left + w, top + h)
    }

    /** A touch position as fractions of the computer's display, or null outside the picture. */
    fun toScreen(p: Offset, view: IntSize): Pair<Double, Double>? {
        val r = fit(view) ?: return null
        val x = (p.x - r.left) / r.width()
        val y = (p.y - r.top) / r.height()
        if (x < -0.02 || y < -0.02 || x > 1.02 || y > 1.02) return null
        return x.toDouble().coerceIn(0.0, 1.0) to y.toDouble().coerceIn(0.0, 1.0)
    }

    fun close() {
        closed = true
        worker.shutdown()
        decoders.shutdown()
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
