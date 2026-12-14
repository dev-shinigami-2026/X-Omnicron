package xo.core.web

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/** A request line and headers, as a browser sends them. Header names are lower case. */
class HttpRequest(val method: String, val path: String, val headers: Map<String, String>) {
    fun header(name: String) = headers[name.lowercase()]

    /** The path without its query string. */
    val route: String get() = path.substringBefore('?').substringBefore('#')

    companion object {
        /**
         * Reads one request head (no body: the web viewer only uses GET). Throws on anything
         * malformed or larger than [maxBytes], so a slow or hostile client can't hold memory.
         */
        fun read(input: InputStream, maxBytes: Int = 16 * 1024): HttpRequest {
            val head = ByteArrayOutputStream()
            var last4 = 0
            while (true) {
                val b = input.read()
                if (b < 0) throw EOFException("Connection closed before the request ended")
                head.write(b)
                last4 = (last4 shl 8) or b
                if (last4 == 0x0D0A0D0A) break
                if (head.size() > maxBytes) throw IOException("Request head too large")
            }
            val lines = head.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
            val parts = lines.firstOrNull()?.split(' ') ?: throw IOException("Empty request")
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw IOException("Not an HTTP/1 request")
            val headers = HashMap<String, String>()
            for (line in lines.drop(1)) {
                val i = line.indexOf(':')
                if (i <= 0) throw IOException("Malformed header")
                val name = line.substring(0, i).trim().lowercase()
                val value = line.substring(i + 1).trim()
                // Repeated headers are joined, as RFC 9110 allows for list values.
                headers[name] = headers[name]?.let { "$it, $value" } ?: value
            }
            if (!parts[1].startsWith("/")) throw IOException("Only origin-form request targets are accepted")
            return HttpRequest(parts[0], parts[1], headers)
        }
    }
}

/**
 * The server side of a WebSocket (RFC 6455), carrying binary messages only.
 *
 * Frames from the browser must be masked; text frames, reserved bits and extensions are
 * refused; control frames are answered (ping) or end the connection (close). Messages larger
 * than [maxMessage] end the connection, so a client can't make the computer buffer without limit.
 */
class WebSocket(input: InputStream, private val output: OutputStream, private val maxMessage: Int = DEFAULT_MAX_MESSAGE) {
    private val input = input
    private val writeLock = Any()
    @Volatile var isClosed = false
        private set

    /** The next complete binary message, or null once the other side closed the connection. */
    fun receive(): ByteArray? {
        if (isClosed) return null
        val message = ByteArrayOutputStream()
        var inMessage = false
        while (true) {
            val b0 = readByte()
            val b1 = readByte()
            val fin = b0 and 0x80 != 0
            if (b0 and 0x70 != 0) return fail(1002, "Reserved bits set")
            val opcode = b0 and 0x0F
            if (b1 and 0x80 == 0) return fail(1002, "Frames from a browser must be masked")
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((readByte() shl 8) or readByte()).toLong()
            else if (len == 127L) {
                len = 0
                repeat(8) { len = (len shl 8) or readByte().toLong() }
                if (len < 0) return fail(1002, "Bad length")
            }
            val mask = ByteArray(4).also { readFully(it) }
            val control = opcode and 0x08 != 0
            if (control && (len > 125 || !fin)) return fail(1002, "Bad control frame")
            if (!control && message.size() + len > maxMessage) return fail(1009, "Message too large")
            val payload = ByteArray(len.toInt()).also { readFully(it) }
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            when (opcode) {
                OP_CLOSE -> {
                    sendFrame(OP_CLOSE, payload.copyOf(minOf(payload.size, 2)))
                    isClosed = true
                    return null
                }
                OP_PING -> sendFrame(OP_PONG, payload)
                OP_PONG -> Unit
                OP_BINARY -> {
                    if (inMessage) return fail(1002, "New message before the last one ended")
                    message.write(payload)
                    if (fin) return message.toByteArray()
                    inMessage = true
                }
                OP_CONTINUATION -> {
                    if (!inMessage) return fail(1002, "Continuation without a message")
                    message.write(payload)
                    if (fin) return message.toByteArray()
                }
                OP_TEXT -> return fail(1003, "Only binary messages are accepted")
                else -> return fail(1002, "Unknown opcode $opcode")
            }
        }
    }

