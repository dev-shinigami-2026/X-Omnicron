package xo.core.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.nio.ByteBuffer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

/** One display of the sharing computer. [virtual] displays exist only for another device (extended mode). */
data class DisplayInfo(
    val id: String,
    val name: String,
    val width: Int,
    val height: Int,
    val primary: Boolean,
    val virtual: Boolean,
    /** The display's refresh rate: no capture can deliver more frames than this. */
    val refreshHz: Int = 60,
)

/** One JPEG-compressed rectangle of a frame. */
class Tile(val x: Int, val y: Int, val w: Int, val h: Int, val jpeg: ByteArray)

/**
 * A captured display, [width] x [height] after scaling. [tiles] are only the parts that changed
 * since the previous frame (all of them for a full frame); the viewer paints them over its picture.
 * [captureMs] and [encodeMs] are what producing it cost, for the statistics.
 */
class CapturedFrame(
    val width: Int,
    val height: Int,
    val tiles: List<Tile>,
    val captureMs: Double = 0.0,
    val encodeMs: Double = 0.0,
) {
    /** The whole frame as one data message. */
    fun encode(seq: Int): ByteArray = chunks(seq, Int.MAX_VALUE).single()

    /**
     * The frame as data messages of about [maxBytes] each (whole tiles), the last one flagged.
     * Small messages let pointer moves and acknowledgements pass between them, and the viewer
     * paints the first tiles while the rest are still on the way.
     *
     * Wire form: [seq i32][flags u8: 1 = last][w u16][h u16][n u16] then per tile [x u16][y u16][w u16][h u16][len i32][jpeg].
     */
    fun chunks(seq: Int, maxBytes: Int): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var start = 0
        while (true) {
            var end = start
            var size = HEADER
            while (end < tiles.size && (end == start || size + 12 + tiles[end].jpeg.size <= maxBytes)) {
                size += 12 + tiles[end].jpeg.size
                end++
            }
            val last = end >= tiles.size
            val b = ByteBuffer.allocate(size).putInt(seq).put(if (last) 1 else 0)
                .putShort(width.toShort()).putShort(height.toShort()).putShort((end - start).toShort())
            for (i in start until end) {
                val t = tiles[i]
                b.putShort(t.x.toShort()).putShort(t.y.toShort()).putShort(t.w.toShort()).putShort(t.h.toShort()).putInt(t.jpeg.size).put(t.jpeg)
            }
            out += b.array()
            if (last) return out
            start = end
        }
    }

    companion object {
        private const val HEADER = 4 + 1 + 6

        /** Parses one data message; null if it is malformed. */
        fun decode(payload: ByteArray): FrameChunk? = runCatching {
            val b = ByteBuffer.wrap(payload)
            val seq = b.int
            val last = b.get().toInt() and 1 == 1
            val w = b.short.toInt() and 0xFFFF
            val h = b.short.toInt() and 0xFFFF
            val n = b.short.toInt() and 0xFFFF
            val tiles = List(n) {
                val x = b.short.toInt() and 0xFFFF
                val y = b.short.toInt() and 0xFFFF
                val tw = b.short.toInt() and 0xFFFF
                val th = b.short.toInt() and 0xFFFF
                val len = b.int
                require(len in 1..b.remaining() && x + tw <= w && y + th <= h)
                Tile(x, y, tw, th, ByteArray(len).also { b.get(it) })
            }
            FrameChunk(seq, last, CapturedFrame(w, h, tiles))
        }.getOrNull()
    }
}

/** One data message of a frame. A frame is complete with its [last] chunk. */
class FrameChunk(val seq: Int, val last: Boolean, val frame: CapturedFrame)

/** What the stream wants from the next capture. */
data class CaptureRequest(
    val displayId: String,
    /** The viewer's screen: a display much bigger than this is scaled down to it. */
    val maxW: Int,
    val maxH: Int,
    /** Further scale chosen by the user or the adaptation, 0.25..1. */
    val scale: Float = 1f,
    val quality: Float = 0.65f,
    /** Every tile, not just the changed ones (a new viewer, or one that lost track). */
    val force: Boolean = false,
    /** A source that can be told about changes may wait this long for one instead of returning null at once. */
    val waitMs: Int = 0,
)

