package xo.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import xo.core.discovery.MDNS_SERVICE_TYPE
import xo.core.discovery.MdnsPlatform
import xo.core.discovery.MdnsService
import java.net.Inet4Address
import java.util.ArrayDeque

/** mDNS / DNS-SD through Android's own Network Service Discovery (no extra permission). */
@Suppress("DEPRECATION") // resolveService/host: the replacements need API 34; these still work there.
class NsdPlatform(context: Context, private val log: (String) -> Unit) : MdnsPlatform {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var listener: MdnsPlatform.Listener? = null

    // Before Android 14 only one resolve may run at a time, so they are queued.
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override fun start(self: MdnsService, listener: MdnsPlatform.Listener): Boolean {
        nsd ?: return false
        this.listener = listener
        register(self)
        val d = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = log("mDNS: browsing for $serviceType")
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = listener.error("browsing failed (code $errorCode)")
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) = enqueue(info)
            override fun onServiceLost(info: NsdServiceInfo) = listener.lost(info.serviceName)
        }
        discovery = d
        nsd.discoverServices(MDNS_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, d)
        return true
    }

    override fun update(self: MdnsService) {
        registration?.let { runCatching { nsd?.unregisterService(it) } }
        register(self)
    }

    override fun stop() {
        registration?.let { runCatching { nsd?.unregisterService(it) } }
        discovery?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        synchronized(queue) { queue.clear() }
    }

    private fun register(self: MdnsService) {
        val info = NsdServiceInfo().apply {
            serviceName = "XO-${self.id}"
            serviceType = MDNS_SERVICE_TYPE
            port = self.port
            setAttribute("id", self.id)
            setAttribute("name", self.name.take(60))
            setAttribute("os", self.os.take(60))
        }
        val r = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = log("mDNS: advertising as ${info.serviceName}")
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = listener?.error("advertising failed (code $errorCode)") ?: Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        registration = r
        nsd?.registerService(info, NsdManager.PROTOCOL_DNS_SD, r)
    }

    private fun enqueue(info: NsdServiceInfo) {
        synchronized(queue) {
            queue.add(info)
            if (resolving) return
            resolving = true
        }
        next()
    }

    private fun next() {
        val info = synchronized(queue) {
            queue.poll() ?: run { resolving = false; return }
        }
        nsd?.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = next()
            override fun onServiceResolved(info: NsdServiceInfo) {
                val attrs = info.attributes
                fun attr(k: String) = attrs[k]?.let { String(it, Charsets.UTF_8) }
                val id = attr("id")
                val host = (info.host as? Inet4Address)?.hostAddress ?: info.host?.hostAddress
                if (id != null && host != null) {
                    listener?.found(info.serviceName, MdnsService(id, attr("name") ?: info.serviceName, attr("os") ?: "Unknown", host, info.port))
                }
                next()
            }
        }) ?: synchronized(queue) { resolving = false }
    }
}
