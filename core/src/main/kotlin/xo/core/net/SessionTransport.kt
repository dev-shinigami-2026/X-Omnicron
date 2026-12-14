package xo.core.net

import java.net.InetAddress

/**
 * What a session needs from the connection under it: an authenticated peer, and a way to send
 * and receive whole messages. Two kinds exist:
 *  - [SecureChannel]: another X Omnicron app (TLS + the signed handshake + pairing code);
 *  - [xo.core.web.BrowserChannel]: a web browser using the web viewer (HTTPS from this device's
 *    local certificate authority + a signed hello from a key the browser keeps).
 *
 * Pairing, the connection password, permissions, history and revoking work the same for both.
 */
interface SessionTransport {
    /** The peer's identity public key (X.509 SubjectPublicKeyInfo); [peerId] is derived from it. */
    val peerPublicKey: ByteArray
    val peerId: String
    val peerName: String
    val peerOs: String
    /** The port the peer listens on for X Omnicron connections; 0 if it doesn't (a browser). */
    val peerPort: Int
    /** The 6-digit code both screens show while pairing. */
    val pairingCode: String
    /** A secret both sides derive from this connection; binds password proofs to it. */
    val binding: ByteArray
    /** The transport security, shown to the user, e.g. "TLS 1.3 · TLS_AES_256_GCM_SHA384". */
    val security: String
    val localAddress: InetAddress?
    val remoteAddress: InetAddress?
    val remotePort: Int

    /** The peer is a web browser (the web viewer), not an X Omnicron app. */
    val isBrowser: Boolean get() = false

    /** A [receive] that waits longer than this fails, so a dead link is noticed. */
    fun setReadTimeout(ms: Int)

    /** Thread-safe. */
    fun send(plain: ByteArray)

    /** Must only be called from a single reader thread. Throws when the connection is gone. */
    fun receive(): ByteArray

    fun close()
}