/** Where the computer's pointer is on one display, as fractions of it. [shape] identifies its image. */
data class PointerState(val x: Double, val y: Double, val visible: Boolean, val shape: Long)

/** A pointer image (PNG with transparency) in the display's own pixels; [displayWidth] lets the viewer scale it. */
class PointerShape(val png: ByteArray, val width: Int, val height: Int, val hotX: Int, val hotY: Int, val displayWidth: Int)

/** Captures this computer's displays. */
interface ScreenSource {
    /** Why the screen can't be shared here, or null if it can. */
    val unavailableReason: String?
    /** How frames are captured, shown in the statistics. */
    val method: String get() = "Software capture"
    /** Most frames per second the capture can produce (each display's refresh rate limits it further). */
    val maxFps: Int get() = 30
    /** [capture] blocks until the screen changes (up to [CaptureRequest.waitMs]) rather than having to be polled. */
    val waitsForChanges: Boolean get() = false

    fun displays(): List<DisplayInfo>

    /**
     * Captures a display without the pointer (the viewer draws it from [pointer]). Returns only the
     * tiles that changed since the previous capture, null if none did, or every tile when forced.
     */
    fun capture(request: CaptureRequest): CapturedFrame?

    /** Re-encodes up to [maxTiles] tiles last sent below [quality], so a still picture sharpens; null if none. */
    fun refine(displayId: String, quality: Float, maxTiles: Int): CapturedFrame? = null

    /** The pointer on [displayId], or null if this source can't tell. */
    fun pointer(displayId: String): PointerState? = null

    fun pointerShape(shape: Long): PointerShape? = null

    /** The stream of [displayId] ended: free what capturing it holds. */
    fun release(displayId: String) {}
}

/** A computer whose screen this device can show, as the viewer's UI sees it. */
data class ScreenTarget(
    val peerId: String,
    val peerName: String,
    /** The other device's user allowed this device to see its screen. */
    val allowed: Boolean,
    val displays: List<DisplayInfo>,
    /** Why that device can't share its screen at all (e.g. a phone), or null. */
    val unavailableReason: String?,
    /** Most frames per second that computer can capture. */
    val maxFps: Int = 30,
    val method: String = "",
) {
    val usable get() = allowed && unavailableReason == null && displays.isNotEmpty()
}

/**
 * A chunk of a frame received by the viewer. Paint chunks in order; once the [last] chunk of
 * [seq] is drawn, acknowledge it with [ScreenShareService.shown].
 */
class IncomingFrame(
    val peerId: String,
    val seq: Int,
    val frame: CapturedFrame,
    val receivedAt: Long,
    val last: Boolean = true,
)

/** The viewer's current session. */
data class ViewSession(
    val peerId: String,
    val peerName: String,
    val displayId: String,
    val startedAt: Long,
    /** Set when the other device ended the session; the UI shows it and closes. */
    val endedReason: String? = null,
    /** The connection dropped: the picture stays and the stream resumes by itself when it is back. */
    val reconnecting: Boolean = false,
)

/** The pointer as the viewer draws it. [shape] is null until its image arrived (draw a plain arrow). */
data class ViewerPointer(val x: Double, val y: Double, val visible: Boolean, val shape: PointerShape?)

/** Measured by the computer, once a second, for the viewer's statistics. Nothing here is estimated. */
data class StreamStats(
    /** Frames sent in the last second (an unchanged screen sends none). */
    val fps: Int,
    /** The frame rate the stream is currently allowed (may be below the one asked for). */
    val targetFps: Int,
    val kbps: Long,
    /** Capture + encode + send until the viewer acknowledged it had drawn the frame (smoothed). */
    val latencyMs: Int,
    /** The best such time recently: what the link costs without any queueing. */
    val baseLatencyMs: Int,
    val qualityPercent: Int,
    val width: Int,
    val height: Int,
    val frameCostMs: Int,
    val method: String,
    val inFlight: Int,
    /** The stream runs over a USB cable and uses the USB profile. */
    val usb: Boolean = false,
)

