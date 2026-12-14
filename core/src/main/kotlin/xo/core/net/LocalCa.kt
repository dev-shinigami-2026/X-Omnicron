package xo.core.net

import xo.core.crypto.Crypto
import xo.core.security.SecureStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.net.Inet4Address
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * This computer's own small certificate authority, only for the web viewer.
 *
 * Browsers protect a page only when it comes over HTTPS with a certificate they trust. A tablet
 * installs this CA once (on an iPad as a configuration profile); after that it trusts the
 * computer's web viewer certificate, so nobody else on the network can swap the page.
 *
 * Limits that keep this safe to install:
 * - The CA's key never leaves this computer and is stored encrypted ([SecureStore]).
 * - The CA carries critical name constraints: it can only vouch for private network addresses
 *   (10/8, 172.16/12, 192.168/16, 169.254/16) and `.local` names, never for a real website,
 *   even if its key were stolen. (Whether a given device enforces them must be checked on it.)
 * - Server certificates are short-lived (397 days) and re-issued whenever addresses change.
 */
class LocalCa(dir: File, private val store: SecureStore, label: String) {
    private val keyFile = File(dir, "web-ca-key.der")
    private val certFile = File(dir, "web-ca.der")
    val certificate: X509Certificate
    private val key: PrivateKey

