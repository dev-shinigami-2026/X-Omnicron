package xo.core.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class MouseButton { LEFT, RIGHT, MIDDLE }

/** Puts input into this computer's desktop session (SendInput on Windows, Robot elsewhere). */
interface InputInjector {
    /** Why input can't be injected here, or null if it can. */
    val unavailableReason: String?
    fun move(dx: Int, dy: Int)
    /**
     * Puts the pointer at ([x], [y]), as fractions 0..1 of display [displayId] (an id from the
     * screen source). Returns false if that display is unknown here.
     */
    fun moveTo(displayId: String, x: Double, y: Double): Boolean = false
    fun button(button: MouseButton, down: Boolean)
    /** Wheel notches: positive [dy] scrolls up, positive [dx] scrolls right. */
    fun scroll(dy: Int, dx: Int)
    fun text(text: String)
    /** Presses the keys in order, then releases them in reverse (a shortcut such as ctrl+c). */
    fun keys(keys: List<String>)
}

/** Keys a controlling device may press. Anything else is refused. */
object Keys {
    val named = setOf(
        "ctrl", "alt", "shift", "win", "esc", "tab", "enter", "backspace", "delete", "insert", "space",
        "left", "right", "up", "down", "home", "end", "pageup", "pagedown", "printscreen", "capslock",
        "volumeup", "volumedown", "mute", "playpause", "nexttrack", "prevtrack",
    ) + ('a'..'z').map { it.toString() } + ('0'..'9').map { it.toString() } + (1..12).map { "f$it" }

    fun valid(keys: List<String>) = keys.isNotEmpty() && keys.size <= 4 && keys.all { it in named }
}

/** A device this one can control, as the controller's UI shows it. */
data class ControlTarget(
    val peerId: String,
    val peerName: String,
    /** The other device's user allowed this device to control it. */
    val allowed: Boolean,
    /** Why the other device can't be controlled at all (e.g. a phone), or null. */
    val unavailableReason: String?,
) {
    val usable get() = allowed && unavailableReason == null
}

/** A device currently controlling this one (shown as a persistent indicator). */
data class ActiveController(val peerId: String, val peerName: String, val since: Long, val lastInputAt: Long)

/**
 * Remote mouse and keyboard (PRD: remote control). One service plays both roles:
 *  - controlled side: injects input only from devices granted [Feature.REMOTE_CONTROL] here,
 *    and publishes [controllers] so the UI can always show who is in control;
 *  - controller side: [move], [click], [scroll], [type], [press] to a [targets] device.
 *
 * Messages: rc_state {allowed, unavailable?} (controlled -> controller), rc_open {on},
 * rc_m {dx, dy}, rc_a {d, x, y} (absolute, 0..1 of display d), rc_b {b, down}, rc_c {b, n}, rc_s {dy, dx}, rc_t {text}, rc_k {keys[]}.
 */