/** A device viewing this one's screen right now (shown so sharing never happens unnoticed). */
data class ActiveViewer(
    val peerId: String,
    val peerName: String,
    val displayId: String,
    val since: Long,
    val fps: Int = 0,
    val bytesPerSecond: Long = 0,
    val latencyMs: Int = 0,
    val qualityPercent: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val usb: Boolean = false,
)

/**
 * Screen sharing (PRD: phone as a second monitor). One service plays both roles:
 *  - source (a computer): streams a display to devices granted [Feature.SCREEN] here;
 *  - viewer (a phone): [start] / [stop] a stream and acknowledge every drawn frame.
 *
 * Frames are JPEG tiles (only the changed parts of the screen) sent in small chunks. The
 * number of unacknowledged frames is kept to what the link's round trip needs, and an
 * [Adaptation] lowers quality, resolution and frame rate as soon as frames queue, so a slow
 * moment costs sharpness rather than delay. The pointer travels separately (sd_cur) at up to
 * 125 updates a second, so it moves smoothly even while a big change is still being sent.
 *
 * Messages: sd_state {allowed, displays[], unavailable?, maxFps, method} (source -> viewer),
 * sd_start {d, w, h, settings}, sd_cfg {settings}, sd_stop, sd_ack {seq}, sd_full, sd_list (viewer -> source),
 * sd_end {reason}, sd_cur {x, y, v, s}, sd_cimg {s, w, h, hx, hy, dw, png}, sd_stat {...} (source -> viewer).
 */
