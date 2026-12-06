package xo.core.net

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

data class LocalInterface(
    val name: String,
    val displayName: String,
    val addresses: List<String>,
    val kind: String,
)

/** Inspection of the local network interfaces. Never contacts any remote host. */
object Net {
    private const val CACHE_MS = 10_000L
    @Volatile private var cachedAt = 0L
    @Volatile private var cachedInterfaces: List<LocalInterface> = emptyList()
    @Volatile private var cachedBroadcasts: List<InetAddress> = emptyList()

    fun interfaces(forceRefresh: Boolean = false): List<LocalInterface> {
        refreshIfStale(forceRefresh)
        return cachedInterfaces
    }

    fun broadcastAddresses(): List<InetAddress> {
        refreshIfStale(false)
        return cachedBroadcasts
    }

    @Synchronized
    private fun refreshIfStale(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - cachedAt < CACHE_MS && cachedAt != 0L) return
        val ifaces = mutableListOf<LocalInterface>()
        val broadcasts = mutableListOf<InetAddress>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!ni.isUp || ni.isLoopback || isCellular(ni.name)) continue
                val v4 = ni.interfaceAddresses.filter { it.address is Inet4Address }
                if (v4.isEmpty()) continue
                val addrs = v4.map { it.address.hostAddress }
                ifaces += LocalInterface(ni.name, ni.displayName ?: ni.name, addrs, classify(ni.name, ni.displayName ?: "", addrs.first()))
                v4.mapNotNullTo(broadcasts) { it.broadcast }
            }
        } catch (_: Exception) {
        }
        cachedInterfaces = ifaces
        cachedBroadcasts = broadcasts.distinct()
        cachedAt = now
    }

    /** Describes how a connection bound to [local] reaches the network. */
    fun methodFor(local: InetAddress?): String {
        if (local == null) return "Unknown"
        if (local.isLoopbackAddress) return "Loopback (USB via ADB, or same computer)"
        val ni = try {
            NetworkInterface.getByInetAddress(local)
        } catch (_: Exception) {
            null
        }
        return classify(ni?.name ?: "", ni?.displayName ?: "", local.hostAddress ?: "")
    }

    /**
     * Mobile-data interfaces (Qualcomm rmnet, MediaTek ccmni, 464XLAT clat/v4-) can never reach
     * a nearby device, so they are not offered as local networks.
     */
    fun isCellular(name: String): Boolean {
        val n = name.lowercase()
        return listOf("rmnet", "ccmni", "v4-", "clat", "pdp", "dummy", "ccinet", "seth_lte").any { n.startsWith(it) }
    }

    fun classify(name: String, displayName: String, ip: String): String {
        val n = name.lowercase()
        val d = displayName.lowercase()
        return when {
            // 192.168.137.1 is always the Windows Mobile Hotspot host; clients get other addresses on that subnet.
            n.startsWith("ap") || n.startsWith("swlan") || n.contains("softap") || ip == "192.168.137.1" ->
                "Mobile hotspot (hosted by this device)"
            n.startsWith("p2p") || d.contains("wi-fi direct") -> "Wi-Fi Direct"
            n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm") || d.contains("remote ndis") || d.contains("usb") ->
                "USB tethering"
            n.startsWith("wlan") || d.contains("wi-fi") || d.contains("wireless") || d.contains("wifi") || d.contains("802.11") ->
                "Wi-Fi"
            n.startsWith("eth") || d.contains("ethernet") || d.contains("gbe") || d.contains("gigabit") -> "Ethernet"
            else -> "Local network"
        }
    }
}
