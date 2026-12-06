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

    /** Sends a control message. Its "t" field is [type]. Returns false if the link is gone. */
    fun sendControl(type: String, body: JsonObjectBuilder.() -> Unit = {}): Boolean

    /** Sends a binary frame on this service's channel. Returns false if the link is gone. */
    fun sendData(payload: ByteArray): Boolean

    /** Whether the user of THIS device allowed the peer to use [feature] here (see [Feature]). */
    fun isAllowed(feature: String): Boolean
}

/** Features that need the user's explicit permission per device. All are off after pairing. */
object Feature {
    /** Exchange clipboard text with the device. */
    const val CLIPBOARD = "clipboard"
    /** Let the device move the mouse, click and type on this computer. */
    const val REMOTE_CONTROL = "remote_control"
    /** Let the device see this computer's screen (mirror or extended display). */
    const val SCREEN = "screen"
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

    fun onConnected(link: PeerLink) {}

    /** [link] is the session that ended; a newer session to the same peer may already be up. */
    fun onDisconnected(link: PeerLink) {}
    fun onControl(link: PeerLink, type: String, message: JsonObject) {}
    fun onData(link: PeerLink, payload: ByteArray) {}

    /** The user here granted or withdrew [feature] for the device behind [link]. */
    fun onPermissionChanged(link: PeerLink, feature: String, allowed: Boolean) {}
}
