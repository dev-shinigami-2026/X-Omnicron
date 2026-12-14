package xo.core.web

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xo.core.OmnicronNode
import xo.core.net.LocalCa
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Serves the web viewer, so a tablet with no X Omnicron app (an iPad) can use this computer's
 * screen through its browser. Off unless the user turns it on.
 *
 * - [setupPort], plain HTTP: only the setup page and the CA certificate (as an iPad profile and
 *   as a .crt). Nothing on it can reach the computer.
 * - [viewerPort], HTTPS with a certificate from [LocalCa]: the viewer page and its WebSocket.
 *   The WebSocket carries the usual session protocol; the browser pairs like any device
 *   ([OmnicronNode.acceptBrowser]) and gets only what the user allows.
 *
 * Only devices on private networks are served. The WebSocket only accepts pages from this server
 * itself (Origin and Host checks), so other websites the tablet visits can't connect to it.
 */
class WebViewerServer(
    private val node: OmnicronNode,
    private val ca: LocalCa,
    /** The viewer's files by name ("index.html", "viewer.js", "style.css", "icon.png"). */
    private val files: (String) -> ByteArray?,
    val viewerPort: Int = DEFAULT_VIEWER_PORT,
    val setupPort: Int = DEFAULT_SETUP_PORT,
    /**
     * Development only: also serve the viewer over plain HTTP on this loopback port (browsers
     * treat http://localhost as secure). Reachable from this computer only.
     */
    private val devLoopbackPort: Int? = null,
    private val logger: (String) -> Unit = {},
    /** Tests: accept connections from loopback on the private ports too. */
    internal val testLoopbackClients: Boolean = false,
) {
    data class State(
        val running: Boolean = false,
        val error: String? = null,
        /** Setup addresses, one per local network ("http://192.168.1.20:47824/"). */
        val setupUrls: List<String> = emptyList(),
        val viewerPort: Int = 0,
        val setupPort: Int = 0,
        val fingerprint: String = "",
    )

    private val _state = MutableStateFlow(State(fingerprint = ca.shortFingerprint))
    val state: StateFlow<State> = _state.asStateFlow()

    private val sockets = mutableListOf<ServerSocket>()
    private val connections = Semaphore(MAX_CONNECTIONS)
    @Volatile private var running = false
    @Volatile private var tls: Pair<Set<String>, SSLContext>? = null

    @Synchronized
    fun start() {
        if (running) return
        try {
            val viewer = listen(viewerPort, null)
            val setup = listen(setupPort, null)
            val dev = devLoopbackPort?.let { listen(it, InetAddress.getLoopbackAddress()) }
            running = true
            context() // Issue the certificate now, not on the first visit.
            accept(viewer, Kind.VIEWER)
            accept(setup, Kind.SETUP)
            if (dev != null) {
                accept(dev, Kind.DEV)
                logger("[web] Development viewer on http://localhost:${dev.localPort}/ (this computer only)")
            }
            _state.value = State(true, null, setupUrls(setup.localPort), viewer.localPort, setup.localPort, ca.shortFingerprint)
            logger("[web] Web viewer on: setup port ${setup.localPort}, viewer port ${viewer.localPort} (HTTPS)")
        } catch (e: Exception) {
            closeSockets()
            running = false
            _state.value = State(false, "Can't open the web viewer ports: ${e.message}", fingerprint = ca.shortFingerprint)
            logger("[web] Can't start: ${e.message}")
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        closeSockets()
        _state.value = State(false, fingerprint = ca.shortFingerprint)
        logger("[web] Web viewer stopped")
    }

    /** Addresses may change (another Wi-Fi, a hotspot): refresh what the setup screen shows. */
    fun refreshAddresses() {
        val s = _state.value
        if (s.running) _state.value = s.copy(setupUrls = setupUrls(s.setupPort))
    }

    private fun listen(port: Int, bind: InetAddress?): ServerSocket =
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bind, port), 32)
        }.also { synchronized(sockets) { sockets += it } }

    private fun closeSockets() = synchronized(sockets) {
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }

    private enum class Kind { VIEWER, SETUP, DEV }

    private fun accept(server: ServerSocket, kind: Kind) = thread(name = "xo-web-${kind.name.lowercase()}", isDaemon = true) {
        while (running && !server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: continue
            val from = socket.inetAddress
            val allowed = when (kind) {
                Kind.DEV -> from.isLoopbackAddress
                else -> LocalCa.isPermitted(from) || (testLoopbackClients && from.isLoopbackAddress)
            }
            if (!allowed || !connections.tryAcquire()) {
                runCatching { socket.close() }
                continue
            }
            thread(name = "xo-web-conn", isDaemon = true) {
                var handedOver = false
                try {
                    socket.soTimeout = REQUEST_TIMEOUT_MS
                    socket.tcpNoDelay = true
                    handedOver = serve(socket, kind)
                } catch (_: Exception) {
                } finally {
                    connections.release()
                    if (!handedOver) runCatching { socket.close() }
                }
            }
        }
    }

    /** Answers one request. True if the socket now belongs to a browser session. */
    private fun serve(raw: Socket, kind: Kind): Boolean {
        val socket = if (kind == Kind.VIEWER) wrap(raw) else raw
        val input = BufferedInputStream(socket.getInputStream())
        val output = BufferedOutputStream(socket.getOutputStream())
        val request = HttpRequest.read(input)
        fun refuse(status: Int, text: String): Boolean {
            respond(output, status, "text/plain; charset=utf-8", text.toByteArray())
            return false
        }
        if (request.method != "GET" && request.method != "HEAD") return refuse(405, "Method not allowed")
        val host = request.header("host").orEmpty()
        val (hostName, hostPort) = splitHost(host)
        val hostOk = hostPort == socket.localPort && when (kind) {
            Kind.DEV -> hostName == "localhost" || hostName == "127.0.0.1"
            else -> isLocalName(hostName)
        }
        // Only this computer's own private addresses and .local name: a page reached under
        // another name (DNS rebinding) gets nothing.
        if (!hostOk) return refuse(421, "Wrong address")
        if (kind == Kind.SETUP) {
            serveSetup(request, output, hostName)
            return false
        }
        val scheme = if (kind == Kind.VIEWER) "https" else "http"
        if (request.route != "/ws") {
            serveViewer(request, output, "${if (kind == Kind.VIEWER) "wss" else "ws"}://$host")
            return false
        }
        // The WebSocket: only for the viewer page served from here.
        val origin = request.header("origin")
        if (origin == null || !origin.equals("$scheme://$host", ignoreCase = true)) {
            logger("[web] Refused a WebSocket from ${raw.inetAddress.hostAddress}: page from ${origin ?: "nowhere"}")
            return refuse(403, "Forbidden")
        }
        WebSocket.upgradeProblem(request)?.let { return refuse(400, it) }
        output.write(WebSocket.upgradeResponse(request))
        output.flush()
        socket.soTimeout = 0
        val security = (socket as? SSLSocket)?.session?.let { "${it.protocol.replace("TLSv", "TLS ")} · ${it.cipherSuite} · web viewer" }
            ?: "Plain HTTP on this computer only (development)"
        node.acceptBrowser(WebSocketPipe(socket, WebSocket(input, output)), security)
        return true
    }

    private fun serveViewer(request: HttpRequest, out: OutputStream, wsOrigin: String) {
        val name = when (request.route) {
            "/", "/index.html" -> "index.html"
            "/viewer.js", "/style.css", "/icon.png" -> request.route.drop(1)
            "/manifest.webmanifest" -> return respond(out, 200, "application/manifest+json", manifest(), head = request.method == "HEAD")
            else -> return respond(out, 404, "text/plain", "Not found".toByteArray())
        }
        val body = files(name) ?: return respond(out, 404, "text/plain", "Not found".toByteArray())
        respond(out, 200, contentType(name), body, csp = viewerCsp(wsOrigin), head = request.method == "HEAD")
    }

    private fun serveSetup(request: HttpRequest, out: OutputStream, hostName: String) {
        val head = request.method == "HEAD"
        when (request.route) {
            "/" -> respond(out, 200, "text/html; charset=utf-8", setupPage(hostName), csp = SETUP_CSP, head = head)
            "/style.css", "/icon.png" -> files(request.route.drop(1))?.let { respond(out, 200, contentType(request.route), it, head = head) }
                ?: respond(out, 404, "text/plain", "Not found".toByteArray())
            "/x-omnicron.mobileconfig" -> respond(
                out, 200, "application/x-apple-aspen-config", ca.mobileConfig(node.local.value.name), head = head,
                extra = "Content-Disposition: attachment; filename=\"X-Omnicron.mobileconfig\"\r\n",
            )
            "/x-omnicron-ca.crt" -> respond(
                out, 200, "application/x-x509-ca-cert", ca.certificate.encoded, head = head,
                extra = "Content-Disposition: attachment; filename=\"X-Omnicron-CA.crt\"\r\n",
            )
            else -> respond(out, 404, "text/plain", "Not found".toByteArray())
        }
    }

    private fun respond(
        out: OutputStream, status: Int, type: String, body: ByteArray,
        csp: String? = null, head: Boolean = false, extra: String = "",
    ) {
        val reason = mapOf(200 to "OK", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 405 to "Method Not Allowed", 421 to "Misdirected Request")[status] ?: "Error"
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Cross-Origin-Opener-Policy: same-origin\r\n")
            append("Cross-Origin-Resource-Policy: same-origin\r\n")
            append("X-Frame-Options: DENY\r\n")
            if (csp != null) append("Content-Security-Policy: $csp\r\n")
            append(extra)
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        if (!head) out.write(body)
        out.flush()
    }

    // ------------------------------------------------------------------ TLS

    private fun wrap(raw: Socket): SSLSocket {
        val s = context().socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket
        s.useClientMode = false
        val supported = s.supportedProtocols.toSet()
        s.enabledProtocols = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }.toTypedArray()
        val strong = s.supportedCipherSuites.filter {
            it.startsWith("TLS_AES_") || it.startsWith("TLS_CHACHA20_") ||
                (it.startsWith("TLS_ECDHE_ECDSA_WITH_") && (it.contains("_GCM_") || it.contains("CHACHA20")))
        }
        if (strong.isNotEmpty()) s.enabledCipherSuites = strong.toTypedArray()
        s.startHandshake()
        return s
    }

    /** The server certificate covers this computer's current private addresses; re-issued when they change. */
    @Synchronized
    private fun context(): SSLContext {
        val addresses = privateAddresses()
        val names = localNames()
        val key = (addresses.map { it.hostAddress } + names).toSet()
        tls?.takeIf { it.first == key }?.let { return it.second }
        // With no network and no name yet, the certificate covers only a .local placeholder
        // (nothing can reach the server then); it is re-issued as soon as an address appears.
        val issued = ca.issue(addresses, names.ifEmpty { if (addresses.isEmpty()) listOf("x-omnicron.local") else emptyList() })
        logger("[web] Certificate issued for ${key.ifEmpty { setOf("no address yet") }.joinToString()}")
        return issued.sslContext().also { tls = key to it }
    }

    private fun privateAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filter { it is Inet4Address && LocalCa.isPermitted(it) }
    }.getOrDefault(emptyList())

    private fun localNames(): List<String> = runCatching {
        val h = InetAddress.getLocalHost().hostName.lowercase().removeSuffix(".local").substringBefore('.')
        if (h != "localhost" && h.matches(Regex("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?"))) listOf("$h.local") else emptyList()
    }.getOrDefault(emptyList())

    private fun setupUrls(port: Int): List<String> = privateAddresses().map { "http://${it.hostAddress}:$port/" }

    private fun isLocalName(host: String): Boolean {
        if (host.endsWith(".local")) return host.removeSuffix(".local").matches(Regex("[a-z0-9-]{1,63}"))
        if (!host.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) return false
        return runCatching { LocalCa.isPermitted(InetAddress.getByName(host)) }.getOrDefault(false)
    }

    private fun splitHost(host: String): Pair<String, Int> {
        val i = host.lastIndexOf(':')
        if (i <= 0) return host.lowercase() to -1
        return host.substring(0, i).lowercase() to (host.substring(i + 1).toIntOrNull() ?: -1)
    }

    // ------------------------------------------------------------------ pages

    private fun manifest(): ByteArray = """
        {"name":"X Omnicron","short_name":"X Omnicron","start_url":"/","display":"fullscreen",
         "background_color":"#0D0E11","theme_color":"#0D0E11","icons":[{"src":"/icon.png","sizes":"256x256","type":"image/png"}]}
    """.trimIndent().toByteArray()

    private fun setupPage(hostName: String): ByteArray {
        val pc = esc(node.local.value.name)
        val viewer = esc("https://$hostName:${_state.value.viewerPort.takeIf { it > 0 } ?: viewerPort}/")
        val fp = esc(ca.shortFingerprint)
        return """
            <!DOCTYPE html>
            <html lang="en"><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Set up the X Omnicron web viewer</title>
            <link rel="stylesheet" href="/style.css"></head>
            <body><main class="panel" style="max-width:640px">
            <header class="brand"><img src="/icon.png" alt="" class="logo"><div><h1>X Omnicron</h1><p class="sub">Web viewer for $pc</p></div></header>
            <section class="view">
            <h2>Already set up?</h2>
            <p><a class="button" href="$viewer">Open the web viewer</a></p>
            <p class="hint">If Safari says the connection is not private, do the one-time setup below first.</p>
            </section>
            <section class="view" style="margin-top:16px">
            <h2>One-time setup on an iPad</h2>
            <p>This lets the iPad check that the viewer really comes from $pc, so nobody else on the network can pretend to be it.</p>
            <ol class="steps">
            <li><a class="button" href="/x-omnicron.mobileconfig">Download the profile</a><br>Safari asks to allow a configuration profile: tap <b>Allow</b>, then <b>Close</b>.</li>
            <li>Open <b>Settings</b>. Tap <b>Profile Downloaded</b> near the top, then <b>Install</b>, enter the iPad passcode, and tap <b>Install</b> again.
              iPadOS labels it "Not Verified": it is made by your own computer, not bought from a certificate company.</li>
            <li>In <b>Settings → General → About → Certificate Trust Settings</b>, turn on <b>X Omnicron local CA ($pc)</b>.</li>
            <li>Optional check: in <b>Settings → General → VPN &amp; Device Management</b>, open the profile, then <b>More Details</b>.
              Its SHA-256 fingerprint must start with <span class="mono">$fp</span>, the same as in X Omnicron on the computer.</li>
            <li><a class="button" href="$viewer">Open the web viewer</a> and compare the pairing code with the computer.
              Tip: Share → <b>Add to Home Screen</b> keeps it one tap away.</li>
            </ol>
            </section>
            <section class="view" style="margin-top:16px">
            <h2>Other tablets and computers</h2>
            <p>Download <a href="/x-omnicron-ca.crt">the certificate</a> and install it as a trusted CA certificate (where to find this differs by device), then open the web viewer.
              Android devices can use the X Omnicron app instead.</p>
            </section>
            <p class="note">The certificate can only vouch for private network addresses and .local names, not for websites.
              Remove the profile at any time to stop trusting it.</p>
            </main></body></html>
        """.trimIndent().toByteArray()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        const val DEFAULT_VIEWER_PORT = 47823
        const val DEFAULT_SETUP_PORT = 47824
        private const val MAX_CONNECTIONS = 24
        private const val REQUEST_TIMEOUT_MS = 15_000
        private const val SETUP_CSP = "default-src 'none'; style-src 'self'; img-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        private fun viewerCsp(ws: String) =
            "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; connect-src 'self' $ws; " +
                "manifest-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        private fun contentType(name: String) = when (name.substringAfterLast('.')) {
            "html" -> "text/html; charset=utf-8"
            "js" -> "text/javascript; charset=utf-8"
            "css" -> "text/css; charset=utf-8"
            "png" -> "image/png"
            else -> "application/octet-stream"
        }
    }
}
