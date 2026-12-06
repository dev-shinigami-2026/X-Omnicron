package xo.core.discovery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import xo.core.net.LocalRouter
import xo.core.net.Net
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketAddress
import kotlin.concurrent.thread

/**
 * A device announcement seen on the local network. Beacons are NOT authenticated:
 * they only tell us where a device claims to be. Identity is proven during the
 * SecureChannel handshake.
 */
data class Beacon(
    val id: String,
    val name: String,
    val os: String,
    val host: String,
    val port: Int,
    val seenAt: Long,
)

/**
 * Local-network discovery over UDP broadcast. Works on any shared LAN, Wi-Fi network,
 * or phone/PC hotspot with no internet access and no infrastructure server.
 */
class Discovery(
    private val listenPort: Int,
    private val targetPorts: List<Int>,
    private val extraHosts: List<String>,
    private val useBroadcast: Boolean,
    private val intervalMs: Long,
    private val selfId: String,
    private val payload: () -> JsonObject,
    private val onBeacon: (Beacon) -> Unit,
    private val log: (String) -> Unit,
    private val router: LocalRouter? = null,
) {
    @Volatile var error: String? = null
        private set
    @Volatile var active: Boolean = false
        private set

    @Volatile private var running = false
    private var socket: DatagramSocket? = null

    fun start() {
        running = true
        socket = try {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(listenPort))
            }
        } catch (e: Exception) {
            error = "Discovery port $listenPort is unavailable (${e.message}). This device can still find others and be connected to manually."
            log(error!!)
            try {
                DatagramSocket().apply { broadcast = true }
            } catch (e2: Exception) {
                error = "Discovery is unavailable: ${e2.message}"
                null
            }
        }
        val s = socket ?: return
        active = true
        thread(name = "xo-discovery-rx", isDaemon = true) { receiveLoop(s) }
        thread(name = "xo-discovery-tx", isDaemon = true) {
            while (running) {
                sendAll("beacon")
                try {
                    Thread.sleep(intervalMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    /** Ask nearby devices to answer immediately (used by the Scan action). */
    fun probe() {
        thread(name = "xo-discovery-probe", isDaemon = true) { sendAll("probe") }
    }

    fun stop() {
        running = false
        active = false
        socket?.close()
    }

    private fun message(type: String): ByteArray =
        JsonObject(payload() + ("xo" to JsonPrimitive(type))).toString().toByteArray()

    private fun targets(): List<SocketAddress> {
        val hosts = LinkedHashSet<InetAddress>()
        if (useBroadcast) {
            hosts += InetAddress.getByName("255.255.255.255")
            hosts += Net.broadcastAddresses()
        }
        for (h in extraHosts) runCatching { hosts += InetAddress.getByName(h) }
        return hosts.flatMap { h -> targetPorts.map { p -> InetSocketAddress(h, p) } }
    }

    private fun sendAll(type: String) {
        val s = socket ?: return
        val data = message(type)
        for (t in targets()) {
            try {
                send(s, DatagramPacket(data, data.size, t))
            } catch (_: Exception) {
                // An interface may have gone away; try the others.
            }
        }
    }

    /**
     * Sends from the shared socket, unless the platform router says the target lives on a
     * specific local network (e.g. Wi-Fi with no internet on Android): then a short-lived
     * socket pinned to that network is used, so the packet isn't routed over mobile data.
     * Receivers only read the payload, so the different source port doesn't matter.
     */
    private fun send(shared: DatagramSocket, packet: DatagramPacket) {
        val addr = packet.address
        val r = router
        if (r != null && addr != null) {
            val pinned = DatagramSocket().apply { broadcast = true }
            try {
                if (runCatching { r.bind(pinned, addr) }.getOrDefault(false)) {
                    pinned.send(packet)
                    return
                }
            } finally {
                pinned.close()
            }
        }
        shared.send(packet)
    }

    private fun receiveLoop(s: DatagramSocket) {
        val buf = ByteArray(2048)
        while (running) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                s.receive(packet)
            } catch (e: Exception) {
                if (running) log("Discovery receive failed: ${e.message}")
                break
            }
            try {
                val o = Json.parseToJsonElement(String(packet.data, 0, packet.length)).jsonObject
                val type = o["xo"]?.jsonPrimitive?.contentOrNull ?: continue
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: continue
                if (id == selfId) continue
                val port = o["port"]?.jsonPrimitive?.intOrNull ?: continue
                if (type == "probe") {
                    val reply = message("beacon")
                    runCatching { send(s, DatagramPacket(reply, reply.size, packet.socketAddress)) }
                }
                if (type == "beacon" || type == "probe") {
                    onBeacon(
                        Beacon(
                            id = id,
                            name = (o["name"]?.jsonPrimitive?.contentOrNull ?: "Unnamed device").take(64),
                            os = (o["os"]?.jsonPrimitive?.contentOrNull ?: "Unknown").take(64),
                            host = packet.address.hostAddress,
                            port = port,
                            seenAt = System.currentTimeMillis(),
                        ),
                    )
                }
            } catch (_: Exception) {
                // Not ours / malformed; ignore.
            }
        }
    }
}