class ScreenShareService(
    private val source: ScreenSource?,
    private val logger: (String) -> Unit = {},
) : PeerService {
    override val channel = 4
    override val controlPrefix = "sd_"
    /** The web viewer shows this computer's screens (as a viewer only). */
    override val supportsBrowser = true

    private val links = ConcurrentHashMap<String, PeerLink>()
    private val sender: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-screen").apply { isDaemon = true } }

    val canShare get() = source != null && source.unavailableReason == null
    val unavailableReason get() = if (source == null) "This device can't share its screen" else source.unavailableReason

    // ------------------------------------------------------------------ viewer side

    private val _targets = MutableStateFlow<Map<String, ScreenTarget>>(emptyMap())
    /** Devices whose screen this one could show. */
    val targets: StateFlow<Map<String, ScreenTarget>> = _targets.asStateFlow()

    private val _session = MutableStateFlow<ViewSession?>(null)
    val session: StateFlow<ViewSession?> = _session.asStateFlow()

    private val _stats = MutableStateFlow<StreamStats?>(null)
    /** The computer's measurements for the current stream, updated every second. */
    val stats: StateFlow<StreamStats?> = _stats.asStateFlow()

    /**
     * Receives every chunk, in order, on the network thread: frames are updates to the previous
     * picture, so none may be skipped. Hand them to a drawing thread and call [shown] when drawn.
     */
    @Volatile var frameListener: ((IncomingFrame) -> Unit)? = null

    /** Receives pointer moves on the network thread (keep it short). */
    @Volatile var pointerListener: ((ViewerPointer) -> Unit)? = null

    private val shapes = ConcurrentHashMap<Long, PointerShape>()
    @Volatile private var started: StartRequest? = null

    private class StartRequest(val peerId: String, val displayId: String, val maxW: Int, val maxH: Int, val settings: StreamSettings)

    /** Starts showing [displayId] of [peerId], sized for a [maxW] x [maxH] screen. */
    fun start(peerId: String, displayId: String, maxW: Int, maxH: Int, settings: StreamSettings = StreamSettings()) {
        val name = links[peerId]?.peerName ?: _targets.value[peerId]?.peerName ?: peerId
        started = StartRequest(peerId, displayId, maxW, maxH, settings)
        _stats.value = null
        _session.value = ViewSession(peerId, name, displayId, System.currentTimeMillis())
        sendStart(peerId)
    }

    private fun sendStart(peerId: String) {
        val r = started?.takeIf { it.peerId == peerId } ?: return
        post(peerId) {
            it.sendControl("sd_start") { put("d", r.displayId); put("w", r.maxW); put("h", r.maxH); r.settings.write(this) }
        }
    }

    /** Changes the running stream's settings without restarting it. */
    fun updateSettings(peerId: String, settings: StreamSettings) {
        started = started?.takeIf { it.peerId == peerId }?.let { StartRequest(it.peerId, it.displayId, it.maxW, it.maxH, settings) } ?: return
        post(peerId) { it.sendControl("sd_cfg") { settings.write(this) } }
    }

    fun stop(peerId: String) {
        if (_session.value?.peerId == peerId) _session.value = null
        if (started?.peerId == peerId) started = null
        _stats.value = null
        post(peerId) { it.sendControl("sd_stop") }
    }

    /** The viewer drew frame [seq] (or skipped it for a newer one): the source may send more. */
    fun shown(peerId: String, seq: Int) = post(peerId) { it.sendControl("sd_ack") { put("seq", seq) } }

    /** Asks for a complete picture (e.g. a frame could not be decoded). */
    fun requestFullFrame(peerId: String) = post(peerId) { it.sendControl("sd_full") }

    /** Asks for the display list again (e.g. after a monitor was added on the computer). */
    fun refresh(peerId: String) = post(peerId) { it.sendControl("sd_list") }

    private fun post(peerId: String, action: (PeerLink) -> Unit) {
        sender.execute {
            val link = links[peerId]?.takeIf { it.isOpen } ?: return@execute
            runCatching { action(link) }
        }
    }

    // ------------------------------------------------------------------ source side

    private val _viewers = MutableStateFlow<Map<String, ActiveViewer>>(emptyMap())
    val viewers: StateFlow<Map<String, ActiveViewer>> = _viewers.asStateFlow()

    private val streams = ConcurrentHashMap<String, Stream>()

    init {
        // Monitors come and go (a virtual display installed, a cable unplugged): tell viewers.
        if (source != null) thread(name = "xo-screen-displays", isDaemon = true) {
            var known = localDisplays()
            while (!sender.isShutdown) {
                Thread.sleep(DISPLAY_POLL_MS)
                val now = localDisplays()
                if (now != known) {
                    known = now
                    logger("[screen] Displays changed: ${now.joinToString { "${it.name} ${it.width}x${it.height}@${it.refreshHz}" }}")
                    sender.execute { links.values.filter { it.isOpen }.forEach { runCatching { sendState(it) } } }
                }
            }
        }
    }

    /** This computer's displays, for the UI. */
    fun localDisplays(): List<DisplayInfo> = runCatching { source?.displays() ?: emptyList() }.getOrDefault(emptyList())

    /** Stops [peerId]'s view of this screen. */
    fun stopViewer(peerId: String, reason: String) {
        val s = streams.remove(peerId) ?: return
        s.stop()
        _viewers.update { it - peerId }
        logger("[screen] ${s.link.peerName} stopped viewing this screen: $reason")
        sender.execute { runCatching { s.link.sendControl("sd_end") { put("reason", reason) } } }
    }

    private class Sent(val seq: Int, val at: Long, val bytes: Int)

    /** Streams one display to one viewer on its own thread, paced by the viewer's acknowledgements. */
    private inner class Stream(val link: PeerLink, val display: DisplayInfo, val maxW: Int, val maxH: Int, settings: StreamSettings) {
        @Volatile var running = true
        @Volatile var fullRequested = true
        private val lock = Object()
        private var seq = 0
        private var lastAcked = 0
        private var lastAckAt = System.currentTimeMillis()
        private val sent = ArrayDeque<Sent>()
        private val adapt = Adaptation(settings, max(StreamSettings.FRAME_RATES.first(), minOf(source?.maxFps ?: 30, display.refreshHz)), wired = link.wired)

        fun stop() {
            running = false
            synchronized(lock) { lock.notifyAll() }
        }

        fun configure(s: StreamSettings) = synchronized(lock) {
            adapt.apply(s)
            logger("[screen] ${link.peerName} changed settings: $s")
        }

        fun ack(n: Int) = synchronized(lock) {
            if (n <= lastAcked) return
            val now = System.nanoTime()
            var at = -1L
            while (sent.isNotEmpty() && sent.first().seq <= n) {
                val s = sent.removeFirst()
                if (s.seq == n) at = s.at
            }
            if (at >= 0) adapt.onAck((now - at) / 1e6, System.currentTimeMillis())
            lastAcked = n
            lastAckAt = System.currentTimeMillis()
            lock.notifyAll()
        }

        fun run() {
            val src = source ?: return
            var frames = 0
            var bytes = 0L
            var windowStart = System.currentTimeMillis()
            var lastTick = 0L
            var statSeconds = 0
            var due = System.nanoTime()
            var lastChange = System.nanoTime()
            var refined = true
            var size = 0 to 0
            try {
                while (running && link.isOpen) {
                    synchronized(lock) {
                        // Wait until the viewer caught up; a viewer that stopped answering is given up on after a second.
                        while (running && seq - lastAcked >= adapt.window && System.currentTimeMillis() - lastAckAt < STALL_MS) lock.wait(20)
                        if (seq - lastAcked >= adapt.window) {
                            lastAcked = seq
                            lastAckAt = System.currentTimeMillis()
                            sent.clear()
                            adapt.onStall(System.currentTimeMillis())
                        }
                    }
                    if (!running) break
                    val interval = 1_000_000_000L / adapt.fps
                    val wait = due - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                    if (!running) break
                    if (!link.isAllowed(Feature.SCREEN)) {
                        // Noticed here before the permission callback: still tell the viewer why it ended.
                        if (streams[link.peerId] === this) stopViewer(link.peerId, "permission withdrawn")
                        break
                    }

                    val force = fullRequested
                    fullRequested = false
                    val (q, scale, congested) = synchronized(lock) { Triple(adapt.quality, adapt.scale, adapt.congested) }
                    var frame = try {
                        src.capture(CaptureRequest(display.id, maxW, maxH, scale, q, force, waitMs = CAPTURE_WAIT_MS))
                    } catch (e: Exception) {
                        logger("[screen] Capture failed: ${e.message}")
                        stopViewer(link.peerId, "the screen could not be captured (${e.message})")
                        break
                    }
                    val now = System.nanoTime()
                    if (frame != null) {
                        lastChange = now
                        refined = false
                        synchronized(lock) { adapt.onFrameCost(frame.captureMs + frame.encodeMs) }
                    } else if (!refined && !congested && now - lastChange > REFINE_AFTER_NS) {
                        // Still picture: resend the parts sent blurry during movement, a few at a time.
                        frame = runCatching { src.refine(display.id, adapt.refineQuality, REFINE_TILES) }.getOrNull()
                        if (frame == null) refined = true
                    }
                    if (frame != null) {
                        due = max(due + interval, now - interval)
                        size = frame.width to frame.height
                        val chunks = synchronized(lock) {
                            seq++
                            frame.chunks(seq, CHUNK_BYTES).also { c -> sent.addLast(Sent(seq, now - ((frame.captureMs + frame.encodeMs) * 1e6).toLong(), c.sumOf { it.size })) }
                        }
                        var ok = true
                        for (c in chunks) if (!link.sendData(c)) { ok = false; break }
                        if (!ok) break
                        frames++
                        bytes += chunks.sumOf { it.size }
                    } else if (src.waitsForChanges) {
                        due = System.nanoTime()
                    } else {
                        due = now + interval
                    }

                    val ms = System.currentTimeMillis()
                    if (ms - lastTick >= TICK_MS) {
                        synchronized(lock) { adapt.tick(ms, idle = seq == lastAcked) }
                        lastTick = ms
                    }
                    if (ms - windowStart >= 1000) {
                        val f = (frames * 1000 / (ms - windowStart)).toInt()
                        val b = bytes * 1000 / (ms - windowStart)
                        val stats = synchronized(lock) {
                            StreamStats(
                                fps = f, targetFps = adapt.fps, kbps = b * 8 / 1000, latencyMs = adapt.latencyMs,
                                baseLatencyMs = adapt.baseLatencyMs, qualityPercent = (adapt.quality * 100).roundToInt(),
                                width = size.first, height = size.second, frameCostMs = adapt.frameCostMs,
                                method = src.method, inFlight = adapt.window, usb = adapt.wired,
                            )
                        }
                        _viewers.update { m -> m[link.peerId]?.let { m + (link.peerId to it.copy(fps = f, bytesPerSecond = b, latencyMs = stats.latencyMs, qualityPercent = stats.qualityPercent, width = stats.width, height = stats.height, usb = stats.usb)) } ?: m }
                        sender.execute { runCatching { sendStats(link, stats) } }
                        if (++statSeconds % 5 == 0) {
                            logger(
                                "[screen] stats ${link.peerName}: ${stats.fps}/${stats.targetFps} fps, ${stats.kbps} kb/s, " +
                                    "latency ${stats.latencyMs} ms (base ${stats.baseLatencyMs}), q ${stats.qualityPercent}%, " +
                                    "${stats.width}x${stats.height}, cost ${stats.frameCostMs} ms, window ${stats.inFlight}, link ${if (stats.usb) "usb" else "network"}",
                            )
                        }
                        frames = 0; bytes = 0; windowStart = ms
                    }
                }
            } finally {
                running = false
                if (streams[link.peerId] === this) {
                    streams.remove(link.peerId)
                    _viewers.update { it - link.peerId }
                }
                if (streams.values.none { it.display.id == display.id }) runCatching { src.release(display.id) }
            }
        }

        /** Sends the pointer whenever it moves or changes shape, independently of frames. */
        fun pointerLoop() {
            val src = source ?: return
            var last: PointerState? = null
            val shapesSent = HashSet<Long>()
            WhileRunning@ while (running && link.isOpen) {
                val p = runCatching { src.pointer(display.id) }.getOrNull()
                if (p == null && last == null) return // This source can't report the pointer.
                if (p != null && p != last) {
                    if (p.visible && p.shape != 0L && shapesSent.add(p.shape)) {
                        src.pointerShape(p.shape)?.let { sh ->
                            link.sendControl("sd_cimg") {
                                put("s", p.shape); put("w", sh.width); put("h", sh.height); put("hx", sh.hotX); put("hy", sh.hotY)
                                put("dw", sh.displayWidth); put("png", Base64.getEncoder().encodeToString(sh.png))
                            }
                        }
                    }
                    if (!link.sendControl("sd_cur") {
                            put("x", (p.x * 100_000).roundToInt() / 100_000.0); put("y", (p.y * 100_000).roundToInt() / 100_000.0)
                            put("v", p.visible); put("s", p.shape)
                        }
                    ) break@WhileRunning
                    last = p
                }
                Thread.sleep(POINTER_MS)
            }
        }
    }

    private fun sendStats(link: PeerLink, s: StreamStats) = link.sendControl("sd_stat") {
        put("fps", s.fps); put("tfps", s.targetFps); put("kbps", s.kbps); put("lat", s.latencyMs); put("base", s.baseLatencyMs)
        put("q", s.qualityPercent); put("w", s.width); put("h", s.height); put("cost", s.frameCostMs); put("m", s.method); put("win", s.inFlight); put("usb", s.usb)
    }

    private fun startStream(link: PeerLink, displayId: String, w: Int, h: Int, settings: StreamSettings) {
        if (!link.request(Feature.SCREEN) || !canShare) {
            val asking = canShare && link.access(Feature.SCREEN) == xo.core.service.Access.ASK
            logger("[screen] Screen request from ${link.peerName}: ${if (asking) "waiting for the user to allow it" else "not allowed on this device"}")
            sendState(link)
            link.sendControl("sd_end") {
                put("reason", if (asking) "the computer is asking its user to allow this. Accept it there, then start again" else "screen sharing isn't allowed for this device on the computer")
            }
            return
        }
        val display = localDisplays().firstOrNull { it.id == displayId }
        if (display == null) {
            link.sendControl("sd_end") { put("reason", "that display no longer exists") }
            sendState(link)
            return
        }
        streams.remove(link.peerId)?.stop()
        val s = Stream(link, display, w.coerceIn(320, MAX_SIDE), h.coerceIn(240, MAX_SIDE), settings)
        streams[link.peerId] = s
        val now = System.currentTimeMillis()
        _viewers.update { it + (link.peerId to ActiveViewer(link.peerId, link.peerName, displayId, now)) }
        logger("[screen] ${link.peerName} is now viewing ${display.name} (${source?.method}, ${settings.fps} fps ${settings.mode.id} ${settings.resolution.id}, ${if (link.wired) "USB profile" else "wireless profile"})")
        thread(name = "xo-screen-${link.peerId.take(4)}", isDaemon = true) { s.run() }
        thread(name = "xo-pointer-${link.peerId.take(4)}", isDaemon = true) { runCatching { s.pointerLoop() } }
    }

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        sender.execute { runCatching { sendState(link) } }
        // A stream that was cut by a network drop picks up where it was.
        _session.value?.takeIf { it.peerId == link.peerId && it.reconnecting }?.let {
            _session.value = it.copy(reconnecting = false)
            logger("[screen] Reconnected to ${link.peerName}: resuming the stream")
            sendStart(link.peerId)
        }
    }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] !== link) return
        links.remove(link.peerId)
        _targets.update { it - link.peerId }
        streams[link.peerId]?.let { if (it.link === link) stopViewer(link.peerId, "disconnected") }
        _session.value?.takeIf { it.peerId == link.peerId && it.endedReason == null }?.let { s ->
            _session.value = s.copy(reconnecting = true)
            thread(name = "xo-screen-reconnect", isDaemon = true) {
                Thread.sleep(RECONNECT_GIVE_UP_MS)
                _session.value?.takeIf { it.startedAt == s.startedAt && it.reconnecting }?.let {
                    _session.value = it.copy(reconnecting = false, endedReason = "${link.peerName} disconnected")
                }
            }
        }
    }

    override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {
        if (feature != Feature.SCREEN) return
        if (!allowed) stopViewer(link.peerId, "permission withdrawn")
        sendState(link)
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        when (type) {
            "sd_state" -> _targets.update {
                it + (link.peerId to ScreenTarget(
                    peerId = link.peerId,
                    peerName = link.peerName,
                    allowed = message["allowed"]?.jsonPrimitive?.booleanOrNull == true,
                    displays = runCatching { message["displays"]!!.jsonArray.map { e -> displayFrom(e.jsonObject) } }.getOrDefault(emptyList()),
                    unavailableReason = message["unavailable"]?.jsonPrimitive?.contentOrNull,
                    maxFps = message["maxFps"]?.jsonPrimitive?.intOrNull ?: 30,
                    method = message["method"]?.jsonPrimitive?.contentOrNull ?: "",
                ))
            }
            "sd_end" -> _session.value?.takeIf { it.peerId == link.peerId }?.let {
                _session.value = it.copy(endedReason = message["reason"]?.jsonPrimitive?.contentOrNull ?: "ended by ${link.peerName}", reconnecting = false)
            }
            "sd_cur" -> if (_session.value?.peerId == link.peerId) {
                val x = message["x"]?.jsonPrimitive?.doubleOrNull ?: return
                val y = message["y"]?.jsonPrimitive?.doubleOrNull ?: return
                val shape = message["s"]?.jsonPrimitive?.longOrNull ?: 0L
                pointerListener?.invoke(ViewerPointer(x, y, message["v"]?.jsonPrimitive?.booleanOrNull == true, shapes[shape]))
            }
            "sd_cimg" -> runCatching {
                val s = message["s"]!!.jsonPrimitive.longOrNull!!
                val png = Base64.getDecoder().decode(message["png"]!!.jsonPrimitive.content)
                require(png.size <= 256 * 1024)
                shapes[s] = PointerShape(
                    png, message["w"]!!.jsonPrimitive.intOrNull!!, message["h"]!!.jsonPrimitive.intOrNull!!,
                    message["hx"]?.jsonPrimitive?.intOrNull ?: 0, message["hy"]?.jsonPrimitive?.intOrNull ?: 0,
                    message["dw"]?.jsonPrimitive?.intOrNull ?: 1920,
                )
            }
            "sd_stat" -> if (_session.value?.peerId == link.peerId) _stats.value = runCatching {
                StreamStats(
                    fps = message["fps"]!!.jsonPrimitive.intOrNull!!, targetFps = message["tfps"]?.jsonPrimitive?.intOrNull ?: 0,
                    kbps = message["kbps"]?.jsonPrimitive?.longOrNull ?: 0, latencyMs = message["lat"]?.jsonPrimitive?.intOrNull ?: 0,
                    baseLatencyMs = message["base"]?.jsonPrimitive?.intOrNull ?: 0, qualityPercent = message["q"]?.jsonPrimitive?.intOrNull ?: 0,
                    width = message["w"]?.jsonPrimitive?.intOrNull ?: 0, height = message["h"]?.jsonPrimitive?.intOrNull ?: 0,
                    frameCostMs = message["cost"]?.jsonPrimitive?.intOrNull ?: 0, method = message["m"]?.jsonPrimitive?.contentOrNull ?: "",
                    inFlight = message["win"]?.jsonPrimitive?.intOrNull ?: 0,
                    usb = message["usb"]?.jsonPrimitive?.booleanOrNull ?: false,
                )
            }.getOrNull()
            "sd_list" -> sendState(link)
            "sd_start" -> startStream(
                link,
                message["d"]?.jsonPrimitive?.contentOrNull ?: return,
                message["w"]?.jsonPrimitive?.intOrNull ?: 1280,
                message["h"]?.jsonPrimitive?.intOrNull ?: 720,
                StreamSettings.read(message),
            )
            "sd_cfg" -> streams[link.peerId]?.configure(StreamSettings.read(message))
            "sd_stop" -> if (streams.containsKey(link.peerId)) stopViewer(link.peerId, "closed on ${link.peerName}")
            "sd_full" -> streams[link.peerId]?.fullRequested = true
            "sd_ack" -> streams[link.peerId]?.ack(message["seq"]?.jsonPrimitive?.longOrNull?.toInt() ?: return)
        }
    }

    override fun onData(link: PeerLink, payload: ByteArray) {
        val s = _session.value ?: return
        if (s.peerId != link.peerId || s.endedReason != null) return
        val chunk = CapturedFrame.decode(payload) ?: run {
            logger("[screen] Malformed frame from ${link.peerName}")
            requestFullFrame(link.peerId)
            return
        }
        frameListener?.invoke(IncomingFrame(link.peerId, chunk.seq, chunk.frame, System.currentTimeMillis(), chunk.last))
    }

    private fun sendState(link: PeerLink) {
        val ask = link.access(Feature.SCREEN) == xo.core.service.Access.ASK
        val displays = if (link.isAllowed(Feature.SCREEN) || ask) localDisplays() else emptyList()
        link.sendControl("sd_state") {
            put("allowed", link.isAllowed(Feature.SCREEN) || ask)
            unavailableReason?.let { put("unavailable", it) }
            source?.let { put("maxFps", it.maxFps); put("method", it.method) }
            putJsonArray("displays") {
                displays.forEach { d ->
                    addJsonObject {
                        put("id", d.id); put("name", d.name); put("w", d.width); put("h", d.height)
                        put("primary", d.primary); put("virtual", d.virtual); put("hz", d.refreshHz)
                    }
                }
            }
        }
    }

    private fun displayFrom(o: JsonObject) = DisplayInfo(
        id = o["id"]!!.jsonPrimitive.content,
        name = o["name"]?.jsonPrimitive?.contentOrNull ?: "Display",
        width = o["w"]?.jsonPrimitive?.intOrNull ?: 0,
        height = o["h"]?.jsonPrimitive?.intOrNull ?: 0,
        primary = o["primary"]?.jsonPrimitive?.booleanOrNull == true,
        virtual = o["virtual"]?.jsonPrimitive?.booleanOrNull == true,
        refreshHz = o["hz"]?.jsonPrimitive?.intOrNull ?: 60,
    )

    fun shutdown() {
        streams.values.forEach { it.stop() }
        sender.shutdown()
        sender.awaitTermination(1, TimeUnit.SECONDS)
    }

    companion object {
        const val STALL_MS = 1_000L
        const val MAX_SIDE = 4096
        const val DISPLAY_POLL_MS = 3_000L
        /** Frames are sent in chunks of about this size, so pointer moves and acks never wait long behind them. */
        const val CHUNK_BYTES = 48 * 1024
        /** A source that waits for changes is asked to wait at most this long, so a stop is noticed quickly. */
        const val CAPTURE_WAIT_MS = 40
        const val POINTER_MS = 8L
        const val TICK_MS = 250L
        const val REFINE_AFTER_NS = 350_000_000L
        const val REFINE_TILES = 12
        const val RECONNECT_GIVE_UP_MS = 30_000L
    }
}
