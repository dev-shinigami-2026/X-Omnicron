package xo.core.web

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xo.core.crypto.Crypto
import xo.core.net.HandshakeException
import xo.core.net.SessionTransport
import java.io.IOException
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Whole binary messages to and from one browser, e.g. a WebSocket. The web viewer's server
 * provides it; the channel never sees HTTP or WebSocket details.
 */
interface MessagePipe {
    /** Thread-safe. */
    fun send(message: ByteArray)

    /** The next message, or null once the browser closed the connection. One reader thread only. */
    fun receive(): ByteArray?

    fun close()
    fun setReadTimeout(ms: Int)
    val localAddress: InetAddress?
    val remoteAddress: InetAddress?
    val remotePort: Int
}

/**
 * A web browser connected to the web viewer, as a session sees it (see [SessionTransport]).
 *
 * The page arrived over HTTPS with a certificate from this device's local certificate authority,
 * which the browser's device trusts after installing it once: so the page is genuine and the
 * connection is encrypted and authenticated in that direction. The browser proves who *it* is
 * with a key pair it created and keeps (WebCrypto ECDSA P-256, not extractable):
 *
 *  1. here -> browser: {t: "web_hello", v, id, name, os, nonce}
 *  2. browser -> here: {t: "web_auth", pub, sig, name, os}
 *     sig = ECDSA-P256-SHA256 (IEEE P1363, as WebCrypto makes it) over
 *     "xo-web-auth-v1" || nonce || UTF-8(this device's id)
 *  3. here -> browser: {t: "web_ok"}, then the usual session messages, one per WebSocket message:
 *     [MSG_CONTROL][JSON] and [MSG_DATA][channel][payload], exactly as between apps.
 *
 * The device ID is derived from the browser's public key like any device's, so a browser that
 * kept its key is recognised again, and one that lost it must pair again. The pairing code and the
 * password binding are derived from the fresh nonce and that key, the same way on both sides.
 * Every handshake message is plain JSON in a binary message.
 */
class BrowserChannel private constructor(
    private val pipe: MessagePipe,
    override val peerPublicKey: ByteArray,
    override val peerName: String,
    override val peerOs: String,
    override val pairingCode: String,
    override val binding: ByteArray,
    override val security: String,
) : SessionTransport {
    override val peerId: String = Crypto.deviceId(peerPublicKey)
    override val peerPort: Int = 0
    override val isBrowser: Boolean = true
    override val localAddress: InetAddress? get() = pipe.localAddress
    override val remoteAddress: InetAddress? get() = pipe.remoteAddress
    override val remotePort: Int get() = pipe.remotePort

    override fun setReadTimeout(ms: Int) = pipe.setReadTimeout(ms)

    override fun send(plain: ByteArray) = pipe.send(plain)

    override fun receive(): ByteArray = pipe.receive() ?: throw IOException("The browser closed the connection")

    override fun close() = pipe.close()

    companion object {
        const val PROTOCOL_VERSION = 1
        private const val HANDSHAKE_TIMEOUT_MS = 20_000
        private const val MAX_HANDSHAKE_MESSAGE = 4_096
        private val AUTH_LABEL = "xo-web-auth-v1".toByteArray()
        private val SAS_LABEL = "xo-web-sas-v1".toByteArray()
        private val BINDING_LABEL = "xo-web-binding-v1".toByteArray()

        /**
         * Runs the handshake on a newly opened [pipe]. [deviceId], [deviceName], [deviceOs]: this
         * device. [security] describes the HTTPS connection for the user. Throws (and closes the
         * pipe) if the browser doesn't prove its key.
         */
        fun establish(pipe: MessagePipe, deviceId: String, deviceName: String, deviceOs: String, security: String): BrowserChannel {
            try {
                pipe.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
                val nonce = Crypto.random(32)
                pipe.send(json {
                    put("t", "web_hello")
                    put("v", PROTOCOL_VERSION)
                    put("id", deviceId)
                    put("name", deviceName)
                    put("os", deviceOs)
                    put("nonce", Crypto.b64(nonce))
                })
                val raw = pipe.receive() ?: throw HandshakeException("The browser left before identifying itself")
                if (raw.size > MAX_HANDSHAKE_MESSAGE) throw HandshakeException("The browser's hello is too large")
                val m = runCatching { Json.parseToJsonElement(raw.decodeToString()).jsonObject }.getOrNull()
                    ?: throw HandshakeException("The browser's hello is not valid")
                if (m.text("t") != "web_auth") throw HandshakeException("The browser didn't identify itself")
                val pub = m.text("pub")?.let { runCatching { Crypto.unb64(it) }.getOrNull() }
                    ?: throw HandshakeException("The browser sent no key")
                val sig = m.text("sig")?.let { runCatching { Crypto.unb64(it) }.getOrNull() }
                    ?: throw HandshakeException("The browser sent no signature")
                val key = parseP256(pub) ?: throw HandshakeException("The browser's key is not an ECDSA P-256 key")
                val ok = runCatching {
                    Signature.getInstance("SHA256withECDSAinP1363Format").run {
                        initVerify(key)
                        update(AUTH_LABEL + nonce + deviceId.toByteArray())
                        verify(sig)
                    }
                }.getOrDefault(false)
                if (!ok) throw HandshakeException("The browser's signature is not valid")
                val sas = ByteBuffer.wrap(Crypto.sha256(SAS_LABEL, nonce, pub)).int.toLong() and 0xFFFFFFFFL
                val code = (sas % 1_000_000).toString().padStart(6, '0')
                val name = clean(m.text("name"), 64).ifEmpty { "Web browser" }
                val os = clean(m.text("os"), 32).ifEmpty { "Unknown" } + " (browser)"
                pipe.send(json { put("t", "web_ok") })
                return BrowserChannel(pipe, pub, name, os, code, Crypto.sha256(BINDING_LABEL, nonce, pub), security)
            } catch (e: Throwable) {
                runCatching { pipe.send(json { put("t", "web_fail"); put("reason", e.message ?: "Handshake failed") }) }
                pipe.close()
                throw e
            }
        }

        /** The public key if [spki] is an EC key on P-256, else null. */
        internal fun parseP256(spki: ByteArray): ECPublicKey? {
            if (spki.size > 200) return null
            val key = runCatching { KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as? ECPublicKey }.getOrNull() ?: return null
            val p = key.params
            return key.takeIf { p.curve == P256.curve && p.generator == P256.generator && p.order == P256.order && p.cofactor == P256.cofactor }
        }

        private val P256: java.security.spec.ECParameterSpec by lazy {
            java.security.AlgorithmParameters.getInstance("EC").run {
                init(java.security.spec.ECGenParameterSpec("secp256r1"))
                getParameterSpec(java.security.spec.ECParameterSpec::class.java)
            }
        }

        /** Printable text only, at most [max] characters. */
        private fun clean(s: String?, max: Int) = s.orEmpty().filter { !it.isISOControl() }.trim().take(max)

        private fun JsonObject.text(key: String) = runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

        private fun json(body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): ByteArray =
            buildJsonObject(body).toString().toByteArray()
    }
}