    /** Sends one binary message. Safe to call from several threads. */
    fun send(message: ByteArray) {
        if (isClosed) throw IOException("WebSocket closed")
        sendFrame(OP_BINARY, message)
    }

    /** Sends a close frame (once) and marks the connection closed. */
    fun close(code: Int = 1000, reason: String = "") {
        if (isClosed) return
        isClosed = true
        runCatching {
            val r = reason.toByteArray().let { it.copyOf(minOf(it.size, 123)) }
            sendFrame(OP_CLOSE, byteArrayOf((code shr 8).toByte(), code.toByte()) + r)
        }
    }

    private fun fail(code: Int, reason: String): ByteArray? {
        close(code, reason)
        throw IOException("WebSocket protocol error: $reason")
    }

    private fun sendFrame(opcode: Int, payload: ByteArray) = synchronized(writeLock) {
        val n = payload.size
        val head = when {
            n < 126 -> byteArrayOf((0x80 or opcode).toByte(), n.toByte())
            n < 0x10000 -> byteArrayOf((0x80 or opcode).toByte(), 126, (n shr 8).toByte(), n.toByte())
            else -> byteArrayOf((0x80 or opcode).toByte(), 127, 0, 0, 0, 0, (n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
        }
        output.write(head)
        output.write(payload)
        output.flush()
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw EOFException("Connection closed")
        return b
    }

    private fun readFully(buf: ByteArray) {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) throw EOFException("Connection closed")
            off += n
        }
    }

    companion object {
        const val DEFAULT_MAX_MESSAGE = 1024 * 1024
        private const val OP_CONTINUATION = 0
        private const val OP_TEXT = 1
        private const val OP_BINARY = 2
        private const val OP_CLOSE = 8
        private const val OP_PING = 9
        private const val OP_PONG = 10
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** The Sec-WebSocket-Accept value for a client's Sec-WebSocket-Key. */
        fun acceptKey(key: String): String =
            Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key.trim() + GUID).toByteArray()))

        /** Null if [request] is a valid WebSocket upgrade, otherwise why not. */
        fun upgradeProblem(request: HttpRequest): String? {
            if (request.method != "GET") return "not a GET request"
            if (request.header("upgrade")?.lowercase() != "websocket") return "no WebSocket upgrade"
            if (request.header("connection")?.lowercase()?.split(',')?.map { it.trim() }?.contains("upgrade") != true) return "no Connection: Upgrade"
            if (request.header("sec-websocket-version") != "13") return "unsupported WebSocket version"
            val key = request.header("sec-websocket-key") ?: return "no Sec-WebSocket-Key"
            if (runCatching { Base64.getDecoder().decode(key.trim()).size }.getOrNull() != 16) return "bad Sec-WebSocket-Key"
            return null
        }

        /** The 101 answer that completes the upgrade. */
        fun upgradeResponse(request: HttpRequest): ByteArray = (
            "HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: ${acceptKey(request.header("sec-websocket-key")!!)}\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
    }
}

/** A WebSocket on a socket, as the [MessagePipe] a browser session runs on. */
class WebSocketPipe(private val socket: Socket, private val ws: WebSocket) : MessagePipe {
    override fun send(message: ByteArray) = ws.send(message)
    override fun receive(): ByteArray? = ws.receive()
    override fun close() {
        ws.close()
        runCatching { socket.close() }
    }
    override fun setReadTimeout(ms: Int) { socket.soTimeout = ms }
    override val localAddress: InetAddress? get() = socket.localAddress
    override val remoteAddress: InetAddress? get() = socket.inetAddress
    override val remotePort: Int get() = socket.port
}