class RemoteControlService(
    private val injector: InputInjector?,
    private val logger: (String) -> Unit = {},
) : PeerService {
    override val channel = 3
    override val controlPrefix = "rc_"
    /** The web viewer's touch and keyboard control this computer (as a controller only). */
    override val supportsBrowser = true

    private val links = ConcurrentHashMap<String, PeerLink>()
    private val sender: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "xo-remote").apply { isDaemon = true } }
    private val input = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-inject").apply { isDaemon = true } }

    private val _targets = MutableStateFlow<Map<String, ControlTarget>>(emptyMap())
    /** Devices this one could control. */
    val targets: StateFlow<Map<String, ControlTarget>> = _targets.asStateFlow()

    private val _controllers = MutableStateFlow<Map<String, ActiveController>>(emptyMap())
    /** Devices controlling this one right now. */
    val controllers: StateFlow<Map<String, ActiveController>> = _controllers.asStateFlow()

    /** Whether this device can be controlled at all. */
    val canBeControlled get() = injector != null && injector.unavailableReason == null
    val unavailableReason get() = if (injector == null) "This device can't be controlled remotely" else injector.unavailableReason

    // Pointer movement is summed and sent at most every MOVE_MS, so a finger producing
    // hundreds of events a second becomes a smooth, light stream.
    private val pendingDx = AtomicInteger()
    private val pendingDy = AtomicInteger()
    @Volatile private var moveTarget: String? = null
    // Absolute pointing (touch on a mirrored screen): only the newest position matters.
    private val pendingPoint = java.util.concurrent.atomic.AtomicReference<Pair<String, Triple<String, Double, Double>>?>(null)

    init {
        sender.scheduleWithFixedDelay({ flushMove() }, MOVE_MS, MOVE_MS, TimeUnit.MILLISECONDS)
        sender.scheduleWithFixedDelay({ expireControllers() }, 1, 1, TimeUnit.SECONDS)
    }

    // ------------------------------------------------------------------ controller side (safe on a UI thread)

    /** The touchpad screen for [peerId] opened or closed: the other device shows / hides its indicator. */
    fun setOpen(peerId: String, open: Boolean) = post(peerId) { it.sendControl("rc_open") { put("on", open) } }

    /** Only adds up the movement; the sender thread sends it (never the caller's thread). */
    fun move(peerId: String, dx: Int, dy: Int) {
        moveTarget = peerId
        pendingDx.addAndGet(dx)
        pendingDy.addAndGet(dy)
    }

    /** Points at a spot of [displayId] on [peerId] (fractions 0..1). Only stored; the sender thread sends it. */
    fun pointAt(peerId: String, displayId: String, x: Double, y: Double) {
        pendingPoint.set(peerId to Triple(displayId, x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0)))
    }

    fun click(peerId: String, button: MouseButton, count: Int = 1) = post(peerId) { flushMove(); it.sendControl("rc_c") { put("b", button.name); put("n", count) } }
    fun buttonDown(peerId: String, button: MouseButton, down: Boolean) = post(peerId) { flushMove(); it.sendControl("rc_b") { put("b", button.name); put("down", down) } }
    fun scroll(peerId: String, dy: Int, dx: Int = 0) = post(peerId) { it.sendControl("rc_s") { put("dy", dy); put("dx", dx) } }
    fun type(peerId: String, text: String) = post(peerId) { if (text.isNotEmpty()) it.sendControl("rc_t") { put("text", text.take(10_000)) } }
    fun press(peerId: String, vararg keys: String) = post(peerId) { it.sendControl("rc_k") { putJsonArray("keys") { keys.forEach { k -> add(k) } } } }

    private fun post(peerId: String, action: (PeerLink) -> Unit) {
        sender.execute {
            val link = links[peerId]?.takeIf { it.isOpen } ?: return@execute
            runCatching { action(link) }
        }
    }

    private fun flushMove() {
        pendingPoint.getAndSet(null)?.let { (peer, p) ->
            links[peer]?.takeIf { it.isOpen }?.sendControl("rc_a") { put("d", p.first); put("x", p.second); put("y", p.third) }
        }
        val target = moveTarget ?: return
        val dx = pendingDx.getAndSet(0)
        val dy = pendingDy.getAndSet(0)
        if (dx == 0 && dy == 0) return
        links[target]?.takeIf { it.isOpen }?.sendControl("rc_m") { put("dx", dx); put("dy", dy) }
    }

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        sender.execute { sendState(link) }
    }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] !== link) return
        links.remove(link.peerId)
        _targets.update { it - link.peerId }
        endControl(link.peerId, "disconnected")
    }

    override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {
        if (feature != Feature.REMOTE_CONTROL && feature != Feature.KEYBOARD) return
        sendState(link)
        if (!allowed) endControl(link.peerId, "permission withdrawn")
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        if (type == "rc_state") {
            val t = ControlTarget(
                peerId = link.peerId,
                peerName = link.peerName,
                allowed = message["allowed"]?.jsonPrimitive?.booleanOrNull == true,
                unavailableReason = message["unavailable"]?.jsonPrimitive?.contentOrNull,
            )
            _targets.update { it + (link.peerId to t) }
            return
        }
        // Everything else is input for this device.
        if (!link.request(Feature.REMOTE_CONTROL) || !canBeControlled) {
            logger("[remote] Refused input from ${link.peerName}: not allowed on this device")
            sendState(link)
            return
        }
        val inj = injector ?: return
        if (type == "rc_open") {
            if (message["on"]?.jsonPrimitive?.booleanOrNull == true) markActive(link) else endControl(link.peerId, "closed the touchpad")
            return
        }
        markActive(link)
        input.execute {
            try {
                when (type) {
                    "rc_m" -> inj.move(clamp(message, "dx"), clamp(message, "dy"))
                    "rc_a" -> {
                        val d = message["d"]?.jsonPrimitive?.contentOrNull
                        val x = message["x"]?.jsonPrimitive?.doubleOrNull
                        val y = message["y"]?.jsonPrimitive?.doubleOrNull
                        if (d != null && x != null && y != null) inj.moveTo(d, x.coerceIn(0.0, 1.0), y.coerceIn(0.0, 1.0))
                    }
                    "rc_b" -> button(message)?.let { b -> inj.button(b, message["down"]?.jsonPrimitive?.booleanOrNull == true) }
                    "rc_c" -> button(message)?.let { b ->
                        repeat((message["n"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 3)) { inj.button(b, true); inj.button(b, false) }
                    }
                    "rc_s" -> inj.scroll(clamp(message, "dy", 50), clamp(message, "dx", 50))
                    "rc_t" -> if (link.request(Feature.KEYBOARD)) message["text"]?.jsonPrimitive?.contentOrNull?.take(10_000)?.let(inj::text)
                    "rc_k" -> {
                        val keys = runCatching { message["keys"]!!.jsonArray.map { it.jsonPrimitive.content.lowercase() } }.getOrNull()
                        when {
                            !link.request(Feature.KEYBOARD) -> logger("[remote] Refused keys from ${link.peerName}: keyboard not allowed")
                            keys != null && Keys.valid(keys) -> inj.keys(keys)
                            else -> logger("[remote] Refused keys $keys from ${link.peerName}")
                        }
                    }
                }
            } catch (e: Exception) {
                logger("[remote] Input failed: ${e.message}")
            }
        }
    }

    // ------------------------------------------------------------------ controlled side

    /** Stops [peerId]'s control session here (the indicator's Stop button also withdraws permission). */
    fun endControl(peerId: String, reason: String) {
        if (_controllers.value.containsKey(peerId)) {
            _controllers.update { it - peerId }
            logger("[remote] Control by ${links[peerId]?.peerName ?: peerId} ended: $reason")
        }
    }

    private fun markActive(link: PeerLink) {
        val now = System.currentTimeMillis()
        _controllers.update { m ->
            val c = m[link.peerId]
            if (c == null) logger("[remote] ${link.peerName} is now controlling this device")
            m + (link.peerId to (c?.copy(lastInputAt = now) ?: ActiveController(link.peerId, link.peerName, now, now)))
        }
    }

    /** A controller that sent nothing for a while (and didn't say goodbye) is no longer shown. */
    private fun expireControllers() {
        val now = System.currentTimeMillis()
        _controllers.value.values.filter { now - it.lastInputAt > IDLE_MS && links[it.peerId]?.isOpen != true }
            .forEach { endControl(it.peerId, "idle") }
    }

    private fun sendState(link: PeerLink) {
        link.sendControl("rc_state") {
            // "Ask every time" lets the other device try; its first input asks the user here.
            val ask = link.access(Feature.REMOTE_CONTROL) == xo.core.service.Access.ASK
            put("allowed", link.isAllowed(Feature.REMOTE_CONTROL) || ask)
            if (ask && !link.isAllowed(Feature.REMOTE_CONTROL)) put("ask", true)
            unavailableReason?.let { put("unavailable", it) }
        }
    }

    private fun button(m: JsonObject) = m["b"]?.jsonPrimitive?.contentOrNull?.let { runCatching { MouseButton.valueOf(it) }.getOrNull() }

    private fun clamp(m: JsonObject, key: String, limit: Int = 5_000) = (m[key]?.jsonPrimitive?.intOrNull ?: 0).coerceIn(-limit, limit)

    private companion object {
        const val MOVE_MS = 12L
        const val IDLE_MS = 30_000L
    }
}
