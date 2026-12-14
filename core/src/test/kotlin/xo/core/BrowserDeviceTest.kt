package xo.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import xo.core.crypto.Crypto
import xo.core.identity.FileIdentity
import xo.core.messages.MessageService
import xo.core.remote.InputInjector
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.CaptureRequest
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenSource
import xo.core.screen.Tile
import xo.core.security.ConnectionPassword
import xo.core.service.Feature
import xo.core.web.MessagePipe
import java.io.File
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A web browser (the iPad web viewer) as a device: a scripted browser speaks the same protocol
 * as the viewer page, over an in-memory pipe instead of a WebSocket.
 */
class BrowserDeviceTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private class FakeScreen : ScreenSource {
        override val unavailableReason: String? = null
        override fun displays() = listOf(DisplayInfo("D1", "Built-in display", 1920, 1080, primary = true, virtual = false))
        override fun capture(request: CaptureRequest) =
            CapturedFrame(request.maxW, request.maxH, listOf(Tile(0, 0, 16, 16, "frame".toByteArray())))
    }

    private class Recorder : InputInjector {
        override val unavailableReason: String? = null
        val events = CopyOnWriteArrayList<String>()
        override fun move(dx: Int, dy: Int) {}
        override fun moveTo(displayId: String, x: Double, y: Double): Boolean { events += "to $displayId $x $y"; return true }
        override fun button(button: MouseButton, down: Boolean) { events += "$button $down" }
        override fun scroll(dy: Int, dx: Int) {}
        override fun text(text: String) { events += "text $text" }
        override fun keys(keys: List<String>) {}
    }

    /** Both ends of an in-memory WebSocket. A null message means "closed". */
    private class Pipes {
        val toBrowser = LinkedBlockingQueue<ByteArray>()
        val toServer = LinkedBlockingQueue<ByteArray>()
        @Volatile var closed = false
        @Volatile private var timeout = 0

        val server = object : MessagePipe {
            override fun send(message: ByteArray) { if (!closed) toBrowser.put(message) }
            override fun receive(): ByteArray? {
                val m = if (timeout > 0) toServer.poll(timeout.toLong(), TimeUnit.MILLISECONDS) ?: throw SocketTimeoutException("read timed out")
                else toServer.take()
                return if (m.isEmpty()) null else m
            }
            override fun close() { closed = true; toServer.put(ByteArray(0)); toBrowser.put(ByteArray(0)) }
            override fun setReadTimeout(ms: Int) { timeout = ms }
            override val localAddress: InetAddress = InetAddress.getByName("192.168.1.10")
            override val remoteAddress: InetAddress = InetAddress.getByName("192.168.1.20")
            override val remotePort = 50000
        }
    }

    /** What the web viewer page does, written in Kotlin. */
    private class Browser(val key: KeyPair = newKey()) {
        val pipes = Pipes()
        val controls = CopyOnWriteArrayList<JsonObject>()
        val data = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        lateinit var serverId: String
        lateinit var code: String
        lateinit var binding: ByteArray

        fun read(): ByteArray = pipes.toBrowser.poll(10, TimeUnit.SECONDS) ?: fail("The computer sent nothing")

        fun readJson(): JsonObject = Json.parseToJsonElement(read().decodeToString()).jsonObject

        /** The signed hello; returns the computer's answer ("web_ok" or "web_fail"). */
        fun hello(signFor: String? = null, badSignature: Boolean = false): JsonObject {
            val hello = readJson()
            assertEquals("web_hello", hello.text("t"))
            serverId = hello.text("id")!!
            val nonce = Crypto.unb64(hello.text("nonce")!!)
            val pub = key.public.encoded
            var sig = Signature.getInstance("SHA256withECDSAinP1363Format").run {
                initSign(key.private)
                update("xo-web-auth-v1".toByteArray() + nonce + (signFor ?: serverId).toByteArray())
                sign()
            }
            if (badSignature) sig = sig.copyOf().also { it[5] = (it[5] + 1).toByte() }
            pipes.toServer.put(buildJsonObject {
                put("t", "web_auth"); put("pub", Crypto.b64(pub)); put("sig", Crypto.b64(sig)); put("name", "Test iPad"); put("os", "iPadOS")
            }.toString().toByteArray())
            val sas = ByteBuffer.wrap(Crypto.sha256("xo-web-sas-v1".toByteArray(), nonce, pub)).int.toLong() and 0xFFFFFFFFL
            code = (sas % 1_000_000).toString().padStart(6, '0')
            binding = Crypto.sha256("xo-web-binding-v1".toByteArray(), nonce, pub)
            return readJson()
        }

        /** After "web_ok": answers pings and records everything else. */
        fun run() = thread(isDaemon = true) {
            while (true) {
                val m = pipes.toBrowser.take()
                if (m.isEmpty()) return@thread
                when (m[0]) {
                    OmnicronNode.MSG_CONTROL -> {
                        val j = Json.parseToJsonElement(m.copyOfRange(1, m.size).decodeToString()).jsonObject
                        if (j.text("t") == "ping") control("pong") { put("ts", j["ts"]!!.jsonPrimitive.longOrNull ?: 0L) } else controls += j
                    }
                    OmnicronNode.MSG_DATA -> data += (m[1].toInt() and 0xFF) to m.copyOfRange(2, m.size)
                }
            }
        }

        fun control(type: String, body: JsonObjectBuilder.() -> Unit = {}) =
            pipes.toServer.put(byteArrayOf(OmnicronNode.MSG_CONTROL) + buildJsonObject { put("t", type); body() }.toString().toByteArray())

        fun last(type: String) = controls.lastOrNull { it.text("t") == type }

        companion object {
            fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        }
    }

    private inner class Pc {
        val dir: File = Files.createTempDirectory("xo-web").toFile().also { dirs += it }
        val input = Recorder()
        val screen = ScreenShareService(FakeScreen())
        val remote = RemoteControlService(input)
        val messages = MessageService()
        val node = OmnicronNode(
            FileIdentity(dir), dir, "PC", "TestOS",
            NodeConfig(tcpPort = 0, discoveryPort = DatagramSocket(0).use { it.localPort }, beaconPorts = emptyList(), useBroadcast = false, tickMs = 200, pingIntervalMs = 300),
            logger = { println("[PC] $it") },
        ).also {
            it.register(screen); it.register(remote); it.register(messages)
            it.start()
            nodes += it
        }

        fun connect(b: Browser) = thread(isDaemon = true) { node.acceptBrowser(b.pipes.server, "TLS 1.3 · test") }

        fun device(b: Browser) = node.devices.value.firstOrNull { it.id == Crypto.deviceId(b.key.public.encoded) }
    }

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(20) }
        fail("Timed out waiting for: $what")
    }

    private fun pairNew(pc: Pc, b: Browser) {
        pc.connect(b)
        assertEquals("web_ok", b.hello().text("t"))
        b.run()
        b.control("status") { put("trusted", false); put("name", "Test iPad") }
        waitFor("pairing request") { pc.device(b)?.status == DeviceStatus.PAIRING }
        assertEquals(b.code, pc.device(b)!!.pairingCode, "Both screens must show the same code")
        pc.node.acceptPairing(pc.device(b)!!.id)
        waitFor("accepted here") { b.last("pair_accept") != null }
        b.control("pair_accept")
        waitFor("connected") { pc.device(b)?.status == DeviceStatus.CONNECTED }
    }

    @Test
    fun aBrowserPairsWithTheCodeAndOnlyGetsWhatTheUserAllows() {
        val pc = Pc()
        val b = Browser()
        pairNew(pc, b)

        val dev = pc.device(b)!!
        assertTrue(dev.browser)
        assertEquals("iPadOS (browser)", dev.os)
        assertEquals("Test iPad", dev.name)
        assertFalse(dev.canConnect, "Browsers connect here; nothing to dial")

        // The screen service introduces itself, without revealing anything before permission.
        waitFor("screen state") { b.last("sd_state") != null }
        assertEquals(false, b.last("sd_state")!!["allowed"]?.jsonPrimitive?.booleanOrNull)

        // Remote control is blocked after pairing: input is ignored.
        b.control("rc_a") { put("d", "D1"); put("x", 0.5); put("y", 0.5) }
        b.control("rc_c") { put("b", "LEFT"); put("n", 1) }
        Thread.sleep(400)
        assertTrue(pc.input.events.isEmpty(), "No input before the user allows it")

        // Messages are allowed for apps by default, but a browser never reaches that service.
        b.control("msg_text") { put("id", "m1"); put("text", "hello"); put("at", 1L) }
        Thread.sleep(300)
        assertTrue(pc.messages.messages.value.isEmpty(), "Services not made for browsers must not see them")

        pc.node.setPermission(dev.id, Feature.REMOTE_CONTROL, true)
        // Unset, the keyboard follows remote control (kept from older versions); here it is chosen.
        pc.node.setPermission(dev.id, Feature.KEYBOARD, false)
        b.control("rc_a") { put("d", "D1"); put("x", 0.25); put("y", 0.75) }
        b.control("rc_c") { put("b", "LEFT"); put("n", 1) }
        waitFor("input arrives") { pc.input.events.size >= 3 }
        assertEquals(listOf("to D1 0.25 0.75", "LEFT true", "LEFT false"), pc.input.events.take(3))
        b.control("rc_t") { put("text", "typed") }
        Thread.sleep(300)
        assertFalse(pc.input.events.any { it.startsWith("text") }, "The keyboard is a separate permission")
        pc.node.setPermission(dev.id, Feature.KEYBOARD, true)
        b.control("rc_t") { put("text", "typed") }
        waitFor("typing allowed") { "text typed" in pc.input.events }

        // The screen, once allowed.
        pc.node.setPermission(dev.id, Feature.SCREEN, true)
        waitFor("screen allowed") { b.last("sd_state")?.get("allowed")?.jsonPrimitive?.booleanOrNull == true }
        b.control("sd_start") { put("d", "D1"); put("w", 1024); put("h", 768) }
        waitFor("a frame") { b.data.any { it.first == 4 } }

        // Revoked: the session ends and the same browser key must pair again.
        pc.node.revoke(dev.id)
        waitFor("closed") { b.pipes.closed }
        val again = Browser(b.key)
        pc.connect(again)
        assertEquals("web_ok", again.hello().text("t"))
        again.run()
        again.control("status") { put("trusted", true); put("name", "Test iPad") }
        waitFor("must pair again") { pc.device(again)?.status == DeviceStatus.PAIRING }
    }

    @Test
    fun aKnownBrowserReconnectsWithoutPairing() {
        val pc = Pc()
        val b = Browser()
        pairNew(pc, b)
        pc.node.disconnect(pc.device(b)!!.id)
        waitFor("closed") { b.pipes.closed }

        val back = Browser(b.key)
        pc.connect(back)
        assertEquals("web_ok", back.hello().text("t"))
        back.run()
        back.control("status") { put("trusted", true); put("name", "Test iPad") }
        waitFor("connected again") { pc.device(back)?.status == DeviceStatus.CONNECTED }
    }

    @Test
    fun aForgedOrMisdirectedSignatureIsRefused() {
        val pc = Pc()
        val forged = Browser()
        pc.connect(forged)
        assertEquals("web_fail", forged.hello(badSignature = true).text("t"))
        waitFor("closed") { forged.pipes.closed }

        // A signature made for another computer can't be replayed here.
        val replay = Browser()
        pc.connect(replay)
        assertEquals("web_fail", replay.hello(signFor = "AAAA-BBBB-CCCC-DDDD").text("t"))
        assertTrue(pc.node.devices.value.none { it.browser }, "No device appears for a failed hello")
    }

    @Test
    fun theConnectionPasswordAppliesToBrowsersToo() {
        val pc = Pc()
        assertTrue(pc.node.setPassword("correct horse".toCharArray()))
        val b = Browser()
        pc.connect(b)
        assertEquals("web_ok", b.hello().text("t"))
        b.run()
        b.control("status") { put("trusted", false); put("name", "Test iPad") }
        waitFor("password challenge") { b.last("pw_req") != null }
        pc.node.acceptPairing(pc.device(b)!!.id)
        b.control("pair_accept")
        Thread.sleep(400)
        assertEquals(DeviceStatus.PAIRING, pc.device(b)!!.status, "Not paired without the password")

        val req = b.last("pw_req")!!
        val key = ConnectionPassword.derive("correct horse".toCharArray(), Crypto.unb64(req.text("salt")!!), req["iter"]!!.jsonPrimitive.longOrNull!!.toInt())
        val proof = ConnectionPassword.proof(key, Crypto.unb64(req.text("nonce")!!), b.binding)
        b.control("pw_proof") { put("proof", Crypto.b64(proof)) }
        waitFor("connected with password") { pc.device(b)?.status == DeviceStatus.CONNECTED }
    }

    private companion object {
        fun JsonObject.text(key: String) = this[key]?.jsonPrimitive?.contentOrNull
    }
}
