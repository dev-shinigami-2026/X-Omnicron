package xo.core

import xo.core.web.HttpRequest
import xo.core.web.WebSocket
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebSocketTest {
    /** A frame as a browser sends it: always masked. */
    private fun frame(opcode: Int, payload: ByteArray, fin: Boolean = true, masked: Boolean = true, rsv: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or rsv or opcode)
        val m = if (masked) 0x80 else 0
        when {
            payload.size < 126 -> out.write(m or payload.size)
            payload.size < 0x10000 -> { out.write(m or 126); out.write(payload.size shr 8); out.write(payload.size and 0xFF) }
            else -> { out.write(m or 127); repeat(4) { out.write(0) }; for (s in 24 downTo 0 step 8) out.write((payload.size shr s) and 0xFF) }
        }
        if (masked) {
            val mask = Random.nextBytes(4)
            out.write(mask)
            out.write(ByteArray(payload.size) { (payload[it].toInt() xor mask[it and 3].toInt()).toByte() })
        } else out.write(payload)
        return out.toByteArray()
    }

    private fun socket(vararg frames: ByteArray, max: Int = WebSocket.DEFAULT_MAX_MESSAGE): Pair<WebSocket, ByteArrayOutputStream> {
        val out = ByteArrayOutputStream()
        return WebSocket(ByteArrayInputStream(frames.fold(ByteArray(0)) { a, b -> a + b }), out, max) to out
    }

    @Test
    fun acceptKeyMatchesTheRfcExample() {
        // RFC 6455 section 1.3.
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.acceptKey("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test
    fun readsMessagesOfEverySizeAndJoinsFragments() {
        val small = Random.nextBytes(10)
        val medium = Random.nextBytes(300)
        val large = Random.nextBytes(70_000)
        val (ws, _) = socket(
            frame(2, small), frame(2, medium), frame(2, large),
            frame(2, "ab".toByteArray(), fin = false), frame(9, "p".toByteArray()), frame(0, "cd".toByteArray()),
        )
        assertContentEquals(small, ws.receive())
        assertContentEquals(medium, ws.receive())
        assertContentEquals(large, ws.receive())
        assertEquals("abcd", ws.receive()!!.decodeToString(), "A ping between fragments is allowed")
    }

    @Test
    fun answersPingsAndCloses() {
        val (ws, out) = socket(frame(9, "hi".toByteArray()), frame(8, byteArrayOf(0x03, 0xE8.toByte())))
        assertNull(ws.receive())
        val bytes = out.toByteArray()
        assertContentEquals(byteArrayOf(0x8A.toByte(), 2) + "hi".toByteArray(), bytes.copyOfRange(0, 4), "Pong with the same payload")
        assertContentEquals(byteArrayOf(0x88.toByte(), 2, 0x03, 0xE8.toByte()), bytes.copyOfRange(4, 8), "Close echoed")
        assertTrue(ws.isClosed)
    }

    @Test
    fun sendsUnmaskedFramesWithTheRightLength() {
        for (n in listOf(0, 125, 126, 65_535, 65_536)) {
            val out = ByteArrayOutputStream()
            WebSocket(ByteArrayInputStream(ByteArray(0)), out).send(ByteArray(n) { 7 })
            val b = out.toByteArray()
            assertEquals(0x82, b[0].toInt() and 0xFF)
            val header = when { n < 126 -> 2; n < 0x10000 -> 4; else -> 10 }
            assertEquals(header + n, b.size, "size $n")
            assertEquals(0, b[1].toInt() and 0x80, "Server frames are not masked")
        }
    }

    @Test
    fun refusesWhatABrowserMustNotSend() {
        val bad = listOf(
            "unmasked" to frame(2, "x".toByteArray(), masked = false),
            "text" to frame(1, "x".toByteArray()),
            "reserved bit" to frame(2, "x".toByteArray(), rsv = 0x40),
            "fragmented ping" to frame(9, "x".toByteArray(), fin = false),
            "lone continuation" to frame(0, "x".toByteArray()),
            "unknown opcode" to frame(3, "x".toByteArray()),
            "too large" to frame(2, ByteArray(2000)),
        )
        for ((what, f) in bad) {
            val (ws, out) = socket(f, max = 1000)
            assertFailsWith<IOException>(what) { ws.receive() }
            assertTrue(ws.isClosed, what)
            assertEquals(0x88, out.toByteArray()[0].toInt() and 0xFF, "$what: a close frame is sent")
        }
        // A message that only grows too large across fragments is refused too.
        val (ws, _) = socket(frame(2, ByteArray(600), fin = false), frame(0, ByteArray(600)), max = 1000)
        assertFailsWith<IOException> { ws.receive() }
    }

    @Test
    fun readsAnUpgradeRequest() {
        val head = "GET /ws?x=1 HTTP/1.1\r\nHost: 192.168.1.5:47100\r\nUpgrade: websocket\r\nConnection: keep-alive, Upgrade\r\n" +
            "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nOrigin: https://192.168.1.5:47100\r\n\r\n"
        val r = HttpRequest.read(ByteArrayInputStream(head.toByteArray()))
        assertEquals("/ws", r.route)
        assertEquals("https://192.168.1.5:47100", r.header("Origin"))
        assertNull(WebSocket.upgradeProblem(r))
        assertTrue(WebSocket.upgradeResponse(r).decodeToString().contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))

        val plain = HttpRequest.read(ByteArrayInputStream("GET / HTTP/1.1\r\nHost: a\r\n\r\n".toByteArray()))
        assertNotNull(WebSocket.upgradeProblem(plain))
    }

    @Test
    fun refusesOversizedOrMalformedRequests() {
        assertFailsWith<IOException> { HttpRequest.read(ByteArrayInputStream(("GET / HTTP/1.1\r\nX: " + "a".repeat(20_000) + "\r\n\r\n").toByteArray())) }
        assertFailsWith<IOException> { HttpRequest.read(ByteArrayInputStream("GET http://evil/ HTTP/1.1\r\n\r\n".toByteArray())) }
        assertFailsWith<IOException> { HttpRequest.read(ByteArrayInputStream("HELLO\r\n\r\n".toByteArray())) }
        assertFailsWith<IOException> { HttpRequest.read(ByteArrayInputStream("GET / HTTP/1.1\r\nHost".toByteArray())) }
    }
}
