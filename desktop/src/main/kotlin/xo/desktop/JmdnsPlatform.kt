package xo.desktop

import xo.core.discovery.MDNS_SERVICE_TYPE
import xo.core.discovery.MdnsPlatform
import xo.core.discovery.MdnsService
import xo.core.net.Net
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import kotlin.concurrent.thread

/**
 * mDNS / DNS-SD on the desktop via JmDNS. One responder per local IPv4 interface, so the
 * device is found on Wi-Fi, Ethernet and a hotspot hosted by this computer at the same time.
 */
class JmdnsPlatform(private val log: (String) -> Unit) : MdnsPlatform {
    private val type = "$MDNS_SERVICE_TYPE.local."
    private val responders = mutableListOf<JmDNS>()
    @Volatile private var self: MdnsService? = null

    override fun start(self: MdnsService, listener: MdnsPlatform.Listener): Boolean {
        this.self = self
        val addresses = Net.interfaces(forceRefresh = true).flatMap { it.addresses }.distinct()
        if (addresses.isEmpty()) {
            listener.error("no local network yet")
        }
        // Creating a responder blocks for a moment per interface; don't hold up startup.
        thread(name = "xo-mdns-start", isDaemon = true) {
            for (a in addresses) {
                try {
                    val j = JmDNS.create(InetAddress.getByName(a), "xo-${self.id.replace("-", "").lowercase()}")
                    j.addServiceListener(type, object : ServiceListener {
                        override fun serviceAdded(e: ServiceEvent) = j.requestServiceInfo(e.type, e.name, 2_000)
                        override fun serviceRemoved(e: ServiceEvent) = listener.lost("$a/${e.name}")
                        override fun serviceResolved(e: ServiceEvent) {
                            val info = e.info
                            val id = info.getPropertyString("id") ?: return
                            val host = info.inet4Addresses.firstOrNull()?.hostAddress ?: return
                            listener.found(
                                "$a/${e.name}",
                                MdnsService(id, info.getPropertyString("name") ?: e.name, info.getPropertyString("os") ?: "Unknown", host, info.port),
                            )
                        }
                    })
                    j.registerService(serviceInfo(self))
                    synchronized(responders) { responders += j }
                    log("mDNS: advertising on $a")
                } catch (e: Exception) {
                    listener.error("could not start on $a: ${e.message}")
                }
            }
        }
        return true
    }

    override fun update(self: MdnsService) {
        this.self = self
        val list = synchronized(responders) { responders.toList() }
        for (j in list) {
            runCatching {
                j.unregisterAllServices()
                j.registerService(serviceInfo(self))
            }
        }
    }

    override fun stop() {
        val list = synchronized(responders) { responders.toList().also { responders.clear() } }
        // Unregistering sends goodbye packets and takes a little while.
        thread(name = "xo-mdns-stop", isDaemon = true) {
            list.forEach { runCatching { it.unregisterAllServices(); it.close() } }
        }
    }

    private fun serviceInfo(s: MdnsService): ServiceInfo =
        ServiceInfo.create(type, "XO-${s.id}", s.port, 0, 0, mapOf("id" to s.id, "name" to s.name, "os" to s.os))
}
