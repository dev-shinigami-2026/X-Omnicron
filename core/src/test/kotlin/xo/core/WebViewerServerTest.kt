package xo.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import xo.core.crypto.Crypto
import xo.core.identity.FileIdentity
import xo.core.net.LocalCa
import xo.core.screen.CaptureRequest
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenSource
import xo.core.screen.Tile
import xo.core.web.WebViewerServer
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.net.DatagramSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/** The web viewer server end to end: HTTPS trusted only through the local CA, then a browser pairing over its WebSocket. */
class WebViewerServerTest {
    private val dirs = mutableListOf<File>()
    private val stops = mutableListOf<() -> Unit>()

    @AfterTest
    fun cleanup() {
        stops.forEach { runCatching { it() } }
        dirs.forEach { xo.core.security.SecureStore.forget(it); it.deleteRecursively() }
    }

    private class FakeScreen : ScreenSource {
        override val unavailableReason: String? = null
        override fun displays() = listOf(DisplayInfo("D1", "Built-in display", 1920, 1080, primary = true, virtual = false))
        override fun capture(request: CaptureRequest) = CapturedFrame(request.maxW, request.maxH, listOf(Tile(0, 0, 16, 16, "frame".toByteArray())))
    }

    private inner class Pc {
        val dir: File = Files.createTempDirectory("xo-webserver").toFile().also { dirs += it }
        val node = OmnicronNode(
            FileIdentity(dir), dir, "PC", "TestOS",
            NodeConfig(tcpPort = 0, discoveryPort = DatagramSocket(0).use { it.localPort }, beaconPorts = emptyList(), useBroadcast = false, tickMs = 200, pingIntervalMs = 300),
            logger = { println("[PC] $it") },
        ).also { it.register(ScreenShareService(FakeScreen())); it.start(); stops += it::stop }
        val ca = LocalCa(dir, node.store, "PC")
        val server = WebViewerServer(
            node, ca, { name -> if (name == "index.html") "<!DOCTYPE html><title>viewer</title>".toByteArray() else null },
            viewerPort = 0, setupPort = 0, logger = { println("[web] $it") }, testLoopbackClients = true,
        ).also { it.start(); stops += it::stop }
        val viewerPort get() = server.state.value.viewerPort
        val setupPort get() = server.state.value.setupPort
        /** As a tablet on the network would name this computer. */
        val host get() = "192.168.1.20:$viewerPort"

        fun trustingClient(): SSLContext {
            val ks = KeyStore.getInstance("PKCS12").apply { load(null, null); setCertificateEntry("ca", ca.certificate) }
            return SSLContext.getInstance("TLS").apply { init(null, TrustManagerFactory.getInstance("PKIX").apply { init(ks) }.trustManagers, null) }
        }

        fun tls(ctx: SSLContext = trustingClient()): SSLSocket =
            (ctx.socketFactory.createSocket("127.0.0.1", viewerPort) as SSLSocket).also { it.soTimeout = 10_000; it.startHandshake() }
    }

