package xo.core

import xo.core.net.LocalCa
import xo.core.security.SecureStore
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.CertPathValidator
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LocalCaTest {
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() = dirs.forEach { SecureStore.forget(it); it.deleteRecursively() }

    private fun dir() = Files.createTempDirectory("xo-ca").toFile().also { dirs += it }
    private fun ca(d: File = dir()) = LocalCa(d, SecureStore.open(d, null), "Test PC")
    private fun ip(s: String) = InetAddress.getByName(s)

    private fun validate(ca: X509Certificate, leaf: X509Certificate) {
        // Java never applies name constraints written in a trust anchor (RFC 5280 leaves that to
        // the client). So anchor on the CA's bare key and put its certificate in the chain: then
        // its constraints are processed as for any CA in a chain, as a client enforcing them would.
        val path = CertificateFactory.getInstance("X.509").generateCertPath(listOf(leaf, ca))
        val params = PKIXParameters(setOf(TrustAnchor(ca.subjectX500Principal, ca.publicKey, null))).apply { isRevocationEnabled = false }
        CertPathValidator.getInstance("PKIX").validate(path, params)
    }

    @Test
    fun theCaIsKeptAndItsKeyIsEncrypted() {
        val d = dir()
        val first = ca(d)
        SecureStore.forget(d)
        val again = ca(d)
        assertContentEquals(first.certificate.encoded, again.certificate.encoded, "Same CA after a restart")
        assertTrue(SecureStore.isEncrypted(File(d, "web-ca-key.der").readBytes()), "The CA key is never stored in plain")
        assertTrue(Regex("^([0-9A-F]{2} ){5}[0-9A-F]{2}$").matches(first.shortFingerprint), first.shortFingerprint)

        val c = first.certificate
        assertEquals(0, c.basicConstraints, "A CA that can only sign end certificates (path length 0)")
        assertTrue(c.criticalExtensionOIDs.contains("2.5.29.30"), "Name constraints are critical")
    }

    @Test
    fun serverCertificatesChainToTheCaWithTheRightNames() {
        val ca = ca()
        val leaf = ca.issue(listOf(ip("192.168.1.20"), ip("10.0.0.5"), ip("8.8.8.8"), ip("127.0.0.1")), listOf("Test-PC.local", "example.com")).certificate
        validate(ca.certificate, leaf)
        val sans = leaf.subjectAlternativeNames.map { it[1] as String }.toSet()
        assertEquals(setOf("test-pc.local", "192.168.1.20", "10.0.0.5"), sans, "Public and loopback addresses and names are never certified")
        assertEquals(listOf("1.3.6.1.5.5.7.3.1"), leaf.extendedKeyUsage)
        assertEquals(-1, leaf.basicConstraints, "Not a CA")
        val days = (leaf.notAfter.time - leaf.notBefore.time) / 86_400_000L
        assertTrue(days <= 398, "Within Apple's limit for server certificates ($days days)")
    }

    @Test
    fun theNameConstraintsStopTheCaFromVouchingForPublicNames() {
        val ca = ca()
        // Sign certificates the app itself would never issue, as a stolen key could.
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val caKey = LocalCa::class.java.getDeclaredField("key").apply { isAccessible = true }.get(ca) as java.security.PrivateKey
        fun forged(dns: List<String>, ips: List<InetAddress>) = CertificateFactory.getInstance("X.509").generateCertificate(
            LocalCa.Der.serverCertificate(key.public, ca.certificate, caKey, "x", dns, ips).inputStream(),
        ) as X509Certificate

        validate(ca.certificate, forged(listOf("pc.local"), listOf(ip("172.20.1.1"), ip("169.254.3.4"))))
        assertFailsWith<CertPathValidatorException>("a public website") { validate(ca.certificate, forged(listOf("www.example.com"), emptyList())) }
        assertFailsWith<CertPathValidatorException>("a public address") { validate(ca.certificate, forged(emptyList(), listOf(ip("8.8.8.8")))) }
        assertFailsWith<CertPathValidatorException>("outside 172.16/12") { validate(ca.certificate, forged(emptyList(), listOf(ip("172.32.0.1")))) }
    }

    @Test
    fun aBrowserTrustingOnlyTheCaConnectsByAddress() {
        val ca = ca()
        val server = ca.issue(listOf(ip("192.168.1.20")), emptyList())
        val ss = server.sslContext().serverSocketFactory.createServerSocket(0, 5, ip("127.0.0.1"))
        thread(isDaemon = true) {
            repeat(2) {
                runCatching { (ss.accept() as SSLSocket).use { s -> s.startHandshake(); s.outputStream.write(42); s.outputStream.flush() } }
            }
        }

        val trust = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("ca", ca.certificate) }
        val client = SSLContext.getInstance("TLS").apply {
            init(null, TrustManagerFactory.getInstance("PKIX").apply { init(trust) }.trustManagers, null)
        }
        fun connectAs(host: String): Int {
            // Reaches the test server on loopback while checking the certificate as if at [host].
            val plain = Socket(ip("127.0.0.1"), ss.localPort)
            val s = client.socketFactory.createSocket(plain, host, ss.localPort, true) as SSLSocket
            s.sslParameters = s.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            return s.use { it.startHandshake(); it.inputStream.read() }
        }
        assertEquals(42, connectAs("192.168.1.20"))
        assertFailsWith<SSLHandshakeException>("Another address's certificate is refused") { connectAs("192.168.1.21") }
        ss.close()
    }

    @Test
    fun theProfileIsAValidPlistWithTheCertificate() {
        val ca = ca()
        val xml = ca.mobileConfig("Test & <PC>")
        val doc = DocumentBuilderFactory.newInstance().apply { isValidating = false; setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            .newDocumentBuilder().parse(xml.inputStream())
        val data = doc.getElementsByTagName("data").item(0).textContent.filterNot { it.isWhitespace() }
        assertContentEquals(ca.certificate.encoded, java.util.Base64.getDecoder().decode(data))
        val text = xml.decodeToString()
        assertTrue("com.apple.security.root" in text)
        assertTrue("Test &amp; &lt;PC&gt;" in text, "Names are escaped")
        assertContentEquals(xml, ca.mobileConfig("Test & <PC>"), "The same profile every time, so reinstalling replaces it")
    }
}
