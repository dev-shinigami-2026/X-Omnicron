package xo.core.messages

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
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import xo.core.service.Feature
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** A notification shown on a phone, as forwarded to a computer. */
data class DeviceNotification(
    /** Stable per notification on the phone; an update keeps the key. */
    val key: String,
    val peerId: String,
    val peerName: String,
    val app: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    /** The phone lets this notification be dismissed. */
    val clearable: Boolean,
)

/** What one connected device does with notifications, as seen from here. */
data class NotificationPeer(
    val peerId: String,
    val peerName: String,
    /** The other device forwards its notifications to us. Null: not told yet. */
    val sharingThere: Boolean?,
    /** This device can forward (a phone with notification access) and the user allowed that device. */
    val sharingHere: Boolean,
)

/**
 * Notification mirroring. A phone forwards the notifications it shows to computers whose user it
 * allowed ([Feature.NOTIFICATIONS] on the phone); the computer shows them and can dismiss one on
 * the phone. Nothing is stored on disk; at most [KEEP] per device are kept while connected.
 *
 * Messages: nt_state {on} (forwarding to you on/off), nt_post {key, app, title, text, at, clr},
 * nt_rm {key} (phone -> computer), nt_dismiss {key} (computer -> phone).
 */
class NotificationService(
    /** Set on a device that can read its own notifications (Android with notification access). */
    private val source: NotificationSource? = null,
    private val logger: (String) -> Unit = {},
) : PeerService {
    override val channel = 6
    override val controlPrefix = "nt_"

    /** The platform side that reads notifications and can dismiss them. */
    interface NotificationSource {
        /** Whether the user granted the OS permission (Android: notification access). */
        val available: Boolean
        /** Notifications showing right now, so a newly connected device starts complete. */
        fun current(): List<Posted>
        fun dismiss(key: String)
    }

    data class Posted(val key: String, val app: String, val title: String, val text: String, val postedAt: Long, val clearable: Boolean)

    private val links = ConcurrentHashMap<String, PeerLink>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-notifications").apply { isDaemon = true } }

    private val _received = MutableStateFlow<Map<String, List<DeviceNotification>>>(emptyMap())
    /** Notifications from each device, newest first. */
    val received: StateFlow<Map<String, List<DeviceNotification>>> = _received.asStateFlow()
    private val _peers = MutableStateFlow<Map<String, NotificationPeer>>(emptyMap())
    val peers: StateFlow<Map<String, NotificationPeer>> = _peers.asStateFlow()
    private val _arrived = MutableSharedFlow<DeviceNotification>(extraBufferCapacity = 32)
    /** Each new notification (not updates), for a pop-up. */
    val arrived: SharedFlow<DeviceNotification> = _arrived.asSharedFlow()

    val canForward: Boolean get() = source?.available == true

    // ------------------------------------------------------------------ forwarding side (phone)

    /** The phone posted or updated a notification. Safe on any thread. */
    fun posted(p: Posted) = worker.execute { forEachAllowed { it.sendControl("nt_post") { write(p) } } }

    /** The phone removed a notification. */
    fun removed(key: String) = worker.execute { forEachAllowed { it.sendControl("nt_rm") { put("key", key) } } }

    /** Notification access was granted or withdrawn on this phone: tell everyone and resend what's showing. */
    fun sourceChanged() = worker.execute { links.values.forEach { announce(it) } }

    private fun forEachAllowed(block: (PeerLink) -> Unit) {
        if (!canForward) return
        links.values.filter { it.isOpen && it.isAllowed(Feature.NOTIFICATIONS) }.forEach(block)
    }

    private fun announce(link: PeerLink) {
        val on = canForward && link.isAllowed(Feature.NOTIFICATIONS)
        setPeer(link) { it.copy(sharingHere = on) }
        link.sendControl("nt_state") { put("on", on) }
        if (on) runCatching { source?.current().orEmpty() }.getOrDefault(emptyList()).forEach { p -> link.sendControl("nt_post") { write(p) } }
    }

    private fun kotlinx.serialization.json.JsonObjectBuilder.write(p: Posted) {
        put("key", p.key); put("app", p.app.take(80)); put("title", p.title.take(300)); put("text", p.text.take(2000))
        put("at", p.postedAt); put("clr", p.clearable)
    }

    // ------------------------------------------------------------------ showing side (computer)

    /** Asks the phone to dismiss a notification (as swiping it away there would). */
    fun dismiss(peerId: String, key: String) {
        _received.update { m -> m + (peerId to m[peerId].orEmpty().filter { it.key != key }) }
        val link = links[peerId] ?: return
        worker.execute { link.sendControl("nt_dismiss") { put("key", key) } }
    }

    /** Clears this computer's list for [peerId]; the phone keeps its notifications. */
    fun clearShown(peerId: String) = _received.update { it - peerId }

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        setPeer(link) { it }
        worker.execute { announce(link) }
    }

    override fun onDisconnected(link: PeerLink) {
        if (links[link.peerId] === link) {
            links.remove(link.peerId)
            _peers.update { it - link.peerId }
            _received.update { it - link.peerId }
        }
    }

    override fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {
        if (feature == Feature.NOTIFICATIONS) worker.execute { announce(link) }
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        fun s(k: String) = message[k]?.jsonPrimitive?.contentOrNull
        when (type) {
            "nt_state" -> {
                val on = message["on"]?.jsonPrimitive?.booleanOrNull == true
                setPeer(link) { it.copy(sharingThere = on) }
                if (!on) _received.update { it - link.peerId }
            }
            "nt_post" -> {
                if (_peers.value[link.peerId]?.sharingThere != true) return
                val key = s("key") ?: return
                val n = DeviceNotification(
                    key, link.peerId, link.peerName, s("app").orEmpty(), s("title").orEmpty(), s("text").orEmpty(),
                    message["at"]?.jsonPrimitive?.longOrNull ?: System.currentTimeMillis(), message["clr"]?.jsonPrimitive?.booleanOrNull != false,
                )
                var isNew = false
                _received.update { m ->
                    val list = m[link.peerId].orEmpty()
                    isNew = list.none { it.key == key }
                    m + (link.peerId to (listOf(n) + list.filter { it.key != key }).take(KEEP))
                }
                if (isNew) _arrived.tryEmit(n)
            }
            "nt_rm" -> s("key")?.let { key -> _received.update { m -> m + (link.peerId to m[link.peerId].orEmpty().filter { it.key != key }) } }
            "nt_dismiss" -> {
                val key = s("key") ?: return
                if (!canForward || !link.isAllowed(Feature.NOTIFICATIONS)) return
                runCatching { source?.dismiss(key) }.onFailure { logger("[notifications] Could not dismiss: ${it.message}") }
            }
        }
    }

    private fun setPeer(link: PeerLink, change: (NotificationPeer) -> NotificationPeer) = _peers.update { m ->
        val current = m[link.peerId] ?: NotificationPeer(link.peerId, link.peerName, null, canForward && link.isAllowed(Feature.NOTIFICATIONS))
        m + (link.peerId to change(current.copy(peerName = link.peerName)))
    }

    companion object {
        const val KEEP = 100
    }
}
