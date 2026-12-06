package xo.core.net

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket

/**
 * Platform hook that pins a socket to the local network able to reach [target].
 *
 * Android sends app traffic over the *default* network. When a Wi-Fi network or hotspot has no
 * internet, Android keeps mobile data as the default, so a plain socket to a device on that
 * Wi-Fi would go out over mobile data and never arrive. A router binds the socket to the Wi-Fi
 * network instead. Desktop platforms route by subnet and need no router.
 */
interface LocalRouter {
    /** Binds an unconnected socket to the network that reaches [target]. False if none applies. */
    fun bind(socket: Socket, target: InetAddress): Boolean

    /** Binds an unconnected UDP socket to the network that reaches [target]. False if none applies. */
    fun bind(socket: DatagramSocket, target: InetAddress): Boolean
}
