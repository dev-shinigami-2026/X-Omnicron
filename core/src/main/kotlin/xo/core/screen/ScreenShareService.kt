package xo.core.screen

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One display of the sharing computer. [virtual] displays exist only for another device (extended mode). */
data class DisplayInfo(val id: String, val name: String, val width: Int, val height: Int, val primary: Boolean, val virtual: Boolean)

/** One JPEG-compressed rectangle of a frame. */
class Tile(val x: Int, val y: Int, val w: Int, val h: Int, val jpeg: ByteArray)

/**
 * A captured display, [width] x [height] after scaling. [tiles] are only the parts that changed
 * since the previous frame (all of them for a full frame); the viewer paints them over its picture.
 */
class CapturedFrame(val width: Int, val height: Int, val tiles: List<Tile>) {
    /** Wire form: [w u16][h u16][n u16] then per tile [x u16][y u16][w u16][h u16][len i32][jpeg]. */
    fun encode(seq: Int): ByteArray {
        val size = 4 + 6 + tiles.sumOf { 12 + it.jpeg.size }
        val b = ByteBuffer.allocate(size).putInt(seq).putShort(width.toShort()).putShort(height.toShort()).putShort(tiles.size.toShort())
        for (t in tiles) b.putShort(t.x.toShort()).putShort(t.y.toShort()).putShort(t.w.toShort()).putShort(t.h.toShort()).putInt(t.jpeg.size).put(t.jpeg)
        return b.array()
    }

    companion object {
        /** Parses a data frame; null if it is malformed. */
        fun decode(payload: ByteArray): Pair<Int, CapturedFrame>? = runCatching {
            val b = ByteBuffer.wrap(payload)
            val seq = b.int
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
            seq to CapturedFrame(w, h, tiles)
        }.getOrNull()
    }
}

/** Captures this computer's displays (GDI on Windows, Robot elsewhere). */
interface ScreenSource {
    /** Why the screen can't be shared here, or null if it can. */
    val unavailableReason: String?
    fun displays(): List<DisplayInfo>

    /**
     * Captures [displayId] with the mouse pointer, scaled down when it is much larger than [maxW] x [maxH]
     * (the viewer scales the rest; a picture is never enlarged).
     * Returns only the tiles that changed since the previous capture, null if none did, or every
     * tile when [force] (a new viewer, or one that lost track).
     */
    fun capture(displayId: String, maxW: Int, maxH: Int, quality: Float, force: Boolean): CapturedFrame?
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
) {
    val usable get() = allowed && unavailableReason == null && displays.isNotEmpty()
}

/** A frame received by the viewer. [seq] must be acknowledged with [ScreenShareService.shown] once drawn. */
class IncomingFrame(val peerId: String, val seq: Int, val frame: CapturedFrame, val receivedAt: Long)

/** The viewer's current session. */
data class ViewSession(
    val peerId: String,
    val peerName: String,
    val displayId: String,
    val startedAt: Long,
    /** Set when the other device ended the session; the UI shows it and closes. */
    val endedReason: String? = null,
)

/** A device viewing this one's screen right now (shown so sharing never happens unnoticed). */
data class ActiveViewer(
    val peerId: String,
    val peerName: String,
    val displayId: String,
    val since: Long,
    val fps: Int = 0,
    val bytesPerSecond: Long = 0,
)

/**
 * Screen sharing (PRD: phone as a second monitor). One service plays both roles:
 *  - source (a computer): streams a display to devices granted [Feature.SCREEN] here;
 *  - viewer (a phone): [start] / [stop] a stream and acknowledge every drawn frame.
 *
 * Frames are JPEG tiles (only the changed parts of the screen); at most [MAX_IN_FLIGHT] are unacknowledged at once, so a slow
 * network or phone drops frames instead of building up a delay. Unchanged screens send nothing.
 *
 * Messages: sd_state {allowed, displays[], unavailable?} (source -> viewer), sd_start {d, w, h},
 * sd_stop, sd_ack {seq}, sd_full, sd_list (viewer -> source), sd_end {reason} (source -> viewer).
 * Data frame: [seq: int32] + [CapturedFrame.encode].
 */