    init {
        dir.mkdirs()
        val loaded = runCatching {
            val k = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(store.readBytes(keyFile) ?: error("no key")))
            val c = parse(certFile.readBytes())
            require(c.notAfter.time - System.currentTimeMillis() > RENEW_BEFORE_MS) { "expires soon" }
            k to c
        }.getOrNull()
        if (loaded != null) {
            key = loaded.first
            certificate = loaded.second
        } else {
            val kp = newKey()
            val der = Der.caCertificate(kp, "X Omnicron local CA (${label.take(40)})")
            key = kp.private
            certificate = parse(der)
            store.writeBytes(keyFile, kp.private.encoded)
            certFile.writeBytes(der)
        }
    }

    /** SHA-256 of the CA certificate, as devices show it ("More details" on an iPad). */
    val fingerprint: ByteArray get() = Crypto.sha256(certificate.encoded)

    /** The first 6 bytes, written as an iPad shows fingerprints ("1A 2B 3C 4D 5E 6F"), for people to compare. */
    val shortFingerprint: String get() = fingerprint.take(6).joinToString(" ") { "%02X".format(it) }

    /** A new server certificate and key for these addresses and names. */
    fun issue(addresses: List<InetAddress>, names: List<String>): ServerCertificate {
        val usable = addresses.filter { isPermitted(it) }.distinctBy { it.hostAddress }
        val dns = names.map { it.lowercase().trimEnd('.') }.filter { it.endsWith(".local") && DNS_LABELS.matches(it) }.distinct()
        require(usable.isNotEmpty() || dns.isNotEmpty()) { "No private address or .local name to certify" }
        val kp = newKey()
        val der = Der.serverCertificate(kp.public, certificate, key, dns.firstOrNull() ?: usable.first().hostAddress, dns, usable)
        return ServerCertificate(parse(der), kp.private, certificate)
    }

    /** The CA certificate as an iPad configuration profile (installs only this root certificate). */
    fun mobileConfig(displayName: String): ByteArray {
        val fp = fingerprint
        val outer = UUID.nameUUIDFromBytes(fp + "profile".toByteArray()).toString().uppercase()
        val inner = UUID.nameUUIDFromBytes(fp + "root".toByteArray()).toString().uppercase()
        val name = xml(displayName.take(60))
        val cert = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(certificate.encoded)
        return """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            |<plist version="1.0">
            |<dict>
            |  <key>PayloadContent</key>
            |  <array>
            |    <dict>
            |      <key>PayloadCertificateFileName</key><string>x-omnicron-local-ca.cer</string>
            |      <key>PayloadContent</key>
            |      <data>
            |$cert
            |      </data>
            |      <key>PayloadDescription</key><string>Lets this device trust the X Omnicron web viewer on $name. It is limited to private network addresses and .local names.</string>
            |      <key>PayloadDisplayName</key><string>X Omnicron local CA ($name)</string>
            |      <key>PayloadIdentifier</key><string>xomnicron.webviewer.ca.$inner</string>
            |      <key>PayloadType</key><string>com.apple.security.root</string>
            |      <key>PayloadUUID</key><string>$inner</string>
            |      <key>PayloadVersion</key><integer>1</integer>
            |    </dict>
            |  </array>
            |  <key>PayloadDescription</key><string>Trust for the X Omnicron web viewer on $name. Remove this profile at any time to stop trusting it.</string>
            |  <key>PayloadDisplayName</key><string>X Omnicron ($name)</string>
            |  <key>PayloadIdentifier</key><string>xomnicron.webviewer.$outer</string>
            |  <key>PayloadRemovalDisallowed</key><false/>
            |  <key>PayloadType</key><string>Configuration</string>
            |  <key>PayloadUUID</key><string>$outer</string>
            |  <key>PayloadVersion</key><integer>1</integer>
            |</dict>
            |</plist>
            |""".trimMargin().toByteArray(Charsets.UTF_8)
    }

    /** A server certificate with its key, ready for an HTTPS server. */
    class ServerCertificate(val certificate: X509Certificate, private val key: PrivateKey, val ca: X509Certificate) {
        fun sslContext(): SSLContext {
            val pass = "xo".toCharArray()
            val ks = KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("web", key, pass, arrayOf(certificate, ca))
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pass) }
            return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
        }
    }

    companion object {
        const val CA_DAYS = 3650L
        const val SERVER_DAYS = 397L
        private const val DAY_MS = 86_400_000L
        private const val RENEW_BEFORE_MS = 30 * DAY_MS
        private val DNS_LABELS = Regex("^([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+local$")

        /** The private ranges the CA may vouch for: address and prefix length. */
        val PERMITTED_RANGES = listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16, "169.254.0.0" to 16)

        fun isPermitted(a: InetAddress) = a is Inet4Address && (a.isSiteLocalAddress || a.isLinkLocalAddress)

        private fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

        private fun parse(der: ByteArray) = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate

        private fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }

    /** DER (X.509 v3) for the two certificates, ECDSA P-256 with SHA-256. */
    internal object Der {
        private val ECDSA_SHA256 = oid(1, 2, 840, 10045, 4, 3, 2)
        private val CN = oid(2, 5, 4, 3)
        private val O = oid(2, 5, 4, 10)
        private val BASIC_CONSTRAINTS = oid(2, 5, 29, 19)
        private val KEY_USAGE = oid(2, 5, 29, 15)
        private val EXT_KEY_USAGE = oid(2, 5, 29, 37)
        private val SUBJECT_ALT_NAME = oid(2, 5, 29, 17)
        private val NAME_CONSTRAINTS = oid(2, 5, 29, 30)
        private val SUBJECT_KEY_ID = oid(2, 5, 29, 14)
        private val AUTHORITY_KEY_ID = oid(2, 5, 29, 35)
        private val SERVER_AUTH = oid(1, 3, 6, 1, 5, 5, 7, 3, 1)

        fun caCertificate(kp: KeyPair, commonName: String): ByteArray {
            val name = name(commonName)
            val now = System.currentTimeMillis()
            val ski = keyId(kp.public)
            val permitted = PERMITTED_RANGES.map { (ip, bits) ->
                val mask = ByteArray(4) { i -> (0xFF shl (8 - (bits - i * 8).coerceIn(0, 8))).toByte() }
                seq(tlv(0x87, InetAddress.getByName(ip).address + mask)) // GeneralSubtree { iPAddress }
            } + seq(tlv(0x82, "local".toByteArray())) // GeneralSubtree { dNSName "local" }: *.local
            val extensions = listOf(
                ext(BASIC_CONSTRAINTS, true, seq(tlv(0x01, byteArrayOf(0xFF.toByte())), tlv(0x02, byteArrayOf(0)))), // CA, pathLen 0
                ext(KEY_USAGE, true, tlv(0x03, byteArrayOf(1, 0x06))), // keyCertSign, cRLSign
                ext(SUBJECT_KEY_ID, false, tlv(0x04, ski)),
                ext(NAME_CONSTRAINTS, true, seq(tlv(0xA0, permitted.fold(ByteArray(0)) { a, b -> a + b }))),
            )
            return sign(kp.private, name, name, Date(now - DAY_MS), Date(now + CA_DAYS * DAY_MS), kp.public.encoded, extensions)
        }

        fun serverCertificate(pub: PublicKey, ca: X509Certificate, caKey: PrivateKey, commonName: String, dns: List<String>, ips: List<InetAddress>): ByteArray {
            val now = System.currentTimeMillis()
            val sans = dns.map { tlv(0x82, it.toByteArray()) } + ips.map { tlv(0x87, it.address) }
            val extensions = listOf(
                ext(BASIC_CONSTRAINTS, true, seq()),
                ext(KEY_USAGE, true, tlv(0x03, byteArrayOf(7, 0x80.toByte()))), // digitalSignature
                ext(EXT_KEY_USAGE, false, seq(SERVER_AUTH)),
                ext(SUBJECT_ALT_NAME, false, seq(*sans.toTypedArray())),
                ext(SUBJECT_KEY_ID, false, tlv(0x04, keyId(pub))),
                ext(AUTHORITY_KEY_ID, false, seq(tlv(0x80, keyId(ca.publicKey)))),
            )
            return sign(caKey, ca.subjectX500Principal.encoded, name(commonName), Date(now - DAY_MS), Date(now + SERVER_DAYS * DAY_MS), pub.encoded, extensions)
        }

        private fun sign(key: PrivateKey, issuer: ByteArray, subject: ByteArray, from: Date, to: Date, spki: ByteArray, extensions: List<ByteArray>): ByteArray {
            val algorithm = seq(ECDSA_SHA256)
            val tbs = seq(
                tlv(0xA0, tlv(0x02, byteArrayOf(2))), // v3
                tlv(0x02, BigInteger(1, Crypto.random(16)).toByteArray()),
                algorithm,
                issuer,
                seq(time(from), time(to)),
                subject,
                spki,
                tlv(0xA3, seq(*extensions.toTypedArray())),
            )
            val sig = Signature.getInstance("SHA256withECDSA").run { initSign(key); update(tbs); sign() }
            return seq(tbs, algorithm, tlv(0x03, byteArrayOf(0) + sig))
        }

        private fun name(cn: String) = seq(
            set(seq(O, tlv(0x0C, "X Omnicron".toByteArray()))),
            set(seq(CN, tlv(0x0C, cn.toByteArray()))),
        )

        private fun ext(id: ByteArray, critical: Boolean, value: ByteArray) =
            if (critical) seq(id, tlv(0x01, byteArrayOf(0xFF.toByte())), tlv(0x04, value)) else seq(id, tlv(0x04, value))

        /** RFC 5280 method 1: SHA-1 of the public key bits. */
        private fun keyId(pub: PublicKey): ByteArray {
            val spki = pub.encoded
            // An EC P-256 SPKI ends with the 65-byte uncompressed point.
            return MessageDigest.getInstance("SHA-1").digest(spki.copyOfRange(spki.size - 65, spki.size))
        }

        private fun time(d: Date): ByteArray {
            val year = SimpleDateFormat("yyyy").apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toInt()
            val (tag, pattern) = if (year < 2050) 0x17 to "yyMMddHHmmss'Z'" else 0x18 to "yyyyMMddHHmmss'Z'"
            return tlv(tag, SimpleDateFormat(pattern).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        }

        private fun oid(vararg parts: Int): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(parts[0] * 40 + parts[1])
            for (p in parts.drop(2)) {
                val bytes = mutableListOf(p and 0x7F)
                var v = p shr 7
                while (v > 0) { bytes.add(0, (v and 0x7F) or 0x80); v = v shr 7 }
                bytes.forEach(out::write)
            }
            return tlv(0x06, out.toByteArray())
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
}
