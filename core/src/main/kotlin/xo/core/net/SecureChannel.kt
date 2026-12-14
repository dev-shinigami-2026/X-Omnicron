package xo.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xo.core.crypto.Crypto
import xo.core.identity.DeviceIdentity
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class HandshakeException(message: String) : IOException(message)

/** Length-prefixed frames on a TCP stream. */
internal object Wire {
    const val MAX_FRAME = 8 * 1024 * 1024 + 64

    fun write(out: DataOutputStream, bytes: ByteArray) {
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    fun read(input: DataInputStream): ByteArray {
        val size = input.readInt()
        if (size < 0 || size > MAX_FRAME) throw IOException("Invalid frame size $size")
        return ByteArray(size).also { input.readFully(it) }
    }
}

/**
 * An authenticated, encrypted connection to another X Omnicron device.
 *
 * Handshake (both sides):
 *  0. TLS 1.3 (see [TlsIdentity]) wraps the TCP connection; both certificates' fingerprints
 *     join the transcript below, binding the TLS layer to the device identities.
 *  1. Exchange HELLO {protocol, identity public key, ephemeral ECDH key, nonce, name, os, port}.
 *     The initiator sends first.
 *  2. transcript = SHA-256(both HELLOs). shared = ECDH(ephemeral keys).
 *     prk = HKDF-Extract(transcript, shared); directional AES-256-GCM keys and the pairing
 *     code are expanded from prk, so every connection has fresh keys (forward secrecy).
 *  3. Each side sends, encrypted, a signature by its identity key over (role || transcript),
 *     proving possession of the private key behind the advertised device ID.
 *
 * The 6-digit [pairingCode] is derived from the shared secret and transcript. A
 * man-in-the-middle would end up with different secrets on each leg, so the codes shown
 * on the two devices would not match; users compare them before trusting a new device.
 */
class SecureChannel private constructor(
    val socket: Socket,
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val sendKey: SecretKeySpec,
    private val recvKey: SecretKeySpec,
    override val peerPublicKey: ByteArray,
    override val peerName: String,
    override val peerOs: String,
    override val peerPort: Int,
    override val pairingCode: String,
    val isInitiator: Boolean,
    /** The negotiated transport security, e.g. "TLS 1.3 · TLS_AES_256_GCM_SHA384". */
    override val security: String,
    /** The other side only wanted to learn who is here (USB tunnel discovery); it will close at once. */
    val peerProbe: Boolean = false,
    /** A secret both sides derive from this connection's key exchange; binds password proofs to it. */
    override val binding: ByteArray = ByteArray(0),
) : SessionTransport {
    override val peerId: String = Crypto.deviceId(peerPublicKey)
    override val localAddress: java.net.InetAddress? get() = socket.localAddress
    override val remoteAddress: java.net.InetAddress? get() = socket.inetAddress
    override val remotePort: Int get() = socket.port

    override fun setReadTimeout(ms: Int) {
        socket.soTimeout = ms
    }
    private var sendCounter = 0L
    private var recvCounter = 0L
    // Fair: small, urgent messages (pointer moves, acks, input) queue in order between the chunks
    // of a large screen frame instead of possibly waiting behind several of them.
    private val sendLock = java.util.concurrent.locks.ReentrantLock(true)

    /** Thread-safe. */
    override fun send(plain: ByteArray) {
        sendGuard?.invoke()
        sendLock.lock()
        try {
            val cipher = cipher(Cipher.ENCRYPT_MODE, sendKey, sendCounter++)
            Wire.write(output, cipher.doFinal(plain))
        } finally {
            sendLock.unlock()
        }
    }

    /** Must only be called from a single reader thread. */
    override fun receive(): ByteArray {
        val frame = Wire.read(input)
        return try {
            cipher(Cipher.DECRYPT_MODE, recvKey, recvCounter++).doFinal(frame)
        } catch (e: GeneralSecurityException) {
            throw IOException("Message authentication failed; connection is not trustworthy")
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private class Hello(val pub: ByteArray, val eph: ByteArray, val name: String, val os: String, val port: Int, val probe: Boolean)

    companion object {
        const val PROTOCOL = "xomnicron/2"

        /** Test hook: called before every send, to assert sends never happen on a UI thread. */
        @Volatile internal var sendGuard: (() -> Unit)? = null
        private const val HANDSHAKE_TIMEOUT_MS = 15_000

        private fun cipher(mode: Int, key: SecretKeySpec, counter: Long): Cipher {
            val nonce = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()
            return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, nonce)) }
        }

        private fun lengthPrefixed(b: ByteArray): ByteArray = ByteBuffer.allocate(4).putInt(b.size).array() + b

        private fun authPayload(role: Char, transcript: ByteArray): ByteArray =
            "xo-auth-v1".toByteArray() + byteArrayOf(role.code.toByte()) + transcript

        private fun parseHello(raw: ByteArray): Hello {
            val o = try {
                Json.parseToJsonElement(raw.decodeToString()).jsonObject
            } catch (e: Exception) {
                throw HandshakeException("The remote endpoint is not an X Omnicron device")
            }
            val proto = o["proto"]?.jsonPrimitive?.contentOrNull
            if (proto == null || !proto.startsWith("xomnicron/")) throw HandshakeException("The remote endpoint is not an X Omnicron device")
            if (proto != PROTOCOL) throw HandshakeException("Incompatible X Omnicron protocol ($proto); update both devices")
            return try {
                Hello(
                    pub = Crypto.unb64(o["pub"]!!.jsonPrimitive.content),
                    eph = Crypto.unb64(o["eph"]!!.jsonPrimitive.content),
                    name = (o["name"]?.jsonPrimitive?.contentOrNull ?: "Unnamed device").take(64),
                    os = (o["os"]?.jsonPrimitive?.contentOrNull ?: "Unknown").take(64),
                    port = o["port"]?.jsonPrimitive?.intOrNull ?: 0,
                    probe = o["probe"]?.jsonPrimitive?.contentOrNull == "true",
                )
            } catch (e: Exception) {
                throw HandshakeException("Malformed handshake from remote device")
            }
        }

        /**
         * Runs the handshake on a connected socket. Blocks; throws on any failure (the caller
         * closes the socket).
         */
        fun establish(
            socket: Socket,
            identity: DeviceIdentity,
            name: String,
            os: String,
            listenPort: Int,
            initiator: Boolean,
            tls: TlsIdentity? = null,
            probe: Boolean = false,
        ): SecureChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            socket.tcpNoDelay = true
            val ssl = tls?.let {
                try {
                    it.wrap(socket, client = initiator)
                } catch (e: Exception) {
                    throw HandshakeException("Secure connection (TLS) failed: not an X Omnicron device, or an older version (${e.message ?: e.javaClass.simpleName})")
                }
            }
            val socket: Socket = ssl ?: socket
            // Fingerprints of the TLS certificates, initiator's first; empty without TLS (tests only).
            val tlsBinding: ByteArray = if (ssl != null && tls != null) {
                val peerCert = ssl.session.peerCertificates.firstOrNull()?.encoded ?: throw HandshakeException("The other device sent no TLS certificate")
                val mine = tls.fingerprint
                val theirs = Crypto.sha256(peerCert)
                if (initiator) mine + theirs else theirs + mine
            } else ByteArray(0)
            val security = ssl?.session?.let { "${it.protocol.replace("TLSv", "TLS ")} · ${it.cipherSuite}" } ?: "Not using TLS"
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            val eph = Crypto.generateEcKeyPair()
            val myHello = buildJsonObject {
                put("proto", PROTOCOL)
                put("pub", Crypto.b64(identity.publicKey))
                put("eph", Crypto.b64(eph.public.encoded))
                put("nonce", Crypto.b64(Crypto.random(16)))
                put("name", name)
                put("os", os)
                put("port", listenPort)
                if (probe) put("probe", true)
            }.toString().toByteArray()

            val peerRaw: ByteArray = try {
                if (initiator) {
                    Wire.write(output, myHello)
                    Wire.read(input)
                } else {
                    Wire.read(input).also { Wire.write(output, myHello) }
                }
            } catch (e: HandshakeException) {
                throw e
            } catch (e: IOException) {
                throw HandshakeException("No valid X Omnicron handshake (${e.message ?: e.javaClass.simpleName})")
            }
            val peer = parseHello(peerRaw)
            if (peer.pub.contentEquals(identity.publicKey)) throw HandshakeException("That address is this device")

            val (helloI, helloR) = if (initiator) myHello to peerRaw else peerRaw to myHello
            val transcript = Crypto.sha256("xo-transcript-v2".toByteArray(), lengthPrefixed(helloI), lengthPrefixed(helloR), lengthPrefixed(tlsBinding))
            val shared = try {
                Crypto.ecdh(eph.private, Crypto.decodePublicKey(peer.eph))
            } catch (e: Exception) {
                throw HandshakeException("Invalid key exchange from remote device")
            }
            val prk = Crypto.hkdfExtract(transcript, shared)
            val keyItoR = SecretKeySpec(Crypto.hkdfExpand(prk, "xo i->r", 32), "AES")
            val keyRtoI = SecretKeySpec(Crypto.hkdfExpand(prk, "xo r->i", 32), "AES")
            val sas = ByteBuffer.wrap(Crypto.hkdfExpand(prk, "xo sas", 4)).int.toLong() and 0xFFFFFFFFL
            val code = (sas % 1_000_000).toString().padStart(6, '0')

            val channel = SecureChannel(
                socket, input, output,
                sendKey = if (initiator) keyItoR else keyRtoI,
                recvKey = if (initiator) keyRtoI else keyItoR,
                peerPublicKey = peer.pub,
                peerName = peer.name,
                peerOs = peer.os,
                peerPort = peer.port,
                pairingCode = code,
                isInitiator = initiator,
                security = security,
                peerProbe = peer.probe,
                binding = Crypto.hkdfExpand(prk, "xo pw bind", 32),
            )

            val myRole = if (initiator) 'I' else 'R'
            val peerRole = if (initiator) 'R' else 'I'
            try {
                channel.send(identity.sign(authPayload(myRole, transcript)))
                val peerSig = channel.receive()
                if (!Crypto.verify(peer.pub, authPayload(peerRole, transcript), peerSig)) {
                    throw HandshakeException("Device identity verification failed")
                }
            } catch (e: HandshakeException) {
                throw e
            } catch (e: IOException) {
                throw HandshakeException("Device authentication failed (${e.message ?: e.javaClass.simpleName})")
            }
            return channel
        }
    }
}
