package xo.core.net

import xo.core.crypto.Crypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager

/**
 * The TLS layer under every X Omnicron connection (PRD: TLS 1.3).
 *
 * Each device has its own TLS key and self-signed certificate. Certificates are not trusted
 * by any authority: instead, [SecureChannel] puts both certificates' SHA-256 fingerprints into
 * the handshake transcript that each device signs with its identity key. A middleman who
 * terminated TLS would present a different certificate to each side, so the signatures (and
 * the pairing code) would not match and the connection is refused.
 */
class TlsIdentity(storageDir: File, private val store: xo.core.security.SecureStore? = null) {
    private val keyFile = File(storageDir, "tls-key.der")
    private val certFile = File(storageDir, "tls-cert.der")
    val certificate: X509Certificate
    private val privateKey: PrivateKey

    init {
        storageDir.mkdirs()
        val loaded = runCatching {
            val keyBytes = if (store != null) store.readBytes(keyFile) ?: error("no key") else keyFile.readBytes()
            val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
            val cert = parseCert(certFile.readBytes())
            key to cert
        }.getOrNull()
        if (loaded != null) {
            privateKey = loaded.first
            certificate = loaded.second
        } else {
            val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val der = SelfSignedCert.create(kp.public.encoded, kp.private, "X Omnicron device")
            privateKey = kp.private
            certificate = parseCert(der)
            if (store != null) store.writeBytes(keyFile, kp.private.encoded) else atomicWrite(keyFile, kp.private.encoded)
            atomicWrite(certFile, der)
        }
    }

    val fingerprint: ByteArray get() = Crypto.sha256(certificate.encoded)

    private val context: SSLContext by lazy {
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("xo", privateKey, PASS, arrayOf(certificate))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASS) }
        SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf(AcceptAnyCertificate), SecureRandom()) }
    }

    /** Wraps a connected TCP socket in TLS and completes the TLS handshake. Blocks. */
    fun wrap(plain: Socket, client: Boolean): SSLSocket {
        val s = context.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
        val supported = s.supportedProtocols.toSet()
        // TLS 1.3 is negotiated whenever both devices have it (Android 10+, desktop JDK 11+).
        // TLS 1.2 stays enabled only so an Android 8-9 phone, which lacks 1.3, can still connect.
        s.enabledProtocols = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.toTypedArray()
        val strong = s.supportedCipherSuites.filter {
            it.startsWith("TLS_AES_") || it.startsWith("TLS_CHACHA20_") ||
                (it.startsWith("TLS_ECDHE_ECDSA_WITH_") && (it.contains("_GCM_") || it.contains("CHACHA20")))
        }
        if (strong.isNotEmpty()) s.enabledCipherSuites = strong.toTypedArray()
        s.useClientMode = client
        if (!client) s.needClientAuth = true
        s.startHandshake()
        return s
    }

    /** Certificates are checked by identity binding in [SecureChannel], not by a CA. */
    private object AcceptAnyCertificate : X509ExtendedTrustManager() {
        private fun check(chain: Array<out X509Certificate>?) {
            if (chain.isNullOrEmpty()) throw java.security.cert.CertificateException("The other device sent no TLS certificate")
        }
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        val PASS = "xo".toCharArray()

        fun parseCert(der: ByteArray): X509Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        fun atomicWrite(f: File, bytes: ByteArray) {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }
}

/** A minimal DER encoder for one self-signed X.509 v3 certificate (ECDSA P-256, SHA-256). */
internal object SelfSignedCert {
    private val ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02) // 1.2.840.10045.4.3.2
    private val COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03) // 2.5.4.3

    fun create(subjectPublicKeyInfo: ByteArray, key: PrivateKey, commonName: String): ByteArray {
        val algorithm = seq(tlv(0x06, ECDSA_SHA256))
        val name = seq(set(seq(tlv(0x06, COMMON_NAME), tlv(0x0C, commonName.toByteArray()))))
        val now = System.currentTimeMillis()
        val validity = seq(time(Date(now - 86_400_000L)), time(Date(now + 100L * 365 * 86_400_000L)))
        val serial = BigInteger(1, Crypto.random(16)).toByteArray()
        val tbs = seq(
            tlv(0xA0, tlv(0x02, byteArrayOf(2))), // version: v3
            tlv(0x02, serial),
            algorithm,
            name,
            validity,
            name,
            subjectPublicKeyInfo,
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(tbs)
            sign()
        }
        return seq(tbs, algorithm, tlv(0x03, byteArrayOf(0) + signature))
    }

    /** UTCTime before 2050, GeneralizedTime from 2050 (RFC 5280). */
    private fun time(d: Date): ByteArray {
        val year = SimpleDateFormat("yyyy").apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toInt()
        val (tag, pattern) = if (year < 2050) 0x17 to "yyMMddHHmmss'Z'" else 0x18 to "yyyyMMddHHmmss'Z'"
        return tlv(tag, SimpleDateFormat(pattern).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = value.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(value)
        return out.toByteArray()
    }
}
