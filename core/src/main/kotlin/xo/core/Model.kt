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
    /**
     * Ports on this device's loopback address that may lead to another device through a USB
     * tunnel (adb reverse). They are probed for a device every [tunnelProbeMs].
     */
    val tunnelPorts: List<Int> = emptyList(),
    val tunnelProbeMs: Long = 2_000,
    /** Facts about this device that it may share with trusted devices. */
    val details: () -> DeviceDetails = { DeviceDetails() },
    /** Platform key store used for stored secrets (the connection password verifier). */
    val protector: xo.core.security.DataProtector? = null,
)

/** USB tunnel port on the phone (adb reverse tcp:47822 tcp:47821). */
const val DEFAULT_USB_TUNNEL_PORT = 47822
const val APP_VERSION = "0.2.0"

/**
 * What a device tells its trusted devices about itself. Every field comes from a platform API;
 * fields a platform can't read stay null. Nothing here is sent unless the user allows it.
 */
@Serializable
data class DeviceDetails(
    val model: String? = null,
    val manufacturer: String? = null,
    val osVersion: String? = null,
    val appVersion: String? = null,
    val arch: String? = null,
    val cpuCores: Int? = null,
    val memoryMb: Long? = null,
    val screen: String? = null,
    val refreshHz: Int? = null,
    /** What it can do, e.g. "Share screen", "Be controlled", "View screens". */
    val capabilities: List<String> = emptyList(),
)

@Serializable
data class NodeSettings(
    val deviceName: String,
    val acceptNewPairings: Boolean = true,
    /** Tell trusted devices this device's model, screen and similar details. */
    val shareDetails: Boolean = true,
    /** Days of connection history to keep (0: keep everything). */
    val historyDays: Int = 365,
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
    val access: Map<String, xo.core.service.Access> = emptyMap(),
    val details: DeviceDetails? = null,
    /** When the current session started (connected devices). */
    val connectedSince: Long? = null,
    /** This device can be reached through a USB cable right now. */
    val usb: Boolean = false,
    /** The session is paused: features are refused until it is resumed. */
    val suspended: Boolean = false,
    /** Pairing waits for the user here to type the other device's connection password. */
    val passwordNeeded: Boolean = false,
    /** The other device has verified our password proof / we verified theirs. */
    val passwordVerified: Boolean = false,
    /** Identifies the current session in the connection history. */
    val sessionId: String? = null,
    /** Features asked for right now, waiting for the user here. */
    val pendingAccess: Set<String> = emptySet(),
    /** A web browser using the web viewer (e.g. an iPad), not an X Omnicron app. */
    val browser: Boolean = false,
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
    val shareDetails: Boolean = true,
    val passwordEnabled: Boolean = false,
    val passwordSetAt: Long? = null,
    val passwordProtectedBy: String? = null,
    /** Pairing is locked after repeated wrong passwords until this time. */
    val lockedUntil: Long? = null,
    val historyDays: Int = 365,
    /** USB tunnel ports this device probes (phones). */
    val usbProbing: Boolean = false,
)

sealed class NodeEvent {
    data class Info(val message: String) : NodeEvent()
    data class Error(val message: String) : NodeEvent()
    data class PairingRequest(val deviceId: String, val name: String, val code: String) : NodeEvent()
    data class Paired(val deviceId: String, val name: String) : NodeEvent()
    /** The other device has a connection password: ask the user here for it. */
    data class PasswordRequired(val deviceId: String, val name: String, val retry: Boolean) : NodeEvent()
    /** A trusted device wants to use a feature set to "ask every time". */
    data class AccessRequest(val deviceId: String, val name: String, val feature: String) : NodeEvent()
    /** Something the user should know about (failed passwords, a removed device returning...). */
    data class SecurityAlert(val message: String) : NodeEvent()
}
