package xo.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import xo.core.net.LocalRouter
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket

/**
 * Keeps X Omnicron traffic on the local network that can reach the other device.
 *
 * When Wi-Fi (or Ethernet/USB) has no internet, Android leaves mobile data as the default
 * network and would send our packets there. This finds the non-cellular network whose subnet
 * contains the target and binds the socket to it. Devices on this phone's own hotspot are not
 * an Android "Network"; the system already routes to them directly, so nothing is bound.
 */
class AndroidLocalRouter(context: Context, private val log: (String) -> Unit) : LocalRouter {
    private val cm = context.getSystemService(ConnectivityManager::class.java)

    override fun bind(socket: Socket, target: InetAddress): Boolean {
        val n = networkFor(target)
        if (n == null) {
            log("Connection to ${target.hostAddress}: no matching local network, using system routing")
            return false
        }
        n.bindSocket(socket)
        val default = cm.activeNetwork
        log("Connection to ${target.hostAddress} pinned to local network $n (system default: $default)")
        return true
    }

    override fun bind(socket: DatagramSocket, target: InetAddress): Boolean {
        val n = networkFor(target) ?: return false
        n.bindSocket(socket)
        return true
    }

    private fun networkFor(target: InetAddress): Network? {
        if (target.isLoopbackAddress || target.isAnyLocalAddress) return null
        @Suppress("DEPRECATION") // Still supported; a callback-tracked list would add state for no gain.
        val networks = cm.allNetworks
        for (n in networks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) continue
            val lp = cm.getLinkProperties(n) ?: continue
            if (lp.linkAddresses.any { inSubnet(it.address, it.prefixLength, target) }) return n
        }
        return null
    }

    private fun inSubnet(local: InetAddress, prefix: Int, target: InetAddress): Boolean {
        val a = local.address
        val b = target.address
        if (a.size != b.size || prefix <= 0) return false
        var bits = prefix
        for (i in a.indices) {
            if (bits <= 0) return true
            val mask = if (bits >= 8) 0xFF else (0xFF shl (8 - bits)) and 0xFF
            if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
            bits -= 8
        }
        return true
    }
}
