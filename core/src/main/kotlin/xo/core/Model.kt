package xo.core

import kotlinx.serialization.Serializable
import xo.core.net.LocalInterface

const val DEFAULT_TCP_PORT = 47821
const val DEFAULT_DISCOVERY_PORT = 47820

data class NodeConfig(
    val tcpPort: Int = DEFAULT_TCP_PORT,
    val discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
    val beaconPorts: List<Int> = listOf(DEFAULT_DISCOVERY_PORT),
    /** Unicast beacon targets in addition to broadcast (e.g. 127.0.0.1 for ADB/USB tunnels). */
    val extraBeaconHosts: List<String> = emptyList(),
    val useBroadcast: Boolean = true,
    val beaconIntervalMs: Long = 2_000,
    val tickMs: Long = 1_000,
    val autoReconnect: Boolean = true,
    val pairingTimeoutMs: Long = 120_000,
    val beaconExpiryMs: Long = 8_000,
    val pingIntervalMs: Long = 3_000,
    val linkTimeoutMs: Long = 15_000,
    /** Platform hook that keeps local traffic on the local network (see [xo.core.net.LocalRouter]). */
    val router: xo.core.net.LocalRouter? = null,
    /** Platform mDNS / DNS-SD discovery, used alongside UDP beacons. Null where unavailable. */
    val mdns: xo.core.discovery.MdnsPlatform? = null,
)

@Serializable
data class NodeSettings(
    val deviceName: String,
    val acceptNewPairings: Boolean = true,
)

enum class DeviceStatus { PAIRING, CONNECTED, CONNECTING, DISCONNECTED, AVAILABLE }

enum class LinkQuality(val label: String) {
    EXCELLENT("Excellent"), GOOD("Good"), FAIR("Fair"), POOR("Poor");

    companion object {
        fun fromRtt(ms: Long): LinkQuality = when {
            ms < 20 -> EXCELLENT
            ms < 80 -> GOOD
            ms < 200 -> FAIR
            else -> POOR
        }
    }
}

/** A snapshot of one device as the UI should display it. Every field reflects real state. */
data class DeviceView(
    val id: String,
    /** Alias if the user set one, otherwise the name the device reports. */
    val name: String,
    val reportedName: String,
    val alias: String?,
    val os: String,
    val status: DeviceStatus,
    val trusted: Boolean,
    /** Currently announcing itself on the local network. */
    val nearby: Boolean,
    val host: String?,
    val port: Int?,
    val connectionMethod: String?,
    /** Transport security of the live connection, e.g. "TLS 1.3 · TLS_AES_256_GCM_SHA384". */
    val security: String? = null,
    /** Features the user here allowed this device to use (see [xo.core.service.Feature]). */
    val permissions: Set<String> = emptySet(),
    val rttMs: Long?,
    val quality: LinkQuality?,
    val pairingCode: String?,
    val localAccepted: Boolean,
    val remoteAccepted: Boolean,
    val incoming: Boolean,
    val lastSeen: Long?,
    val pairedAt: Long?,
    val error: String?,
    /** We know an address we can try (nearby, or last known address of a trusted device). */
    val canConnect: Boolean,
)

data class LocalState(
    val id: String,
    val name: String,
    val os: String,
    val listening: Boolean,
    val port: Int,
    val listenError: String?,
    val discoveryActive: Boolean,
    val discoveryPort: Int,
    val discoveryError: String?,
    /** mDNS / DNS-SD (null: not available on this platform). */
    val mdnsActive: Boolean? = null,
    val mdnsError: String? = null,
    val acceptNewPairings: Boolean,
    val interfaces: List<LocalInterface>,
)

sealed class NodeEvent {
    data class Info(val message: String) : NodeEvent()
    data class Error(val message: String) : NodeEvent()
    data class PairingRequest(val deviceId: String, val name: String, val code: String) : NodeEvent()
    data class Paired(val deviceId: String, val name: String) : NodeEvent()
}
