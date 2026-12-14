package xo.core.service

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder

/**
 * A live, authenticated, encrypted link to a *trusted, connected* device, as seen by a feature
 * engine (file transfer, and later clipboard, remote input, screen...).
 */
interface PeerLink {
    val peerId: String
    val peerName: String
    val isOpen: Boolean

    /** True when the link runs over a USB cable (the adb tunnel) rather than a network. */
    val wired: Boolean get() = false

    /** Sends a control message. Its "t" field is [type]. Returns false if the link is gone. */
    fun sendControl(type: String, body: JsonObjectBuilder.() -> Unit = {}): Boolean

    /** Sends a binary frame on this service's channel. Returns false if the link is gone. */
    fun sendData(payload: ByteArray): Boolean

    /** Whether the user of THIS device allowed the peer to use [feature] here right now (see [Feature]). */
    fun isAllowed(feature: String): Boolean

    /** The user's choice for [feature]: allowed, ask every time, or blocked. */
    fun access(feature: String): Access = if (isAllowed(feature)) Access.ALLOWED else Access.BLOCKED

    /**
     * Call at the moment the peer starts using [feature]. True if it may. For "ask every time"
     * the user here is asked (once at a time) and this returns false until they agree; the
     * service then hears [PeerService.onPermissionChanged].
     */
    fun request(feature: String): Boolean = isAllowed(feature)
}

/** A user's choice for one feature and one device. */
enum class Access(val label: String) {
    ALLOWED("Allowed"), ASK("Ask every time"), BLOCKED("Blocked");

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name }
    }
}

/**
 * Features that need the user's permission per device. After pairing everything is blocked,
 * except receiving files, which asks every time, and messages, which are allowed (they are
 * only shown).
 */
object Feature {
    /** Send files to this device. */
    const val FILES = "files"
    /** Type text and press keys on this computer (needs [REMOTE_CONTROL] too). */
    const val KEYBOARD = "keyboard"
    /** Exchange clipboard text with the device. */
    const val CLIPBOARD = "clipboard"
    /** Let the device move the mouse, click and type on this computer. */
    const val REMOTE_CONTROL = "remote_control"
    /** Let the device see this computer's screen (mirror or extended display). */
    const val SCREEN = "screen"
    /** Send text messages and links here. */
    const val MESSAGES = "messages"
    /** Let the device see this device's notifications (a phone forwarding them to a computer). */
    const val NOTIFICATIONS = "notifications"

    /** In the order settings show them. */
    val ALL = listOf(FILES, MESSAGES, CLIPBOARD, NOTIFICATIONS, SCREEN, REMOTE_CONTROL, KEYBOARD)

    fun label(f: String) = when (f) {
        FILES -> "Send files here"
        CLIPBOARD -> "Shared clipboard"
        SCREEN -> "See this screen (mirror or second monitor)"
        REMOTE_CONTROL -> "Control the mouse"
        KEYBOARD -> "Type on the keyboard"
        MESSAGES -> "Send messages and links here"
        NOTIFICATIONS -> "See this device's notifications"
        else -> f
    }

    fun shortLabel(f: String) = when (f) {
        FILES -> "Files"
        CLIPBOARD -> "Clipboard"
        SCREEN -> "Screen"
        REMOTE_CONTROL -> "Mouse"
        KEYBOARD -> "Keyboard"
        MESSAGES -> "Messages"
        NOTIFICATIONS -> "Notifications"
        else -> f
    }

    /** What a feature is set to when the user hasn't chosen. */
    fun default(f: String) = when (f) {
        FILES -> Access.ASK
        // A message is only shown; nothing opens unless the user chooses to.
        MESSAGES -> Access.ALLOWED
        else -> Access.BLOCKED
    }

    /** Whether "ask every time" makes sense for [f]. */
    // The clipboard and notifications change all the time: asking each time would be useless.
    fun canAsk(f: String) = f != CLIPBOARD && f != NOTIFICATIONS
}

/**
 * A feature engine plugged into the node. The node only ever calls it for sessions that are
 * paired AND connected, so an untrusted device can never reach a service.
 *
 * Callbacks run on the session's reader thread: keep them short, and never block on sending
 * a large amount of data there (use your own worker for that).
 */
interface PeerService {
    /** Data-frame channel number, unique per service (1..255). */
    val channel: Int

    /** Control-message types this service owns are those starting with this prefix. */
    val controlPrefix: String

    /**
     * Whether a web browser using the web viewer (e.g. an iPad) may reach this service. Off unless
     * a service is made for it: a browser device never sees the others at all.
     */
    val supportsBrowser: Boolean get() = false

    fun onConnected(link: PeerLink) {}

    /** [link] is the session that ended; a newer session to the same peer may already be up. */
    fun onDisconnected(link: PeerLink) {}
    fun onControl(link: PeerLink, type: String, message: JsonObject) {}
    fun onData(link: PeerLink, payload: ByteArray) {}

    /** The user here granted or withdrew [feature] for the device behind [link]. */
    fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {}
}
