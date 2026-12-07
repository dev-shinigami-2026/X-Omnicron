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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xo.core.remote.ControlTarget
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.IncomingFrame
import xo.core.screen.ScreenShareService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min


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
    peerId: String,
    peerName: String,
    displayId: String,
    displayName: String,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val session by screen.session.collectAsStateWithLifecycle()
    val painter = remember { FramePainter(screen) }
    var showBar by remember { mutableStateOf(true) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val haptic = LocalHapticFeedback.current
    val canTouch = control?.usable == true

    // Landscape, edge to edge, screen kept on; all restored when leaving.
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val oldOrientation = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insets = activity?.window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            insets?.show(WindowInsetsCompat.Type.systemBars())
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (oldOrientation != null) activity.requestedOrientation = oldOrientation
        }
    }

    // The stream: frames go to the painter thread in order; it acknowledges each one once drawn.
    DisposableEffect(peerId, displayId) {
        val dm = context.resources.displayMetrics
        val w = max(dm.widthPixels, dm.heightPixels)
        val h = min(dm.widthPixels, dm.heightPixels)
        screen.frameListener = painter::submit
        screen.start(peerId, displayId, w, h)
        onDispose {
            screen.frameListener = null
            screen.stop(peerId)
            painter.close()
        }
    }

    // Hide the bar a few seconds after it was shown.
    LaunchedEffect(showBar) {
        if (showBar) {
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
                    fun at(p: Offset) = painter.toScreen(p, viewSize)
                    while (true) {
                        val event = withTimeoutOrNull(40) { awaitPointerEvent() }
                        if (event == null) {
                            // Holding still = right-click (like a long press on a touch screen).
                            if (canTouch && !dragging && !longPressed && maxPointers == 1 && travel < slop &&
                                SystemClock.uptimeMillis() - startedAt > LONG_PRESS_MS
                            ) {
                                longPressed = true
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                at(start)?.let { (x, y) -> remote.pointAt(peerId, displayId, x, y) }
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
                                at(start)?.let { (x, y) -> remote.pointAt(peerId, displayId, x, y) }
                                remote.buttonDown(peerId, MouseButton.LEFT, true)
                            }
                            if (dragging) at(c.position)?.let { (x, y) -> remote.pointAt(peerId, displayId, x, y) }
                        }
                        event.changes.forEach { it.consume() }
                    }
                    val duration = SystemClock.uptimeMillis() - startedAt
                    when {
                        dragging -> remote.buttonDown(peerId, MouseButton.LEFT, false)
                        longPressed -> Unit
                        travel < slop * 1.5f && duration < LONG_PRESS_MS -> {
                            if (!canTouch || maxPointers >= 3) {
                                showBar = !showBar
                            } else if (maxPointers == 2) {
                                showBar = !showBar // Two-finger tap shows or hides the bar.
                            } else {
                                at(start)?.let { (x, y) ->
                                    remote.pointAt(peerId, displayId, x, y)
                                    remote.click(peerId, MouseButton.LEFT)
                                }
                            }
                        }
                    }
                }
            },
        ) {
            painter.version // Read so that every new frame redraws.
            val bmp = painter.bitmap ?: return@Canvas
            val r = painter.fit(IntSize(size.width.toInt(), size.height.toInt())) ?: return@Canvas
            drawImage(
                bmp.asImageBitmap(),
                dstOffset = IntOffset(r.left, r.top),
                dstSize = IntSize(r.width(), r.height()),
                filterQuality = FilterQuality.Medium,
            )
        }

        if (painter.bitmap == null && session?.endedReason == null) {
            Text("Connecting to $peerName…", color = Muted, modifier = Modifier.align(Alignment.Center))
        }

        session?.endedReason?.let { reason ->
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

        if (showBar && session?.endedReason == null) {
            Row(
                Modifier.align(Alignment.TopCenter).padding(top = 12.dp).clip(Xo.Pill)
                    .background(Xo.Surface.copy(alpha = 0.85f)).padding(start = 6.dp, end = 22.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onClose) { Text("Close") }
                Column(Modifier.padding(start = 14.dp)) {
                    Text("$peerName · $displayName", style = Xo.Label, color = Xo.Ink)
                    Text(
                        "${painter.fps} frames/s" + if (canTouch) " · tap, hold, drag, 2-finger scroll · 2-finger tap: this bar" else
                            " · view only (allow control on $peerName to use touch)",
                        style = Xo.Caption.copy(fontSize = 12.sp), color = if (canTouch) Muted else Warn,
                    )
                }
            }
        }
    }
}

private const val LONG_PRESS_MS = 500L

/**
 * Paints received tiles onto the full picture on its own thread, in order, and acknowledges
 * each frame afterwards: the computer sends the next one only then, so a slow moment drops
 * frames rather than piling up delay.
 */
private class FramePainter(private val screen: ScreenShareService) {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-screen-paint") }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    var bitmap: Bitmap? by mutableStateOf(null)
        private set
    var version by mutableIntStateOf(0)
        private set
    var fps by mutableIntStateOf(0)
        private set

    /** The picture the worker paints on (the UI's [bitmap] follows it on the main thread). */
    private var current: Bitmap? = null
    private var frames = 0
    private var windowStart = SystemClock.uptimeMillis()

    fun submit(f: IncomingFrame) {
        if (!closed) worker.execute { paint(f) }
    }

    private fun paint(f: IncomingFrame) {
        if (closed) return
        val frame = f.frame
        var target = current
        var fresh = false
        if (target == null || target.width != frame.width || target.height != frame.height) {
            target = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
            current = target
            fresh = true
        }
        val canvas = Canvas(target)
        var failed = false
        for (t in frame.tiles) {
            val tile = BitmapFactory.decodeByteArray(t.jpeg, 0, t.jpeg.size)
            if (tile == null) { failed = true; continue }
            canvas.drawBitmap(tile, t.x.toFloat(), t.y.toFloat(), null)
            tile.recycle()
        }
        if (failed) screen.requestFullFrame(f.peerId)
        val shown = target
        main.post {
            if (closed) return@post
            if (fresh) bitmap = shown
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
        val b = bitmap ?: return null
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
