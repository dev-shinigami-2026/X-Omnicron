package xo.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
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
import xo.core.discovery.Beacon
import xo.core.discovery.Discovery
import xo.core.discovery.MdnsDiscovery
import xo.core.discovery.MdnsService
import xo.core.identity.DeviceIdentity
import xo.core.identity.deviceId
import xo.core.net.HandshakeException
import xo.core.net.Net
import xo.core.net.SecureChannel
import xo.core.net.SessionTransport
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * One device's participation in the X Omnicron ecosystem: it listens for connections,
 * announces itself and discovers peers on the local network, runs pairing, keeps the
 * trusted-device list, and maintains live encrypted sessions to any number of peers.
 *
 * Nothing here contacts the internet.
 */
class OmnicronNode(
    private val identity: DeviceIdentity,
    private val storageDir: File,
    defaultName: String,
    val os: String,
    private val config: NodeConfig = NodeConfig(),
    private val logger: (String) -> Unit = {},
) {
    val id: String = identity.deviceId
    private val publicKeyB64 = Crypto.b64(identity.publicKey)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val actionDispatcher = Dispatchers.IO.limitedParallelism(1)

    init {
        storageDir.mkdirs()
    }

    /** Encrypts everything this node keeps on disk (see [xo.core.security.SecureStore]). */
    val store = xo.core.security.SecureStore.open(storageDir, config.protector, logger)
    private val trust = TrustStore(File(storageDir, "trusted-devices.json"), store)
    /** This device's TLS key and certificate (created on first start). */
    private val tls = xo.core.net.TlsIdentity(storageDir, store)
    private val settingsFile = File(storageDir, "settings.json")
    @Volatile private var settings: NodeSettings = loadSettings(defaultName)

    /** The optional connection password other devices must know to pair with this one. */
    val password = xo.core.security.ConnectionPassword(File(storageDir, "connection-password.json"), config.protector)
    /** Connection history and security events, kept only on this device. */
    val securityLog = xo.core.security.SecurityLog(File(storageDir, "security-log.jsonl"), store)
    private val revokedFile = File(storageDir, "revoked-devices.txt")
    private val revoked: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().apply {
        runCatching { store.readText(revokedFile)?.let { addAll(it.lines().map { l -> l.trim() }.filter { l -> l.isNotEmpty() }) } }
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val discovered = ConcurrentHashMap<String, Beacon>()
    /** Devices found through a USB tunnel (see [NodeConfig.tunnelPorts]). Preferred over Wi-Fi. */
    private val usbBeacons = ConcurrentHashMap<String, Beacon>()
    private val probing = AtomicBoolean(false)
    @Volatile private var lastProbe = 0L
    private val lastUsbUpgrade = ConcurrentHashMap<String, Long>()
    @Volatile private var lastPrune = 0L
    /** Keys: device ID, or "host:port" for manual connections to an unknown device. */
    private val connecting = ConcurrentHashMap<String, Long>()
    /** Devices the user (on either side) explicitly disconnected: no auto-reconnect until asked. */
    private val suppressed: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val lastErrors = ConcurrentHashMap<String, String>()
    private val firstSeenUnconnected = ConcurrentHashMap<String, Long>()
    private val lastAutoAttempt = ConcurrentHashMap<String, Long>()
    private val services = java.util.concurrent.CopyOnWriteArrayList<PeerService>()

    private val _devices = MutableStateFlow<List<DeviceView>>(emptyList())
    val devices: StateFlow<List<DeviceView>> = _devices.asStateFlow()

    private val _local = MutableStateFlow(buildLocalState())
    val local: StateFlow<LocalState> = _local.asStateFlow()

    private val _events = MutableSharedFlow<NodeEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<NodeEvent> = _events.asSharedFlow()

    private var server: ServerSocket? = null
    private var discovery: Discovery? = null
    private var mdns: MdnsDiscovery? = null
    @Volatile private var listenPort = 0
    @Volatile private var listenError: String? = null
    @Volatile private var lastLocalRefresh = 0L
    @Volatile var running = false
        private set

    // ------------------------------------------------------------------ lifecycle

    @Synchronized
    fun start() {
        if (running) return
        running = true
        server = openServer()
        server?.let { s -> thread(name = "xo-accept", isDaemon = true) { acceptLoop(s) } }
        discovery = Discovery(
            listenPort = config.discoveryPort,
            targetPorts = config.beaconPorts,
            extraHosts = config.extraBeaconHosts,
            useBroadcast = config.useBroadcast,
            intervalMs = config.beaconIntervalMs,
            selfId = id,
            payload = ::beaconPayload,
            onBeacon = ::onBeacon,
            log = ::log,
            router = config.router,
        ).also { it.start() }
        mdns = config.mdns?.let { platform ->
            MdnsDiscovery(
                platform = platform,
                selfInfo = { MdnsService(id, settings.deviceName, os, null, listenPort) },
                onBeacon = ::onBeacon,
                log = ::log,
                intervalMs = config.beaconIntervalMs,
            ).also { it.start() }
        }
        scope.launch {
            while (isActive && running) {
                runCatching { tick() }.onFailure { log("Maintenance error: $it") }
                delay(config.tickMs)
            }
        }
        refreshLocal()
        refresh()
        log("Node $id started on port $listenPort")
    }

    /** Safe to call from a UI thread: the goodbye messages are sent from a worker thread. */
    fun stop() {
        synchronized(this) {
            if (!running) return
            running = false
        }
        // Stop accepting first, so no new session can appear while we say goodbye.
        runCatching { server?.close() }
        discovery?.stop()
        mdns?.stop()
        val open = synchronized(sessions) { sessions.values.toList() }
        val goodbye = thread(name = "xo-shutdown", isDaemon = true) {
            open.forEach { it.close("Shutting down", notifyReason = "shutdown") }
        }
        goodbye.join(1_500) // Not holding the node lock here: close() needs it.
        scope.cancel()
        refresh()
    }

    private fun openServer(): ServerSocket? {
        val isWindows = System.getProperty("os.name")?.startsWith("Windows") == true
        for (port in listOf(config.tcpPort, 0).distinct()) {
            try {
                val s = ServerSocket()
                if (!isWindows) s.reuseAddress = true // On Windows this would allow port sharing.
                s.bind(InetSocketAddress(port))
                listenPort = s.localPort
                listenError = if (port != config.tcpPort) {
                    "Port ${config.tcpPort} is in use (is X Omnicron already running?); listening on $listenPort instead"
                } else null
                return s
            } catch (e: IOException) {
                listenError = "Cannot listen on port $port: ${e.message}"
            }
        }
        return null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val sock = try {
                s.accept()
            } catch (e: IOException) {
                if (running) log("Accept failed: ${e.message}")
                break
            }
            scope.launch { handleInbound(sock) }
        }
    }

    // ------------------------------------------------------------------ public API

    /** Plugs a feature engine in. It only ever sees trusted, connected devices. */
    fun register(service: PeerService) {
        require(services.none { it.channel == service.channel || it.controlPrefix == service.controlPrefix }) {
            "Service channel ${service.channel} / prefix ${service.controlPrefix} already registered"
        }
        services += service
        // Devices already connected when the service is added.
        sessions.values.filter { it.state == DeviceStatus.CONNECTED && !it.isClosed && it.accepts(service) }
            .forEach { service.onConnected(it.linkFor(service)) }
    }

    /** Connect (and pair if needed) to a discovered or previously trusted device. */
    fun connectToDevice(deviceId: String) {
        suppressed.remove(deviceId)
        lastErrors.remove(deviceId)
        val b = usbBeacons[deviceId] ?: discovered[deviceId]
        val t = trust.get(deviceId)
        when {
            b != null -> connect(b.host, b.port, deviceId, auto = false)
            t?.lastHost != null && t.lastPort > 0 -> connect(t.lastHost, t.lastPort, deviceId, auto = false)
            else -> emit(NodeEvent.Error("${t?.alias ?: t?.name ?: deviceId} is not nearby and has no known address"))
        }
    }

    /**
     * Connects to "host" or "host:port". Not offered to users (devices are found automatically);
     * kept for tests and diagnostics.
     */
    internal fun connectToAddress(input: String) {
        val text = input.trim()
        if (text.isEmpty()) return emit(NodeEvent.Error("Enter an IP address, e.g. 192.168.1.20"))
        val host: String
        val port: Int
        val colon = text.lastIndexOf(':')
        if (colon > 0 && text.count { it == ':' } == 1) {
            host = text.substring(0, colon)
            port = text.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return emit(NodeEvent.Error("Invalid port in \"$text\""))
        } else {
            host = text
            port = DEFAULT_TCP_PORT
        }
        connect(host, port, expectedId = null, auto = false)
    }

    fun acceptPairing(deviceId: String) = background {
        val s = sessions[deviceId]
        if (s == null) {
            log("Pairing confirm for $deviceId ignored: no active request")
            emit(NodeEvent.Error("That pairing request is no longer active. Start pairing again."))
        } else {
            log("Pairing confirmed locally for ${s.peerName}")
            s.acceptLocally()
        }
    }

    fun rejectPairing(deviceId: String) = background {
        sessions[deviceId]?.let {
            securityLog.append(xo.core.security.EventKind.PAIRING_DECLINED, it.peerId, it.peerName, it.peerOs, method = it.method, detail = "Declined on this device")
            it.sendControl("pair_reject")
            it.close("Pairing declined")
        }
    }

    /**
     * Answers another device's connection password request. The password is turned into a
     * one-time proof here and never sent.
     */
    fun submitPassword(deviceId: String, password: CharArray) = background {
        val s = sessions[deviceId]
        val c = s?.pwChallenge
        if (s == null || c == null) {
            password.fill(' ')
            emit(NodeEvent.Error("That pairing request is no longer active. Start pairing again."))
            return@background
        }
        val key = xo.core.security.ConnectionPassword.derive(password, c.salt, c.iterations)
        password.fill(' ')
        val proof = xo.core.security.ConnectionPassword.proof(key, c.nonce, s.ch.binding)
        s.pwSubmitted = true
        refresh()
        s.sendControl("pw_proof") { put("proof", Crypto.b64(proof)) }
    }

    /** Turns the connection password on, or replaces it. */
    fun setPassword(newPassword: CharArray): Boolean {
        val had = password.enabled
        return try {
            password.set(newPassword)
            securityLog.append(if (had) xo.core.security.EventKind.PASSWORD_CHANGED else xo.core.security.EventKind.PASSWORD_SET)
            refreshLocal()
            true
        } catch (e: IllegalArgumentException) {
            emit(NodeEvent.Error(e.message ?: "Password not accepted"))
            false
        } finally {
            newPassword.fill(' ')
        }
    }

    /** Changes the password after checking the current one. */
    fun changePassword(current: CharArray, newPassword: CharArray): Boolean {
        val ok = password.matches(current)
        current.fill(' ')
        if (!ok) {
            newPassword.fill(' ')
            emit(NodeEvent.Error("The current password isn't right"))
            return false
        }
        return setPassword(newPassword)
    }

    /**
     * Turns the password off. With [current] it is checked first; without (forgotten password)
     * the user at this device resets it, which is recorded.
     */
    fun removePassword(current: CharArray?): Boolean {
        if (current != null) {
            val ok = password.matches(current)
            current.fill(' ')
            if (!ok) {
                emit(NodeEvent.Error("The current password isn't right"))
                return false
            }
        }
        password.remove()
        securityLog.append(xo.core.security.EventKind.PASSWORD_REMOVED, detail = if (current == null) "Reset on this device (forgotten password)" else null)
        refreshLocal()
        return true
    }

    fun setShareDetails(share: Boolean) {
        settings = settings.copy(shareDetails = share)
        saveSettings()
        refreshLocal()
        background { sessions.values.filter { it.state == DeviceStatus.CONNECTED }.forEach { it.sendDetails() } }
    }

    fun setHistoryDays(days: Int) {
        settings = settings.copy(historyDays = days.coerceAtLeast(0))
        saveSettings()
        refreshLocal()
        pruneHistory(force = true)
    }

    fun clearHistory() {
        securityLog.clear()
    }

    private fun pruneHistory(force: Boolean = false) {
        val now = now()
        if (!force && now - lastPrune < 3_600_000L) return
        lastPrune = now
        val days = settings.historyDays
        if (days > 0) securityLog.prune(days * 86_400_000L, now)
    }

    /** Session IDs that are open right now (for the history view). */
    fun liveSessionIds(): Set<String> = sessions.values.filter { !it.isClosed && it.state == DeviceStatus.CONNECTED }.map { it.sessionId }.toSet()

    /** Ends every connection at once. Devices don't reconnect until the user connects again. */
    fun disconnectAll() {
        val open = sessions.values.filter { !it.isClosed }
        open.forEach { suppressed.add(it.peerId) }
        securityLog.append(xo.core.security.EventKind.DISCONNECT_ALL, detail = "${open.size} device(s)")
        background {
            open.forEach { it.close("Disconnected all devices", notifyReason = "user") }
            refresh()
        }
    }

    /** Pauses or resumes a session: while paused every feature is refused, but the connection stays. */
    fun suspendSession(deviceId: String, suspend: Boolean) = background {
        val s = sessions[deviceId]?.takeIf { !it.isClosed && it.state == DeviceStatus.CONNECTED } ?: return@background
        if (s.suspended == suspend) return@background
        s.suspended = suspend
        securityLog.append(
            if (suspend) xo.core.security.EventKind.SESSION_SUSPENDED else xo.core.security.EventKind.SESSION_RESUMED,
            s.peerId, displayName(s.peerId), sessionId = s.sessionId,
        )
        refresh()
        for (f in xo.core.service.Feature.ALL) {
            val allowed = s.link.isAllowed(f)
            s.services().forEach { svc -> runCatching { svc.onPermissionChanged(s.linkFor(svc), f, allowed) } }
        }
    }

    /**
     * Answers an "ask every time" request. [remember]: make the answer the permanent setting;
     * otherwise it applies to this connection only.
     */
    fun answerAccess(deviceId: String, feature: String, allow: Boolean, remember: Boolean = false) {
        if (remember) {
            setAccess(deviceId, feature, if (allow) xo.core.service.Access.ALLOWED else xo.core.service.Access.BLOCKED)
        }
        background {
            val s = sessions[deviceId]?.takeIf { !it.isClosed } ?: return@background
            s.asked -= feature
            if (allow) s.grants += feature else s.denied += feature
            refresh()
            if (!remember) s.services().forEach { svc -> runCatching { svc.onPermissionChanged(s.linkFor(svc), feature, allow) } }
        }
    }

    /** Disconnect without forgetting the device. Auto-reconnect is paused until the user reconnects. */
    fun disconnect(deviceId: String) {
        suppressed.add(deviceId)
        background {
            sessions[deviceId]?.close("Disconnected by you", notifyReason = "user")
            refresh()
        }
    }

    /** Forget a device: remove it from the trusted list and end any session. It must pair again. */
    fun revoke(deviceId: String) {
        val name = displayName(deviceId)
        trust.remove(deviceId)
        revoked += deviceId
        saveRevoked()
        securityLog.append(xo.core.security.EventKind.REVOKED, deviceId, name, detail = "Removed from trusted devices; its access ended")
        suppressed.remove(deviceId)
        lastErrors.remove(deviceId)
        background {
            sessions[deviceId]?.let {
                it.sendControl("revoke")
                it.close("Access revoked")
            }
            emit(NodeEvent.Info("Removed $name from trusted devices"))
            refresh()
        }
    }

    fun setDeviceName(name: String) {
        val n = name.trim().take(64)
        if (n.isEmpty()) return emit(NodeEvent.Error("Device name cannot be empty"))
        settings = settings.copy(deviceName = n)
        saveSettings()
        refreshLocal()
        background { sessions.values.forEach { s -> s.sendControl("info") { put("name", n) } } }
    }

    /**
     * Runs network work off the caller's thread. Public methods are called from UI threads
     * (Android forbids socket I/O there; on desktop it would freeze the window). A single
     * worker keeps user actions in the order they were made.
     */
    private fun background(block: () -> Unit) {
        scope.launch(actionDispatcher) {
            try {
                block()
            } catch (e: Throwable) {
                log("Action failed: $e")
            }
        }
    }

    /** Local nickname for a trusted device (not sent to the device). */
    fun setAlias(deviceId: String, alias: String?) {
        val before = displayName(deviceId)
        trust.update(deviceId) { it.copy(alias = alias?.trim()?.take(64)?.ifEmpty { null }) }
        val after = displayName(deviceId)
        if (after != before) securityLog.append(xo.core.security.EventKind.RENAMED, deviceId, after, detail = "Was \"$before\"")
        refresh()
    }

    /** Grants or withdraws a [xo.core.service.Feature] for a trusted device. Takes effect at once. */
    fun setPermission(deviceId: String, feature: String, allowed: Boolean) =
        setAccess(deviceId, feature, if (allowed) xo.core.service.Access.ALLOWED else xo.core.service.Access.BLOCKED)

    /** Sets a feature to allowed, ask every time, or blocked for a trusted device. Takes effect at once. */
    fun setAccess(deviceId: String, feature: String, access: xo.core.service.Access) {
        val t = trust.get(deviceId) ?: return
        val before = t.accessOf(feature)
        if (before == access) return
        trust.update(deviceId) {
            it.copy(
                access = it.access + (feature to access.name),
                permissions = if (access == xo.core.service.Access.ALLOWED) it.permissions + feature else it.permissions - feature,
                permissionsChangedAt = now(),
            )
        }
        val name = displayName(deviceId)
        securityLog.append(
            xo.core.security.EventKind.PERMISSION_CHANGED, deviceId, name,
            detail = "${xo.core.service.Feature.shortLabel(feature)}: ${before.label} → ${access.label}",
        )
        log("${xo.core.service.Feature.shortLabel(feature)} for $name: ${access.label}")
        // A new choice replaces answers given for this connection (at once, before any new request).
        sessions[deviceId]?.let { s ->
            s.grants -= feature
            s.denied -= feature
            s.asked -= feature
        }
        refresh()
        background {
            val s = sessions[deviceId]?.takeIf { !it.isClosed && it.state == DeviceStatus.CONNECTED } ?: return@background
            val allowed = s.link.isAllowed(feature)
            s.services().forEach { svc -> runCatching { svc.onPermissionChanged(s.linkFor(svc), feature, allowed) } }
        }
    }

    fun setAcceptNewPairings(accept: Boolean) {
        settings = settings.copy(acceptNewPairings = accept)
        saveSettings()
        refreshLocal()
    }

    /** Ask nearby devices to announce themselves now and re-read network interfaces. */
    fun scan() {
        discovery?.probe()
        refreshLocal(force = true)
    }

    // ------------------------------------------------------------------ connections

    /** [replace]: connect even though a session exists (moving a Wi-Fi connection to USB). */
    private fun connect(host: String, port: Int, expectedId: String?, auto: Boolean, replace: Boolean = false) {
        val key = if (replace) "usb:$expectedId" else expectedId ?: "$host:$port"
        if (!replace && expectedId != null && sessions[expectedId]?.isClosed == false) return
        if (connecting.putIfAbsent(key, now()) != null) return
        refresh()
        scope.launch {
            try {
                val sock = Socket()
                try {
                    val target = InetSocketAddress(host, port)
                    // Keep local traffic on the local network even when it has no internet.
                    target.address?.let { addr ->
                        runCatching { config.router?.bind(sock, addr) }
                            .onFailure { log("Could not pin connection to $host to its local network: ${it.message}") }
                    }
                    sock.connect(target, 5_000)
                } catch (e: IOException) {
                    sock.close()
                    throw IOException("Could not reach $host:$port: ${connectFailureReason(e)}")
                }
                val ch = try {
                    SecureChannel.establish(sock, identity, settings.deviceName, os, listenPort, initiator = true, tls = tls)
                } catch (e: Exception) {
                    sock.close()
                    throw e
                }
                if (expectedId != null && ch.peerId != expectedId) {
                    ch.close()
                    throw HandshakeException("The device at $host:$port is not the expected device")
                }
                attach(ch, host, inbound = false)
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                if (expectedId != null && !replace) lastErrors[expectedId] = msg
                if (isLoopback(host)) usbBeacons.values.removeIf { it.port == port }
                if (auto) log("Auto-reconnect to $key failed: $msg") else emit(NodeEvent.Error(msg))
            } finally {
                connecting.remove(key)
                refresh()
            }
        }
    }

    /** A short, human explanation instead of the raw socket exception text. */
    private fun connectFailureReason(e: IOException): String {
        val m = e.message.orEmpty().lowercase()
        return when {
            e is java.net.UnknownHostException -> "unknown address"
            "refused" in m -> "connection refused. Is X Omnicron running there?"
            e is java.net.NoRouteToHostException || "unreachable" in m ->
                "no route to it. Is this device on the same Wi-Fi or hotspot?"
            e is java.net.SocketTimeoutException || "timed out" in m || "timeout" in m ->
                "no answer within 5 s. Is it on the same Wi-Fi or hotspot?"
            else -> e.message ?: e.javaClass.simpleName
        }
    }

    private fun handleInbound(sock: Socket) {
        val remote = sock.inetAddress?.hostAddress ?: "?"
        try {
            val ch = SecureChannel.establish(sock, identity, settings.deviceName, os, listenPort, initiator = false, tls = tls)
            if (ch.peerProbe) {
                // A phone looking through its USB tunnel for who is there: it has what it wanted.
                ch.close()
                return
            }
            attach(ch, remote, inbound = true)
        } catch (e: Throwable) {
            // Throwable, not Exception: whatever goes wrong, the peer must not be left hanging.
            log("Inbound handshake from $remote failed: ${e.message}")
            runCatching { sock.close() }
        }
    }

    /**
     * Takes over a browser connection to the web viewer (an opened WebSocket): runs the browser
     * handshake, then treats it like any device. It pairs with the 6-digit code confirmed here,
     * must know the connection password if one is set, and only reaches services made for
     * browsers (see [PeerService.supportsBrowser]), each still blocked until the user allows it.
     * Blocks the calling thread for the handshake only.
     */
    fun acceptBrowser(pipe: xo.core.web.MessagePipe, security: String) {
        val remote = pipe.remoteAddress?.hostAddress ?: "?"
        if (!running) {
            pipe.close()
            return
        }
        try {
            val ch = xo.core.web.BrowserChannel.establish(pipe, id, settings.deviceName, os, security)
            attach(ch, remote, inbound = true)
        } catch (e: Throwable) {
            log("Browser handshake from $remote failed: ${e.message}")
            pipe.close()
        }
    }

    private fun attach(ch: SessionTransport, host: String, inbound: Boolean) {
        val peerId = ch.peerId
        val session = Session(ch, host, inbound, initiatorId = if (inbound) peerId else id)
        var replaced: Session? = null
        synchronized(sessions) {
            if (!running) {
                // A handshake that finished after stop() began: never leave an orphaned session.
                ch.close()
                return
            }
            val existing = sessions[peerId]
            if (existing != null && !existing.isClosed) {
                // Two sessions to the same device (e.g. both sides connected at once). Both devices
                // apply the same rule so they keep the same one: prefer the session started by the
                // lower device ID; a session older than 5 s is assumed stale and replaced.
                val keepNew = now() - existing.createdAt > 5_000 || session.initiatorId < existing.initiatorId
                if (keepNew) {
                    replaced = existing
                } else {
                    ch.close()
                    return
                }
            }
            sessions[peerId] = session
        }
        // Outside the lock (it does network I/O). The "replaced" bye tells the peer this was a
        // duplicate link, not a lost connection, so it doesn't report a false disconnect.
        replaced?.close("Replaced by a newer connection", notifyReason = "replaced", silent = true)
        if (peerId in revoked && trust.get(peerId) == null) {
            securityLog.append(
                xo.core.security.EventKind.REVOKED_RETURNED, peerId, ch.peerName, ch.peerOs, method = session.method,
                detail = "It must be approved again before it can do anything",
            )
            emit(NodeEvent.SecurityAlert("${ch.peerName}, which you removed from trusted devices, is trying to connect again"))
        }
        // Someone (on either side) deliberately connected, so resume normal auto-reconnect.
        suppressed.remove(peerId)
        firstSeenUnconnected.remove(peerId)
        session.start()
        refresh()
    }

    // ------------------------------------------------------------------ discovery & maintenance

    private fun beaconPayload(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", settings.deviceName)
        put("os", os)
        put("port", listenPort)
    }

    private fun onBeacon(b: Beacon) {
        val isNew = discovered.put(b.id, b) == null
        if (isNew) refresh()
    }

    private fun tick() {
        val now = now()
        discovered.entries.removeIf { now - it.value.seenAt > config.beaconExpiryMs }
        usbBeacons.entries.removeIf { now - it.value.seenAt > config.beaconExpiryMs }
        for (s in sessions.values.toList()) s.tick(now)
        probeTunnels(now)
        if (config.autoReconnect) autoReconnect(now)
        if (now - lastLocalRefresh > 10_000) refreshLocal()
        pruneHistory()
        refresh()
    }

    private fun isLoopback(host: String?) =
        host != null && runCatching { java.net.InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)

    /**
     * USB discovery for phones: adb reverse makes the computer reachable at 127.0.0.1 on the
     * phone. The tunnel carries only TCP, so instead of a broadcast beacon the phone opens a
     * short "probe" handshake that tells it who is at the other end, then closes.
     */
    private fun probeTunnels(now: Long) {
        if (config.tunnelPorts.isEmpty() || now - lastProbe < config.tunnelProbeMs) return
        lastProbe = now
        val live = sessions.values.filter { !it.isClosed && it.isLoopback }
        for (s in live) {
            usbBeacons[s.peerId] = Beacon(s.peerId, s.peerName, s.peerOs, s.host, s.ch.remotePort, now)
        }
        if (live.isNotEmpty() || !running) return
        if (!probing.compareAndSet(false, true)) return
        scope.launch {
            try {
                for (port in config.tunnelPorts) probeTunnel(port)
            } finally {
                probing.set(false)
            }
        }
    }

    private fun probeTunnel(port: Int) {
        val sock = Socket()
        try {
            sock.connect(InetSocketAddress("127.0.0.1", port), 800)
            val ch = SecureChannel.establish(sock, identity, settings.deviceName, os, listenPort, initiator = true, tls = tls, probe = true)
            ch.close()
            val isNew = usbBeacons.put(ch.peerId, Beacon(ch.peerId, ch.peerName, ch.peerOs, "127.0.0.1", port, now())) == null
            if (isNew) {
                log("Found ${ch.peerName} through the USB cable")
                refresh()
            }
        } catch (e: Exception) {
            // Nothing there (cable out, tunnel not set up, or the app not running on the computer).
            runCatching { sock.close() }
            if (usbBeacons.values.removeIf { it.port == port }) refresh()
        }
    }

    private fun autoReconnect(now: Long) {
        for (t in trust.all()) {
            if (t.browser) continue // Browsers connect here; there is nothing to dial.
            val did = t.id
            val usb = usbBeacons[did]
            val open = sessions[did]?.takeIf { !it.isClosed }
            // Connected over Wi-Fi while a USB cable is available: move to the faster, steadier link.
            if (usb != null && open != null && open.state == DeviceStatus.CONNECTED && !open.isLoopback &&
                did !in suppressed && now - (lastUsbUpgrade[did] ?: 0L) > 15_000 && !connecting.containsKey("usb:$did")
            ) {
                lastUsbUpgrade[did] = now
                log("Moving the connection to ${open.peerName} to the USB cable")
                connect(usb.host, usb.port, did, auto = true, replace = true)
            }
            if (open != null || connecting.containsKey(did) || did in suppressed) {
                firstSeenUnconnected.remove(did)
                continue
            }
            val last = lastAutoAttempt[did] ?: 0L
            if (usb != null && now - last > 3_000) {
                lastAutoAttempt[did] = now
                connect(usb.host, usb.port, did, auto = true)
                continue
            }
            val b = discovered[did]
            if (b != null) {
                val firstSeen = firstSeenUnconnected.getOrPut(did) { now }
                // The lower ID reconnects first; the other side steps in if that doesn't happen
                // (e.g. a firewall blocks discovery in one direction).
                val myTurn = id < did || now - firstSeen > 8_000
                if (myTurn && now - last > 10_000) {
                    lastAutoAttempt[did] = now
                    connect(b.host, b.port, did, auto = true)
                }
            } else {
                firstSeenUnconnected.remove(did)
                if (t.lastHost != null && t.lastPort > 0 && now - last > 30_000) {
                    lastAutoAttempt[did] = now
                    connect(t.lastHost, t.lastPort, did, auto = true)
                }
            }
        }
    }

    // ------------------------------------------------------------------ state publishing

    @Synchronized
    fun refresh() {
        val ids = LinkedHashSet<String>()
        trust.all().mapTo(ids) { it.id }
        ids += sessions.keys
        ids += discovered.keys
        ids += usbBeacons.keys
        _devices.value = ids.map { did -> view(did) }
            .sortedWith(compareBy<DeviceView>({ it.status.ordinal }, { it.name.lowercase() }))
    }

    private fun view(did: String): DeviceView {
        val s = sessions[did]?.takeIf { !it.isClosed }
        val t = trust.get(did)
        val usb = usbBeacons[did]
        val b = usb ?: discovered[did]
        val status = when {
            s?.state == DeviceStatus.CONNECTED -> DeviceStatus.CONNECTED
            s?.state == DeviceStatus.PAIRING -> DeviceStatus.PAIRING
            s != null || connecting.containsKey(did) -> DeviceStatus.CONNECTING
            t != null -> DeviceStatus.DISCONNECTED
            else -> DeviceStatus.AVAILABLE
        }
        val reported = s?.peerName ?: b?.name ?: t?.name ?: did
        return DeviceView(
            id = did,
            name = t?.alias ?: reported,
            reportedName = reported,
            alias = t?.alias,
            os = s?.peerOs ?: b?.os ?: t?.os ?: "Unknown",
            status = status,
            trusted = t != null,
            nearby = b != null,
            host = s?.host ?: b?.host ?: t?.lastHost,
            port = s?.peerPort?.takeIf { it > 0 } ?: b?.port ?: t?.lastPort?.takeIf { it > 0 },
            connectionMethod = s?.method,
            security = s?.ch?.security,
            permissions = t?.permissions ?: emptySet(),
            rttMs = if (status == DeviceStatus.CONNECTED) s?.rtt else null,
            quality = if (status == DeviceStatus.CONNECTED) s?.rtt?.let(LinkQuality::fromRtt) else null,
            pairingCode = if (status == DeviceStatus.PAIRING) s?.ch?.pairingCode else null,
            localAccepted = s?.localAccepted ?: false,
            remoteAccepted = s?.remoteAccepted ?: false,
            incoming = s?.inbound ?: false,
            lastSeen = t?.lastSeen?.takeIf { it > 0 },
            pairedAt = t?.pairedAt,
            error = lastErrors[did],
            canConnect = b != null || (t?.lastHost != null && t.lastPort > 0),
            access = if (t != null) xo.core.service.Feature.ALL.associateWith { t.accessOf(it) } else emptyMap(),
            details = t?.details ?: s?.details,
            connectedSince = if (status == DeviceStatus.CONNECTED) s?.connectedAt else null,
            usb = usb != null || s?.isLoopback == true,
            suspended = s?.suspended == true,
            passwordNeeded = status == DeviceStatus.PAIRING && s?.pwChallenge != null && s.pwAccepted != true,
            passwordVerified = s?.pwAccepted == true || s?.peerPwOk == true,
            sessionId = if (status == DeviceStatus.CONNECTED) s?.sessionId else null,
            pendingAccess = s?.asked?.toSet() ?: emptySet(),
            browser = s?.browser ?: t?.browser ?: false,
        )
    }

    private fun buildLocalState(force: Boolean = false) = LocalState(
        id = id,
        name = settings.deviceName,
        os = os,
        listening = server?.isClosed == false,
        port = listenPort,
        listenError = listenError,
        discoveryActive = discovery?.active == true,
        discoveryPort = config.discoveryPort,
        discoveryError = discovery?.error,
        mdnsActive = mdns?.active,
        mdnsError = mdns?.error,
        acceptNewPairings = settings.acceptNewPairings,
        interfaces = Net.interfaces(force),
        shareDetails = settings.shareDetails,
        passwordEnabled = password.enabled,
        passwordSetAt = password.setAt,
        passwordProtectedBy = password.protectedBy,
        lockedUntil = password.lockRemainingMs().takeIf { it > 0 }?.let { now() + it },
        historyDays = settings.historyDays,
        usbProbing = config.tunnelPorts.isNotEmpty(),
    )

    private fun saveRevoked() {
        runCatching { store.writeText(revokedFile, revoked.joinToString("\n")) }
    }

    private fun refreshLocal(force: Boolean = false) {
        lastLocalRefresh = now()
        _local.value = buildLocalState(force)
    }

    private fun displayName(did: String): String {
        val t = trust.get(did)
        return t?.alias ?: sessions[did]?.peerName ?: t?.name ?: discovered[did]?.name ?: did
    }

    private fun emit(e: NodeEvent) {
        log(e.toString())
        _events.tryEmit(e)
    }

    private fun log(msg: String) = logger("[xo ${id.take(4)}] $msg")

    private fun now() = System.currentTimeMillis()

    private fun loadSettings(defaultName: String): NodeSettings = try {
        store.readText(settingsFile)?.let { json.decodeFromString<NodeSettings>(it) } ?: NodeSettings(defaultName.take(64))
    } catch (e: Exception) {
        NodeSettings(defaultName.take(64))
    }

    private fun saveSettings() {
        runCatching { store.writeText(settingsFile, json.encodeToString(settings)) }
            .onFailure { emit(NodeEvent.Error("Could not save settings: ${it.message}")) }
    }

    // ------------------------------------------------------------------ session

    private inner class Session(
        val ch: SessionTransport,
        val host: String,
        val inbound: Boolean,
        val initiatorId: String,
    ) {
        val peerId = ch.peerId
        val createdAt = now()
        val browser = ch.isBrowser
        val method: String = Net.methodFor(ch.localAddress).let { if (browser) "$it · web viewer" else it }
        val peerPort: Int = ch.peerPort
        private val peerKeyB64 = Crypto.b64(ch.peerPublicKey)
        private val closed = AtomicBoolean(false)

        @Volatile var state = DeviceStatus.CONNECTING
        /**
         * Feature messages that arrive while this side is still finishing pairing: the other device
         * becomes connected a moment earlier and announces its features at once. They are handed to
         * the services once this side is connected too, and dropped if it never is.
         */
        private val early = ArrayList<Pair<PeerService, JsonObject>>()
        @Volatile var peerName: String = ch.peerName
        @Volatile var peerOs: String = ch.peerOs
        @Volatile var localTrusted = trust.isTrusted(peerId, peerKeyB64)
        @Volatile var remoteTrusted: Boolean? = null
        @Volatile var localAccepted = false
        @Volatile var remoteAccepted = false
        @Volatile var rtt: Long? = null
        @Volatile var lastRx = now()
        @Volatile var lastPing = 0L
        @Volatile var pairingStarted = 0L

        /** Identifies this session in the connection history. */
        val sessionId: String = Crypto.random(6).joinToString("") { "%02x".format(it) }
        @Volatile var connectedAt: Long? = null
        /** Over the USB cable (adb tunnel). A browser on this computer is not a USB link. */
        val isLoopback: Boolean = !browser && isLoopback(host)

        /** The feature engines this session may reach: a browser only those made for it. */
        fun services(): List<PeerService> = if (browser) services.filter { it.supportsBrowser } else services

        fun accepts(service: PeerService) = !browser || service.supportsBrowser
        /** What the device shared about itself during this session. */
        @Volatile var details: DeviceDetails? = null
        @Volatile var suspended = false
        /** "Ask every time" answers for this session only. */
        val grants: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val denied: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** Requests waiting for the user here. */
        val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val featuresUsed: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** The peer's connection password challenge to us (we must answer it to pair). */
        @Volatile var pwChallenge: xo.core.security.PasswordChallenge? = null
        @Volatile var pwSubmitted = false
        /** The peer accepted our password proof. */
        @Volatile var pwAccepted: Boolean? = null
        /** Our challenge to the peer, when this device has a connection password. */
        @Volatile var pwNonce: ByteArray? = null
        /** The peer proved it knows our password. */
        @Volatile var peerPwOk = false

        val isClosed get() = closed.get()

        private fun accessOf(feature: String): xo.core.service.Access =
            trust.get(peerId)?.accessOf(feature) ?: xo.core.service.Access.BLOCKED

        private fun allowedNow(feature: String): Boolean {
            if (suspended || state != DeviceStatus.CONNECTED) return false
            return when (accessOf(feature)) {
                xo.core.service.Access.ALLOWED -> true
                xo.core.service.Access.ASK -> feature in grants
                xo.core.service.Access.BLOCKED -> false
            }
        }

        private fun requestNow(feature: String): Boolean {
            if (allowedNow(feature)) {
                featuresUsed += feature
                return true
            }
            if (suspended || state != DeviceStatus.CONNECTED) return false
            if (accessOf(feature) == xo.core.service.Access.ASK && feature !in denied && asked.add(feature)) {
                val name = displayName(peerId)
                securityLog.append(xo.core.security.EventKind.ACCESS_REQUESTED, peerId, name, sessionId = sessionId, detail = xo.core.service.Feature.label(feature))
                emit(NodeEvent.AccessRequest(peerId, name, feature))
                refresh()
            }
            return false
        }

        /** What feature engines see. Only handed out while CONNECTED (paired and trusted). */
        val link: PeerLink = object : PeerLink {
            override val peerId: String get() = this@Session.peerId
            override val peerName: String get() = displayName(this@Session.peerId)
            override val isOpen: Boolean get() = !isClosed && state == DeviceStatus.CONNECTED
            override val wired: Boolean get() = isLoopback
            override fun sendControl(type: String, body: JsonObjectBuilder.() -> Unit): Boolean {
                if (!isOpen) return false
                this@Session.sendControl(type, body)
                return !isClosed
            }
            override fun sendData(payload: ByteArray): Boolean = false // Replaced per service below.
            override fun isAllowed(feature: String): Boolean = allowedNow(feature)
            override fun access(feature: String): xo.core.service.Access = accessOf(feature)
            override fun request(feature: String): Boolean = requestNow(feature)
            override fun toString() = "link(${peerId.take(4)}@${createdAt})"
        }

        /** Sends a data frame for a service channel: [MSG_DATA][channel][payload]. */
        fun sendData(channel: Int, payload: ByteArray): Boolean {
            if (isClosed || state != DeviceStatus.CONNECTED) return false
            val frame = ByteArray(2 + payload.size)
            frame[0] = MSG_DATA
            frame[1] = channel.toByte()
            System.arraycopy(payload, 0, frame, 2, payload.size)
            return try {
                ch.send(frame)
                true
            } catch (e: IOException) {
                close("Connection lost (${e.message})", lost = true)
                false
            }
        }

        private val serviceLinks = ConcurrentHashMap<Int, PeerLink>()

        /** A link whose sendData goes to [service]'s channel. Stable per session and service. */
        fun linkFor(service: PeerService): PeerLink = serviceLinks.getOrPut(service.channel) {
            object : PeerLink by link {
                override fun sendData(payload: ByteArray) = this@Session.sendData(service.channel, payload)
                override fun toString() = link.toString()
            }
        }

        fun start() {
            ch.setReadTimeout(config.linkTimeoutMs.toInt() + 5_000)
            thread(name = "xo-session-${peerId.take(4)}", isDaemon = true) { readLoop() }
            sendControl("status") {
                put("trusted", localTrusted)
                put("name", settings.deviceName)
            }
        }

        fun sendControl(type: String, body: JsonObjectBuilder.() -> Unit = {}) {
            if (isClosed) return
            val bytes = buildJsonObject { put("t", type); body() }.toString().toByteArray()
            try {
                ch.send(byteArrayOf(MSG_CONTROL) + bytes)
            } catch (e: IOException) {
                close("Connection lost (${e.message})", lost = true)
            }
        }

        private fun readLoop() {
            try {
                while (!isClosed) {
                    val plain = ch.receive()
                    lastRx = now()
                    if (plain.isEmpty()) continue
                    when (plain[0]) {
                        MSG_CONTROL -> handleControl(Json.parseToJsonElement(plain.copyOfRange(1, plain.size).decodeToString()).jsonObject)
                        MSG_DATA -> {
                            // Data is only ever accepted from a paired, connected device.
                            if (state != DeviceStatus.CONNECTED || plain.size < 2) continue
                            val channel = plain[1].toInt() and 0xFF
                            val service = services().firstOrNull { it.channel == channel } ?: continue
                            // A failing feature must not take the whole connection down.
                            runCatching { service.onData(linkFor(service), plain.copyOfRange(2, plain.size)) }
                                .onFailure { log("Service ${service.controlPrefix} data error: $it") }
                        }
                        else -> Unit // Unknown frame type from a newer version: ignore.
                    }
                }
            } catch (e: Exception) {
                close("Connection lost (${e.message ?: e.javaClass.simpleName})", lost = true)
            }
        }

        private fun handleControl(m: JsonObject) {
            when (m["t"]?.jsonPrimitive?.contentOrNull) {
                "status" -> {
                    m["name"]?.jsonPrimitive?.contentOrNull?.let { peerName = it.take(64) }
                    remoteTrusted = m["trusted"]?.jsonPrimitive?.booleanOrNull ?: false
                    evaluate()
                }
                "pair_accept" -> {
                    remoteAccepted = true
                    evaluate()
                    refresh()
                }
                "pair_reject" -> {
                    if (m["reason"]?.jsonPrimitive?.contentOrNull == "timeout") {
                        emit(NodeEvent.Info("Pairing with $peerName timed out"))
                        close("Pairing timed out: nobody confirmed within ${config.pairingTimeoutMs / 1000} s")
                    } else {
                        emit(NodeEvent.Info("$peerName declined pairing"))
                        close("Pairing declined by $peerName")
                    }
                }
                "reject" -> {
                    emit(NodeEvent.Error("$peerName is not accepting new pairing requests"))
                    close("Pairing not allowed by $peerName")
                }
                "pw_req", "pw_bad" -> {
                    // The other device has a connection password; only meaningful while pairing.
                    if (state == DeviceStatus.CONNECTED) return
                    val salt = m["salt"]?.jsonPrimitive?.contentOrNull
                    val nonce = m["nonce"]?.jsonPrimitive?.contentOrNull
                    val iter = m["iter"]?.jsonPrimitive?.longOrNull?.toInt()
                    if (salt == null || nonce == null || iter == null) return
                    pwChallenge = xo.core.security.PasswordChallenge(Crypto.unb64(salt), iter, Crypto.unb64(nonce))
                    pwSubmitted = false
                    pwAccepted = null
                    val retry = m["t"]?.jsonPrimitive?.contentOrNull == "pw_bad"
                    if (retry) {
                        val left = m["left"]?.jsonPrimitive?.longOrNull
                        emit(NodeEvent.Error("Wrong password for $peerName" + (left?.let { ". $it attempts left before a pause." } ?: "")))
                    }
                    emit(NodeEvent.PasswordRequired(peerId, peerName, retry))
                    refresh()
                }
                "pw_proof" -> onPasswordProof(m["proof"]?.jsonPrimitive?.contentOrNull)
                "pw_ok" -> {
                    pwAccepted = true
                    evaluate()
                    refresh()
                }
                "pw_locked" -> {
                    val secs = (m["ms"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000
                    emit(NodeEvent.Error("$peerName paused pairing after repeated wrong passwords. Try again in ${secs.coerceAtLeast(1)} s."))
                    close("Pairing paused by $peerName after wrong passwords")
                }
                "devinfo" -> {
                    val d = m["d"]?.let { runCatching { Json { ignoreUnknownKeys = true }.decodeFromJsonElement(DeviceDetails.serializer(), it) }.getOrNull() }
                    details = d
                    if (localTrusted) trust.update(peerId) { it.copy(details = d) }
                    refresh()
                }
                "ping" -> sendControl("pong") { put("ts", m["ts"]?.jsonPrimitive?.longOrNull ?: 0L) }
                "pong" -> m["ts"]?.jsonPrimitive?.longOrNull?.let { ts -> rtt = (now() - ts).coerceAtLeast(0) }
                "info" -> {
                    m["name"]?.jsonPrimitive?.contentOrNull?.let { n ->
                        peerName = n.take(64)
                        if (localTrusted) trust.update(peerId) { it.copy(name = peerName) }
                        refresh()
                    }
                }
                "bye" -> {
                    val reason = m["reason"]?.jsonPrimitive?.contentOrNull
                    if (reason == "replaced") {
                        close("Duplicate connection closed by $peerName", silent = true)
                        return
                    }
                    if (reason == "user") {
                        suppressed.add(peerId)
                        emit(NodeEvent.Info("$peerName disconnected"))
                    }
                    close("$peerName ended the connection")
                }
                "revoke" -> {
                    trust.remove(peerId)
                    localTrusted = false
                    emit(NodeEvent.Info("$peerName removed this device from its trusted devices"))
                    close("Access revoked by $peerName")
                }
                else -> {
                    val type = m["t"]?.jsonPrimitive?.contentOrNull ?: return
                    val service = services().firstOrNull { type.startsWith(it.controlPrefix) }
                    when {
                        service == null -> Unit // Unknown message from a newer version: ignore.
                        // Checked and queued under one lock, so none is left behind by becomeConnected.
                        synchronized(early) {
                            if (state == DeviceStatus.CONNECTED) false
                            else if (early.size < MAX_EARLY_MESSAGES) { early += service to m; true }
                            else { log("Ignored \"$type\" from $peerName: not a paired, connected device"); true }
                        } -> Unit
                        else -> runCatching { service.onControl(linkFor(service), type, m) }
                            .onFailure { log("Service ${service.controlPrefix} error on \"$type\": $it") }
                    }
                }
            }
        }

        fun acceptLocally() {
            if (state != DeviceStatus.PAIRING) return
            localAccepted = true
            sendControl("pair_accept")
            evaluate()
            refresh()
        }

        @Synchronized
        private fun evaluate() {
            if (isClosed || state == DeviceStatus.CONNECTED) return
            val rt = remoteTrusted ?: return
            if (localTrusted && rt) {
                becomeConnected()
                return
            }
            if (!localTrusted && !settings.acceptNewPairings) {
                sendControl("reject") { put("reason", "not_accepting") }
                securityLog.append(xo.core.security.EventKind.PAIRING_BLOCKED, peerId, peerName, peerOs, method = method, detail = "New pairings are turned off")
                emit(NodeEvent.Info("Blocked a pairing request from $peerName (new pairings are turned off)"))
                close("New pairings are turned off")
                return
            }
            if (state != DeviceStatus.PAIRING) {
                if (!localTrusted && password.enabled) {
                    val wait = password.lockRemainingMs()
                    if (wait > 0) {
                        sendControl("pw_locked") { put("ms", wait) }
                        securityLog.append(xo.core.security.EventKind.PAIRING_BLOCKED, peerId, peerName, peerOs, method = method, detail = "Pairing is paused after wrong passwords")
                        close("Pairing paused after wrong passwords")
                        return
                    }
                }
                state = DeviceStatus.PAIRING
                pairingStarted = now()
                securityLog.append(
                    xo.core.security.EventKind.PAIRING_REQUEST, peerId, peerName, peerOs, method = method, incoming = inbound,
                    detail = if (inbound) "Asked to pair with this device" else "This device asked to pair",
                )
                if (!localTrusted) sendPasswordChallenge(retry = false)
                emit(NodeEvent.PairingRequest(peerId, peerName, ch.pairingCode))
                refresh()
            }
            // With a connection password here, the other device must have proved it knows it;
            // if the other device has one, it must have accepted our proof.
            val passwordsDone = (!password.enabled || localTrusted || peerPwOk) && (pwChallenge == null || pwAccepted == true)
            if (localAccepted && remoteAccepted && passwordsDone) {
                val prev = trust.get(peerId)
                trust.put(
                    TrustedDevice(
                        id = peerId,
                        publicKey = peerKeyB64,
                        name = peerName,
                        os = peerOs,
                        alias = prev?.alias,
                        pairedAt = now(),
                        browser = browser,
                    ),
                )
                localTrusted = true
                if (revoked.remove(peerId)) saveRevoked()
                securityLog.append(
                    xo.core.security.EventKind.PAIRED, peerId, peerName, peerOs, method = method,
                    detail = "Codes confirmed on both devices" + if (peerPwOk) "; connection password verified" else "",
                )
                becomeConnected()
                emit(NodeEvent.Paired(peerId, peerName))
            }
        }

        private fun sendPasswordChallenge(retry: Boolean, left: Int? = null) {
            val c = password.challenge() ?: return
            pwNonce = c.nonce
            sendControl(if (retry) "pw_bad" else "pw_req") {
                put("salt", Crypto.b64(c.salt))
                put("iter", c.iterations)
                put("nonce", Crypto.b64(c.nonce))
                if (left != null) put("left", left)
            }
        }

        /** The other device answered our password challenge. */
        private fun onPasswordProof(proofB64: String?) {
            val nonce = pwNonce
            if (state != DeviceStatus.PAIRING || nonce == null || proofB64 == null || !password.enabled) return
            pwNonce = null // One answer per challenge.
            val proof = runCatching { Crypto.unb64(proofB64) }.getOrNull() ?: ByteArray(0)
            when (val r = password.check(nonce, ch.binding, proof)) {
                is xo.core.security.ConnectionPassword.Result.Ok -> {
                    peerPwOk = true
                    securityLog.append(xo.core.security.EventKind.PASSWORD_OK, peerId, peerName, peerOs, method = method)
                    sendControl("pw_ok")
                    evaluate()
                    refresh()
                }
                is xo.core.security.ConnectionPassword.Result.Wrong -> {
                    securityLog.append(xo.core.security.EventKind.PASSWORD_FAILED, peerId, peerName, peerOs, method = method, detail = "${r.attemptsLeft} attempts left")
                    emit(NodeEvent.SecurityAlert("$peerName entered a wrong connection password"))
                    sendPasswordChallenge(retry = true, left = r.attemptsLeft)
                }
                is xo.core.security.ConnectionPassword.Result.LockedOut -> {
                    securityLog.append(xo.core.security.EventKind.LOCKED_OUT, peerId, peerName, peerOs, method = method, detail = "Paused for ${r.ms / 1000} s")
                    emit(NodeEvent.SecurityAlert("Pairing paused for ${r.ms / 1000} s after repeated wrong passwords (last try: $peerName)"))
                    refreshLocal()
                    sendControl("pw_locked") { put("ms", r.ms) }
                    close("Too many wrong passwords")
                }
            }
        }

        fun sendDetails() {
            val d = if (settings.shareDetails) runCatching { config.details().copy(appVersion = APP_VERSION) }.getOrNull() else null
            sendControl("devinfo") {
                if (d != null) put("d", Json.encodeToJsonElement(DeviceDetails.serializer(), d))
            }
        }

        private fun becomeConnected() {
            state = DeviceStatus.CONNECTED
            connectedAt = now()
            log("Connected to $peerName ($peerId) at ${ch.remoteAddress?.hostAddress}")
            lastErrors.remove(peerId)
            // A loopback address (USB via adb reverse) only works through a temporary tunnel, and
            // for the device at the other end it would point back at itself: never remember it.
            val loopback = runCatching { java.net.InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
            trust.update(peerId) {
                it.copy(
                    name = peerName,
                    os = peerOs,
                    lastSeen = now(),
                    lastHost = if (loopback) it.lastHost else host,
                    lastPort = if (loopback) it.lastPort else if (peerPort > 0) peerPort else it.lastPort,
                )
            }
            val t = trust.get(peerId)
            securityLog.append(
                xo.core.security.EventKind.SESSION_START, peerId, displayName(peerId), peerOs,
                model = t?.details?.model, method = method, sessionId = sessionId, trusted = localTrusted, incoming = inbound,
                permissions = xo.core.service.Feature.ALL.filter { t?.accessOf(it) == xo.core.service.Access.ALLOWED },
                detail = ch.security,
            )
            refresh()
            sendDetails()
            for (s in services()) {
                runCatching { s.onConnected(linkFor(s)) }.onFailure { log("Service ${s.controlPrefix} failed on connect: $it") }
            }
            val waiting = synchronized(early) { early.toList().also { early.clear() } }
            for ((service, m) in waiting) {
                val type = m["t"]?.jsonPrimitive?.contentOrNull ?: continue
                runCatching { service.onControl(linkFor(service), type, m) }
                    .onFailure { log("Service ${service.controlPrefix} error on \"$type\": $it") }
            }
        }

        fun tick(now: Long) {
            if (isClosed) return
            if (now - lastRx > config.linkTimeoutMs) {
                close("Connection timed out", lost = true)
                return
            }
            if (state == DeviceStatus.PAIRING && now - pairingStarted > config.pairingTimeoutMs) {
                sendControl("pair_reject") { put("reason", "timeout") }
                emit(NodeEvent.Info("Pairing with $peerName timed out"))
                close("Pairing timed out: nobody confirmed within ${config.pairingTimeoutMs / 1000} s")
                return
            }
            if (now - lastPing >= config.pingIntervalMs) {
                lastPing = now
                sendControl("ping") { put("ts", now) }
            }
        }

        /**
         * @param notifyReason if set, a "bye" with this reason is sent first.
         * @param lost the link failed (vs. an orderly close).
         * @param silent don't publish events (used when replacing a duplicate session).
         */
        fun close(reason: String, notifyReason: String? = null, lost: Boolean = false, silent: Boolean = false) {
            if (!closed.compareAndSet(false, true)) return
            val wasConnected = state == DeviceStatus.CONNECTED
            if (notifyReason != null) {
                runCatching {
                    ch.send(byteArrayOf(MSG_CONTROL) + buildJsonObject { put("t", "bye"); put("reason", notifyReason) }.toString().toByteArray())
                }
            }
            ch.close()
            sessions.remove(peerId, this)
            if (wasConnected) {
                trust.update(peerId) { it.copy(lastSeen = now()) }
                val t = trust.get(peerId)
                securityLog.append(
                    xo.core.security.EventKind.SESSION_END, peerId, displayName(peerId), peerOs,
                    model = (t?.details ?: details)?.model, method = method, sessionId = sessionId, trusted = t != null, incoming = inbound,
                    permissions = xo.core.service.Feature.ALL.filter { t?.accessOf(it) == xo.core.service.Access.ALLOWED },
                    features = featuresUsed.toList(), detail = reason,
                )
            }
            if (isLoopback && lost) usbBeacons.remove(peerId)
            log("Session with $peerName closed: $reason")
            if (!silent && wasConnected && lost && running) {
                emit(NodeEvent.Info("Lost connection to $peerName. It will reconnect automatically when reachable."))
            }
            if (!silent && !wasConnected && state == DeviceStatus.PAIRING) lastErrors[peerId] = reason
            if (wasConnected) {
                for (s in services()) {
                    runCatching { s.onDisconnected(linkFor(s)) }.onFailure { log("Service ${s.controlPrefix} failed on disconnect: $it") }
                }
            }
            refresh()
        }
    }

    companion object {
        /** Feature messages held per connection while pairing finishes; more are ignored. */
        private const val MAX_EARLY_MESSAGES = 64
        const val MSG_CONTROL: Byte = 1
        const val MSG_DATA: Byte = 2
    }
}