    private class Response(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun readResponse(input: InputStream, withBody: Boolean = true): Response {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (last4 != 0x0D0A0D0A) {
            val b = input.read()
            if (b < 0) fail("Connection closed")
            head.write(b); last4 = (last4 shl 8) or b
        }
        val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        val headers = lines.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = if (withBody) input.readNBytes(headers["content-length"]?.toInt() ?: 0) else ByteArray(0)
        return Response(lines[0].split(' ')[1].toInt(), headers, body)
    }

    private fun get(s: Socket, path: String, host: String, extra: String = ""): Response {
        s.getOutputStream().write("GET $path HTTP/1.1\r\nHost: $host\r\n$extra\r\n".toByteArray())
        return readResponse(s.getInputStream(), withBody = !extra.contains("Upgrade"))
    }

    private fun upgrade(origin: String, host: String) =
        "Origin: $origin\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: ${Crypto.b64(Random.nextBytes(16))}\r\n"

    // A minimal browser-side WebSocket: masked frames out, plain frames in.
    private fun sendFrame(s: Socket, payload: ByteArray) {
        val out = ByteArrayOutputStream()
        out.write(0x82)
        when {
            payload.size < 126 -> out.write(0x80 or payload.size)
            else -> { out.write(0x80 or 126); out.write(payload.size shr 8); out.write(payload.size and 0xFF) }
        }
        val mask = Random.nextBytes(4)
        out.write(mask)
        out.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() })
        s.getOutputStream().write(out.toByteArray())
    }

    private fun readFrame(s: Socket): ByteArray {
        val d = DataInputStream(s.getInputStream())
        val b0 = d.readUnsignedByte()
        var len = d.readUnsignedByte().toLong()
        if (len == 126L) len = d.readUnsignedShort().toLong() else if (len == 127L) len = d.readLong()
        val p = ByteArray(len.toInt()).also { d.readFully(it) }
        assertEquals(0x82, b0, "A binary frame")
        return p
    }

    private fun json(b: ByteArray): JsonObject = Json.parseToJsonElement(b.decodeToString()).jsonObject

    @Test
    fun servesTheViewerOnlyOverTrustedHttpsWithStrictHeaders() {
        val pc = Pc()
        pc.tls().use { s ->
            val r = get(s, "/", pc.host)
            assertEquals(200, r.status)
            assertTrue(r.body.decodeToString().contains("viewer"))
            val csp = r.headers["content-security-policy"]!!
            assertTrue("script-src 'self'" in csp && "frame-ancestors 'none'" in csp && "connect-src 'self' wss://${pc.host}" in csp, csp)
            assertEquals("nosniff", r.headers["x-content-type-options"])
        }
        pc.tls().use { assertEquals(421, get(it, "/", "attacker.example:${pc.viewerPort}").status, "DNS rebinding: wrong Host is refused") }
        pc.tls().use { assertEquals(404, get(it, "/../../secret", pc.host).status) }

        // A device that hasn't installed the CA can't even complete TLS.
        val untrusting = SSLContext.getInstance("TLS").apply { init(null, null, null) }
        assertFailsWith<SSLHandshakeException> { pc.tls(untrusting).use { } }
    }

    @Test
    fun theSetupPortOnlyHandsOutTheCertificate() {
        val pc = Pc()
        Socket("127.0.0.1", pc.setupPort).use { s ->
            val r = get(s, "/", "192.168.1.20:${pc.setupPort}")
            assertEquals(200, r.status)
            val page = r.body.decodeToString()
            assertTrue(pc.ca.shortFingerprint in page, "Shows the fingerprint to compare")
            assertTrue("https://192.168.1.20:${pc.viewerPort}/" in page, "Links the viewer at the address the tablet used")
        }
        Socket("127.0.0.1", pc.setupPort).use { s ->
            val r = get(s, "/x-omnicron.mobileconfig", "192.168.1.20:${pc.setupPort}")
            assertEquals("application/x-apple-aspen-config", r.headers["content-type"])
            assertTrue("com.apple.security.root" in r.body.decodeToString())
        }
        Socket("127.0.0.1", pc.setupPort).use { s ->
            assertEquals(404, get(s, "/ws", "192.168.1.20:${pc.setupPort}", upgrade("http://192.168.1.20:${pc.setupPort}", "")).status, "No WebSocket without HTTPS")
        }
    }

    @Test
    fun otherWebsitesCannotOpenTheWebSocket() {
        val pc = Pc()
        pc.tls().use { s ->
            assertEquals(403, get(s, "/ws", pc.host, upgrade("https://evil.example", pc.host)).status)
        }
        pc.tls().use { s ->
            assertEquals(403, get(s, "/ws", pc.host, upgrade("http://${pc.host}", pc.host)).status, "Not from a plain-HTTP page either")
        }
        assertTrue(pc.node.devices.value.none { it.browser })
    }

    @Test
    fun aBrowserPairsOverTheWebSocketAndSeesTheScreenList() {
        val pc = Pc()
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val s = pc.tls()
        stops += { s.close() }
        assertEquals(101, get(s, "/ws", pc.host, upgrade("https://${pc.host}", pc.host)).status)

        val hello = json(readFrame(s))
        assertEquals("web_hello", hello["t"]!!.jsonPrimitive.content)
        val nonce = Crypto.unb64(hello["nonce"]!!.jsonPrimitive.content)
        val sig = Signature.getInstance("SHA256withECDSAinP1363Format").run {
            initSign(key.private); update("xo-web-auth-v1".toByteArray() + nonce + pc.node.id.toByteArray()); sign()
        }
        sendFrame(s, buildJsonObject { put("t", "web_auth"); put("pub", Crypto.b64(key.public.encoded)); put("sig", Crypto.b64(sig)); put("name", "iPad"); put("os", "iPadOS") }.toString().toByteArray())
        assertEquals("web_ok", json(readFrame(s))["t"]!!.jsonPrimitive.content)

        fun control(t: String) = sendFrame(s, byteArrayOf(OmnicronNode.MSG_CONTROL) + buildJsonObject { put("t", t); if (t == "status") { put("trusted", false); put("name", "iPad") } }.toString().toByteArray())
        control("status")
        val id = Crypto.deviceId(key.public.encoded)
        val end = System.currentTimeMillis() + 10_000
        while (pc.node.devices.value.none { it.id == id && it.status == DeviceStatus.PAIRING } && System.currentTimeMillis() < end) Thread.sleep(20)
        val dev = pc.node.devices.value.first { it.id == id }
        assertTrue(dev.browser)
        assertTrue(dev.security!!.startsWith("TLS 1."), dev.security)
        pc.node.acceptPairing(id)
        control("pair_accept")

        // Read until the screen service introduces itself (answering pings on the way).
        var types = mutableListOf<String>()
        while (System.currentTimeMillis() < end && "sd_state" !in types) {
            val f = readFrame(s)
            if (f[0] != OmnicronNode.MSG_CONTROL) continue
            val m = json(f.copyOfRange(1, f.size))
            val t = m["t"]?.jsonPrimitive?.contentOrNull ?: continue
            types += t
            if (t == "ping") sendFrame(s, byteArrayOf(OmnicronNode.MSG_CONTROL) + buildJsonObject { put("t", "pong"); put("ts", 0L) }.toString().toByteArray())
        }
        assertTrue("sd_state" in types, "Got: $types")
        assertEquals(DeviceStatus.CONNECTED, pc.node.devices.value.first { it.id == id }.status)
    }
}