class ScreenShareService(
    private val source: ScreenSource?,
    private val logger: (String) -> Unit = {},
) : PeerService {
    override val channel = 4
    override val controlPrefix = "sd_"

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

    /**
     * Receives every frame, in order, on the network thread: frames are updates to the previous
     * picture, so none may be skipped. Hand them to a drawing thread and call [shown] when drawn.
     */
    @Volatile var frameListener: ((IncomingFrame) -> Unit)? = null

    /** Starts showing [displayId] of [peerId], sized for a [maxW] x [maxH] screen. */
    fun start(peerId: String, displayId: String, maxW: Int, maxH: Int) {
        val name = links[peerId]?.peerName ?: _targets.value[peerId]?.peerName ?: peerId
        _session.value = ViewSession(peerId, name, displayId, System.currentTimeMillis())
        post(peerId) { it.sendControl("sd_start") { put("d", displayId); put("w", maxW); put("h", maxH) } }
    }

    fun stop(peerId: String) {
        if (_session.value?.peerId == peerId) _session.value = null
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
                    logger("[screen] Displays changed: ${now.joinToString { "${it.name} ${it.width}x${it.height}" }}")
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
        s.running = false
        _viewers.update { it - peerId }
        logger("[screen] ${s.link.peerName} stopped viewing this screen: $reason")
        sender.execute { runCatching { s.link.sendControl("sd_end") { put("reason", reason) } } }
    }

    /** Streams one display to one viewer on its own thread, paced by the viewer's acknowledgements. */
    private inner class Stream(val link: PeerLink, val displayId: String, val maxW: Int, val maxH: Int) {
        @Volatile var running = true
        @Volatile var lastAcked = 0
        @Volatile var lastAckAt = System.currentTimeMillis()
        @Volatile var fullRequested = true
        private var seq = 0
        private val lock = Object()

        fun ack(n: Int) = synchronized(lock) {
            if (n > lastAcked) lastAcked = n
            lastAckAt = System.currentTimeMillis()
            lock.notifyAll()
        }

        fun run() {
            val src = source ?: return
            var frames = 0
            var bytes = 0L
            var windowStart = System.currentTimeMillis()
            var lastSent = 0L
            while (running && link.isOpen) {
                synchronized(lock) {
                    // Wait until the viewer caught up; a viewer that stopped answering gets one more chance per second.
                    while (running && seq - lastAcked >= MAX_IN_FLIGHT && System.currentTimeMillis() - lastAckAt < STALL_MS) lock.wait(50)
                    if (seq - lastAcked >= MAX_IN_FLIGHT) { lastAcked = seq; lastAckAt = System.currentTimeMillis() }
                }
                if (!running) break
                val wait = FRAME_MS - (System.currentTimeMillis() - lastSent)
                if (wait > 0) Thread.sleep(wait)
                if (!running || !link.isAllowed(Feature.SCREEN)) break
                val frame = try {
                    val force = fullRequested
                    fullRequested = false
                    src.capture(displayId, maxW, maxH, QUALITY, force)
                } catch (e: Exception) {
                    logger("[screen] Capture failed: ${e.message}")
                    stopViewer(link.peerId, "the screen could not be captured (${e.message})")
                    break
                }
                lastSent = System.currentTimeMillis()
                if (frame != null) {
                    seq++
                    val payload = frame.encode(seq)
                    if (!link.sendData(payload)) break
                    frames++
                    bytes += payload.size
                }
                val now = System.currentTimeMillis()
                if (now - windowStart >= 1000) {
                    val f = (frames * 1000 / (now - windowStart)).toInt()
                    val b = bytes * 1000 / (now - windowStart)
                    _viewers.update { m -> m[link.peerId]?.let { m + (link.peerId to it.copy(fps = f, bytesPerSecond = b)) } ?: m }
                    frames = 0; bytes = 0; windowStart = now
                }
            }
            if (streams[link.peerId] === this) {
                streams.remove(link.peerId)
                _viewers.update { it - link.peerId }
            }
        }
    }

    private fun startStream(link: PeerLink, displayId: String, w: Int, h: Int) {
        if (!link.isAllowed(Feature.SCREEN) || !canShare) {
            logger("[screen] Refused screen request from ${link.peerName}: not allowed on this device")
            sendState(link)
            link.sendControl("sd_end") { put("reason", "screen sharing isn't allowed for this device on the computer") }
            return
        }
        val display = localDisplays().firstOrNull { it.id == displayId }
        if (display == null) {
            link.sendControl("sd_end") { put("reason", "that display no longer exists") }
            sendState(link)
            return
        }
        streams.remove(link.peerId)?.running = false
        val s = Stream(link, displayId, w.coerceIn(320, MAX_SIDE), h.coerceIn(240, MAX_SIDE))
        streams[link.peerId] = s
        val now = System.currentTimeMillis()
        _viewers.update { it + (link.peerId to ActiveViewer(link.peerId, link.peerName, displayId, now)) }
        logger("[screen] ${link.peerName} is now viewing ${display.name}")
        thread(name = "xo-screen-${link.peerId.take(4)}", isDaemon = true) { s.run() }
    }

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        sender.execute { runCatching { sendState(link) } }
    }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] !== link) return
        links.remove(link.peerId)
        _targets.update { it - link.peerId }
        streams[link.peerId]?.let { if (it.link === link) stopViewer(link.peerId, "disconnected") }
        _session.value?.takeIf { it.peerId == link.peerId && it.endedReason == null }?.let {
            _session.value = it.copy(endedReason = "${link.peerName} disconnected")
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
                ))
            }
            "sd_end" -> _session.value?.takeIf { it.peerId == link.peerId }?.let {
                _session.value = it.copy(endedReason = message["reason"]?.jsonPrimitive?.contentOrNull ?: "ended by ${link.peerName}")
            }
            "sd_list" -> sendState(link)
            "sd_start" -> startStream(
                link,
                message["d"]?.jsonPrimitive?.contentOrNull ?: return,
                message["w"]?.jsonPrimitive?.intOrNull ?: 1280,
                message["h"]?.jsonPrimitive?.intOrNull ?: 720,
            )
            "sd_stop" -> if (streams.containsKey(link.peerId)) stopViewer(link.peerId, "closed on ${link.peerName}")
            "sd_full" -> streams[link.peerId]?.fullRequested = true
            "sd_ack" -> streams[link.peerId]?.ack(message["seq"]?.jsonPrimitive?.longOrNull?.toInt() ?: return)
        }
    }

    override fun onData(link: PeerLink, payload: ByteArray) {
        val s = _session.value ?: return
        if (s.peerId != link.peerId || s.endedReason != null) return
        val (seq, frame) = CapturedFrame.decode(payload) ?: run {
            logger("[screen] Malformed frame from ${link.peerName}")
            requestFullFrame(link.peerId)
            return
        }
        frameListener?.invoke(IncomingFrame(link.peerId, seq, frame, System.currentTimeMillis()))
    }

    private fun sendState(link: PeerLink) {
        val displays = if (link.isAllowed(Feature.SCREEN)) localDisplays() else emptyList()
        link.sendControl("sd_state") {
            put("allowed", link.isAllowed(Feature.SCREEN))
            unavailableReason?.let { put("unavailable", it) }
            putJsonArray("displays") {
                displays.forEach { d ->
                    addJsonObject {
                        put("id", d.id); put("name", d.name); put("w", d.width); put("h", d.height)
                        put("primary", d.primary); put("virtual", d.virtual)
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
    )

    fun shutdown() {
        streams.values.forEach { it.running = false }
        sender.shutdown()
        sender.awaitTermination(1, TimeUnit.SECONDS)
    }

    companion object {
        const val MAX_IN_FLIGHT = 2
        const val STALL_MS = 1_000L
        const val FRAME_MS = 33L // At most ~30 frames a second.
        const val QUALITY = 0.65f
        const val MAX_SIDE = 2560
        const val DISPLAY_POLL_MS = 3_000L
    }
}
