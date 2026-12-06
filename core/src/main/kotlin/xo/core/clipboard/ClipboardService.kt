package xo.core.clipboard

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** The platform clipboard. Text only for now. */
interface ClipboardAccess {
    /** Current clipboard text, or null if empty, not text, or not readable right now. */
    fun read(): String?
    fun write(text: String)
}

/** Clipboard sharing with one device, as the UI shows it. */
data class ClipboardPeer(
    val peerId: String,
    val peerName: String,
    /** The user here allowed sharing with this device. */
    val enabledHere: Boolean,
    /** The other device's user allowed sharing with us (null: not told yet). */
    val enabledThere: Boolean?,
    val lastSentAt: Long? = null,
    val lastReceivedAt: Long? = null,
    val lastReceivedChars: Int? = null,
) {
    val active get() = enabledHere && enabledThere == true
}

sealed class ClipboardEvent {
    data class Received(val peerName: String, val chars: Int) : ClipboardEvent()
    data class Sent(val peerName: String, val chars: Int) : ClipboardEvent()
    data class Failed(val message: String) : ClipboardEvent()
}

/**
 * Shares clipboard text between trusted devices. Sharing is active with a device only while
 * the users of BOTH devices have turned it on for each other ([Feature.CLIPBOARD]).
 *
 * Messages: cb_state {on} whenever the local permission changes or a device connects, and
 * cb_text {text} for a new clipboard. Text that was just received is never echoed back.
 */
class ClipboardService(
    private val clipboard: ClipboardAccess,
    private val logger: (String) -> Unit = {},
) : PeerService {
    override val channel = 2
    override val controlPrefix = "cb_"

    private val links = ConcurrentHashMap<String, PeerLink>()
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-clipboard").apply { isDaemon = true } }

    private val _peers = MutableStateFlow<Map<String, ClipboardPeer>>(emptyMap())
    val peers: StateFlow<Map<String, ClipboardPeer>> = _peers.asStateFlow()
    private val _events = MutableSharedFlow<ClipboardEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ClipboardEvent> = _events.asSharedFlow()

    /** The last text that crossed the link either way: seeing it again locally is not a new copy. */
    @Volatile private var lastShared: String? = null

    /**
     * The platform saw the clipboard change (desktop: polling; Android: when the app has
     * focus, since Android hides the clipboard from background apps). Safe on a UI thread.
     */
    fun localChanged(text: String?) {
        if (text.isNullOrEmpty() || text == lastShared) return
        if (text.length > MAX_CHARS) return
        lastShared = text
        worker.execute { broadcast(text) }
    }

    /** Sends the current clipboard to one device now (the "Send clipboard" button). Safe on a UI thread. */
    fun sendNow(peerId: String, text: String?) {
        worker.execute {
            val link = links[peerId]?.takeIf { it.isOpen } ?: return@execute
            when {
                text.isNullOrEmpty() -> _events.tryEmit(ClipboardEvent.Failed("The clipboard is empty or not text"))
                text.length > MAX_CHARS -> _events.tryEmit(ClipboardEvent.Failed("Clipboard text is too long (over 1 MB)"))
                !link.isAllowed(Feature.CLIPBOARD) -> _events.tryEmit(ClipboardEvent.Failed("Turn on clipboard sharing with ${link.peerName} first"))
                _peers.value[peerId]?.enabledThere != true -> _events.tryEmit(ClipboardEvent.Failed("${link.peerName} hasn't turned on clipboard sharing with this device"))
                else -> {
                    lastShared = text
                    send(link, text)
                }
            }
        }
    }

    private fun broadcast(text: String) {
        for (link in links.values) {
            if (link.isOpen && link.isAllowed(Feature.CLIPBOARD) && _peers.value[link.peerId]?.enabledThere == true) send(link, text)
        }
    }

    private fun send(link: PeerLink, text: String) {
        if (link.sendControl("cb_text") { put("text", text) }) {
            setPeer(link) { it.copy(lastSentAt = System.currentTimeMillis()) }
            _events.tryEmit(ClipboardEvent.Sent(link.peerName, text.length))
            logger("[clipboard] Sent ${text.length} characters to ${link.peerName}")
        }
    }

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        setPeer(link) { it.copy(enabledHere = link.isAllowed(Feature.CLIPBOARD), enabledThere = null) }
        worker.execute { link.sendControl("cb_state") { put("on", link.isAllowed(Feature.CLIPBOARD)) } }
    }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] === link) {
            links.remove(link.peerId)
            _peers.update { it - link.peerId }
        }
    }

    override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {
        if (feature != Feature.CLIPBOARD) return
        setPeer(link) { it.copy(enabledHere = allowed) }
        link.sendControl("cb_state") { put("on", allowed) }
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        when (type) {
            "cb_state" -> setPeer(link) { it.copy(enabledThere = message["on"]?.jsonPrimitive?.booleanOrNull == true) }
            "cb_text" -> {
                val text = message["text"]?.jsonPrimitive?.contentOrNull ?: return
                if (!link.isAllowed(Feature.CLIPBOARD)) {
                    logger("[clipboard] Ignored clipboard from ${link.peerName}: sharing is off here")
                    link.sendControl("cb_state") { put("on", false) }
                    return
                }
                if (text.isEmpty() || text.length > MAX_CHARS) return
                lastShared = text
                try {
                    clipboard.write(text)
                } catch (e: Exception) {
                    _events.tryEmit(ClipboardEvent.Failed("Could not set the clipboard: ${e.message}"))
                    return
                }
                setPeer(link) { it.copy(lastReceivedAt = System.currentTimeMillis(), lastReceivedChars = text.length) }
                _events.tryEmit(ClipboardEvent.Received(link.peerName, text.length))
                logger("[clipboard] Received ${text.length} characters from ${link.peerName}")
            }
        }
    }

    private fun setPeer(link: PeerLink, change: (ClipboardPeer) -> ClipboardPeer) {
        _peers.update { m ->
            val current = m[link.peerId] ?: ClipboardPeer(link.peerId, link.peerName, link.isAllowed(Feature.CLIPBOARD), null)
            m + (link.peerId to change(current.copy(peerName = link.peerName)))
        }
    }

    companion object {
        const val MAX_CHARS = 1_000_000
    }
}
