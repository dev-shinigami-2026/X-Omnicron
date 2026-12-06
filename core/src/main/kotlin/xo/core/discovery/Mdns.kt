package xo.core.discovery

import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** The DNS-SD service type every X Omnicron device advertises (PRD: mDNS / NSD discovery). */
const val MDNS_SERVICE_TYPE = "_xomnicron._tcp"

/** What a device advertises over mDNS. Like UDP beacons, this is unauthenticated: identity is proven in the handshake. */
data class MdnsService(val id: String, val name: String, val os: String, val host: String?, val port: Int)

/**
 * Platform mDNS / DNS-SD (JmDNS on the desktop, NsdManager on Android). Local multicast only:
 * nothing leaves the local network.
 */
interface MdnsPlatform {
    interface Listener {
        /** A device was resolved (may repeat; addresses can change). [key] identifies the advertisement. */
        fun found(key: String, service: MdnsService)
        fun lost(key: String)
        fun error(message: String)
    }

    /** Advertises [self] and starts browsing for others. Returns false if mDNS can't run here. */
    fun start(self: MdnsService, listener: Listener): Boolean

    /** Re-advertises after a name change. */
    fun update(self: MdnsService)

    fun stop()
}

/**
 * Runs an [MdnsPlatform] next to UDP discovery and feeds the node the same [Beacon]s.
 * mDNS only reports changes, so devices it currently sees are re-announced every
 * [intervalMs] to keep them from expiring like a silent UDP device would.
 */
class MdnsDiscovery(
    private val platform: MdnsPlatform,
    private val selfInfo: () -> MdnsService,
    private val onBeacon: (Beacon) -> Unit,
    private val log: (String) -> Unit,
    private val intervalMs: Long = 2_000,
) {
    @Volatile var active = false
        private set
    @Volatile var error: String? = null
        private set

    private val present = ConcurrentHashMap<String, MdnsService>()
    private val announced = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var running = false

    fun start() {
        val self = selfInfo()
        running = true
        val ok = runCatching {
            platform.start(self, object : MdnsPlatform.Listener {
                override fun found(key: String, service: MdnsService) {
                    if (service.id == self.id || service.host == null || service.port <= 0) return
                    present[key] = service
                    if (announced.add(service.id)) log("mDNS: found ${service.name} (${service.id}) at ${service.host}:${service.port}")
                    emit(service)
                }

                override fun lost(key: String) {
                    present.remove(key)?.let { s ->
                        announced.remove(s.id)
                        log("mDNS: ${s.name} is no longer advertised")
                    }
                }

                override fun error(message: String) {
                    error = message
                    log("mDNS: $message")
                }
            })
        }.getOrElse { e ->
            error = "mDNS unavailable: ${e.message}"
            log(error!!)
            false
        }
        active = ok
        if (!ok) return
        thread(name = "xo-mdns-refresh", isDaemon = true) {
            var advertised = self
            while (running) {
                try {
                    Thread.sleep(intervalMs)
                } catch (_: InterruptedException) {
                    break
                }
                present.values.forEach(::emit)
                val now = selfInfo()
                if (now != advertised && running) {
                    advertised = now
                    runCatching { platform.update(now) }.onFailure { log("mDNS: could not update the advertisement: ${it.message}") }
                }
            }
        }
    }

    fun stop() {
        running = false
        active = false
        runCatching { platform.stop() }
        present.clear()
        announced.clear()
    }

    private fun emit(s: MdnsService) {
        onBeacon(Beacon(id = s.id, name = s.name.take(64), os = s.os.take(64), host = s.host ?: return, port = s.port, seenAt = System.currentTimeMillis()))
    }
}
