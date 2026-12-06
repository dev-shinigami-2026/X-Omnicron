package xo.core

import xo.core.identity.FileIdentity
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Runs real nodes on real loopback sockets: UDP discovery, TCP + handshake, pairing,
 * persistence, reconnect and revoke. No mocks.
 */
class NodeIntegrationTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private fun freeUdpPort(): Int = DatagramSocket(0).use { it.localPort }

    private fun newDir(): File = Files.createTempDirectory("xo-test").toFile().also { dirs += it }

    private fun node(
        dir: File, name: String, discoveryPort: Int, peers: List<Int>, accept: Boolean = true,
        pairingTimeoutMs: Long = 120_000,
        router: xo.core.net.LocalRouter? = null,
    ): OmnicronNode {
        val n = OmnicronNode(
            identity = FileIdentity(dir),
            storageDir = dir,
            defaultName = name,
            os = "TestOS",
            config = NodeConfig(
                tcpPort = 0,
                discoveryPort = discoveryPort,
                beaconPorts = peers,
                extraBeaconHosts = listOf("127.0.0.1"),
                useBroadcast = false,
                beaconIntervalMs = 250,
                tickMs = 200,
                beaconExpiryMs = 3_000,
                pingIntervalMs = 300,
                pairingTimeoutMs = pairingTimeoutMs,
                router = router,
            ),
            logger = { println(it) },
        )
        if (!accept) n.setAcceptNewPairings(false)
        n.start()
        nodes += n
        return n
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(50)
        }
        fail("Timed out waiting for: $what")
    }

    private fun OmnicronNode.viewOf(other: OmnicronNode): DeviceView? = devices.value.firstOrNull { it.id == other.id }

    private fun pair(a: OmnicronNode, b: OmnicronNode) {
        waitFor("pairing on both sides") {
            a.viewOf(b)?.status == DeviceStatus.PAIRING && b.viewOf(a)?.status == DeviceStatus.PAIRING
        }
        val codeA = a.viewOf(b)!!.pairingCode
        val codeB = b.viewOf(a)!!.pairingCode
        assertNotNull(codeA)
        assertEquals(6, codeA.length)
        assertEquals(codeA, codeB, "Both devices must show the same pairing code")

        a.acceptPairing(b.id)
        Thread.sleep(300)
        assertEquals(DeviceStatus.PAIRING, a.viewOf(b)!!.status, "One-sided confirmation must not pair")
        b.acceptPairing(a.id)
        waitFor("connected after pairing") {
            a.viewOf(b)?.status == DeviceStatus.CONNECTED && b.viewOf(a)?.status == DeviceStatus.CONNECTED
        }
    }

    @Test
    fun discoveryPairingReconnectPersistenceAndRevoke() {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val dirA = newDir()
        val a = node(dirA, "Laptop", pA, listOf(pB))
        val b = node(newDir(), "Phone", pB, listOf(pA))

        waitFor("A discovers B") { a.viewOf(b)?.status == DeviceStatus.AVAILABLE }
        waitFor("B discovers A") { b.viewOf(a)?.status == DeviceStatus.AVAILABLE }
        assertEquals("Phone", a.viewOf(b)!!.name)

        a.connectToDevice(b.id)
        pair(a, b)
        assertTrue(a.viewOf(b)!!.trusted && b.viewOf(a)!!.trusted)
        waitFor("round-trip time measured") { a.viewOf(b)?.rttMs != null && a.viewOf(b)?.quality != null }
        assertNotNull(a.viewOf(b)!!.connectionMethod)

        // Rename propagates live.
        b.setDeviceName("Pixel")
        waitFor("rename seen by A") { a.viewOf(b)?.reportedName == "Pixel" }
        a.setAlias(b.id, "My phone")
        waitFor("alias applied") { a.viewOf(b)?.name == "My phone" }

        // Manual disconnect: both sides drop, neither auto-reconnects.
        a.disconnect(b.id)
        waitFor("both disconnected") {
            a.viewOf(b)?.status == DeviceStatus.DISCONNECTED && b.viewOf(a)?.status == DeviceStatus.DISCONNECTED
        }
        Thread.sleep(1_500)
        assertEquals(DeviceStatus.DISCONNECTED, a.viewOf(b)!!.status, "No auto-reconnect after a manual disconnect")

        // Reconnect needs no pairing for trusted devices.
        b.connectToDevice(a.id)
        waitFor("reconnected without pairing") {
            a.viewOf(b)?.status == DeviceStatus.CONNECTED && b.viewOf(a)?.status == DeviceStatus.CONNECTED
        }

        // Restart A from disk: trust survives, and the devices find each other again automatically.
        a.stop()
        nodes.remove(a)
        waitFor("B notices A left") { b.viewOf(a)?.status != DeviceStatus.CONNECTED }
        val a2 = node(dirA, "Laptop", pA, listOf(pB))
        assertEquals(a.id, a2.id, "Identity persists across restarts")
        assertTrue(a2.viewOf(b)?.trusted == true, "Trust persists across restarts")
        assertEquals("My phone", a2.viewOf(b)!!.name, "Alias persists")
        waitFor("auto-reconnect after restart", 20_000) {
            a2.viewOf(b)?.status == DeviceStatus.CONNECTED && b.viewOf(a2)?.status == DeviceStatus.CONNECTED
        }

        // Revoke: both sides forget, and the next connection requires pairing again.
        a2.revoke(b.id)
        waitFor("revoke applied on both sides") {
            a2.viewOf(b)?.trusted != true && b.viewOf(a2)?.trusted != true
        }
        // No longer trusted, so it can only be reached through a fresh beacon (none survive under heavy CPU load).
        waitFor("B visible to A2 as nearby") { a2.viewOf(b)?.nearby == true }
        a2.connectToDevice(b.id)
        waitFor("pairing required again") {
            a2.viewOf(b)?.status == DeviceStatus.PAIRING && b.viewOf(a2)?.status == DeviceStatus.PAIRING
        }

        // Declining pairing ends the session without trust.
        b.rejectPairing(a2.id)
        waitFor("rejected") {
            a2.viewOf(b)?.status == DeviceStatus.AVAILABLE && b.viewOf(a2)?.status == DeviceStatus.AVAILABLE
        }
        assertFalse(a2.viewOf(b)!!.trusted)
    }

    @Test
    fun manualAddressConnectAndThreeDeviceEcosystem() {
        val ports = List(3) { freeUdpPort() }
        val a = node(newDir(), "PC", ports[0], listOf(ports[1], ports[2]))
        val b = node(newDir(), "Phone", ports[1], listOf(ports[0], ports[2]))
        val c = node(newDir(), "Tablet", ports[2], listOf(ports[0], ports[1]))

        // Manual connection by address (discovery-independent).
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        pair(a, b)
        c.connectToAddress("127.0.0.1:${a.local.value.port}")
        pair(c, a)

        assertEquals(2, a.devices.value.count { it.status == DeviceStatus.CONNECTED }, "A holds two sessions at once")

        // Disconnecting one device leaves the other untouched.
        a.disconnect(b.id)
        waitFor("B disconnected") { a.viewOf(b)?.status == DeviceStatus.DISCONNECTED }
        Thread.sleep(500)
        assertEquals(DeviceStatus.CONNECTED, a.viewOf(c)!!.status)
        assertEquals(DeviceStatus.CONNECTED, c.viewOf(a)!!.status)
    }

    /**
     * Regression: Android killed the app (NetworkOnMainThreadException) when "Pair" was tapped,
     * because acceptPairing() wrote to the socket on the caller's (UI) thread. Every public
     * action must hand network I/O to a worker thread.
     */
    @Test
    fun publicActionsNeverSendOnTheCallingThread() {
        val uiThread = Thread.currentThread()
        val violations = java.util.concurrent.CopyOnWriteArrayList<String>()
        xo.core.net.SecureChannel.sendGuard = {
            if (Thread.currentThread() === uiThread) violations += Throwable().stackTrace.take(6).joinToString(" <- ")
        }
        try {
            val pA = freeUdpPort()
            val pB = freeUdpPort()
            val a = node(newDir(), "PC", pA, listOf(pB))
            val b = node(newDir(), "Phone", pB, listOf(pA))
            a.connectToAddress("127.0.0.1:${b.local.value.port}")
            pair(a, b)
            a.setDeviceName("PC renamed")
            waitFor("rename delivered") { b.viewOf(a)?.reportedName == "PC renamed" }
            a.disconnect(b.id)
            waitFor("disconnected") { b.viewOf(a)?.status == DeviceStatus.DISCONNECTED }
            a.connectToAddress("127.0.0.1:${b.local.value.port}")
            waitFor("reconnected") { a.viewOf(b)?.status == DeviceStatus.CONNECTED }
            b.revoke(a.id)
            waitFor("revoked") { a.viewOf(b)?.trusted == false }
            a.connectToAddress("127.0.0.1:${b.local.value.port}")
            waitFor("pairing again") { b.viewOf(a)?.status == DeviceStatus.PAIRING }
            b.rejectPairing(a.id)
            waitFor("rejected") { a.viewOf(b)?.status != DeviceStatus.PAIRING }
            a.stop()
            nodes.remove(a)
        } finally {
            xo.core.net.SecureChannel.sendGuard = null
        }
        assertTrue(violations.isEmpty(), "Network sends on the calling thread:\n" + violations.joinToString("\n"))
    }

    /**
     * Android pins sockets to Wi-Fi through the router so traffic doesn't leak to mobile data
     * when the Wi-Fi has no internet. Every outgoing connection and beacon must consult it,
     * and when it pins a socket, that socket must still work.
     */
    @Test
    fun outgoingTrafficGoesThroughTheLocalRouter() {
        val tcpTargets = java.util.concurrent.CopyOnWriteArrayList<String>()
        val udpTargets = java.util.concurrent.CopyOnWriteArrayList<String>()
        val router = object : xo.core.net.LocalRouter {
            override fun bind(socket: java.net.Socket, target: java.net.InetAddress): Boolean {
                tcpTargets += target.hostAddress
                socket.bind(java.net.InetSocketAddress("127.0.0.1", 0)) // "Pin" to the loopback interface.
                return true
            }
            override fun bind(socket: DatagramSocket, target: java.net.InetAddress): Boolean {
                udpTargets += target.hostAddress
                return true
            }
        }
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val a = node(newDir(), "Phone", pA, listOf(pB), router = router)
        val b = node(newDir(), "PC", pB, listOf(pA))
        waitFor("beacons from A reach B through pinned sockets") { b.viewOf(a)?.nearby == true }
        assertTrue("127.0.0.1" in udpTargets)
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        pair(a, b)
        assertTrue("127.0.0.1" in tcpTargets, "Outgoing connection did not consult the router")
    }

    /** Regression: an expired request was reported to the other device as "declined". */
    @Test
    fun pairingTimeoutIsReportedAsTimeoutNotDecline() {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val a = node(newDir(), "PC", pA, listOf(pB))
        val b = node(newDir(), "Phone", pB, listOf(pA), pairingTimeoutMs = 1_000)
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        waitFor("pairing on A") { a.viewOf(b)?.status == DeviceStatus.PAIRING }
        a.acceptPairing(b.id) // Only one side confirms; B's request then expires.
        waitFor("request expired on A") { a.viewOf(b)?.status != DeviceStatus.PAIRING }
        val err = a.viewOf(b)?.error.orEmpty()
        assertTrue("timed out" in err && "declined" !in err, "Unexpected message on A: \"$err\"")
        assertFalse(a.viewOf(b)?.trusted == true)
    }

    @Test
    fun refusesNewPairingsWhenTurnedOff() {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val a = node(newDir(), "PC", pA, listOf(pB))
        val b = node(newDir(), "Locked phone", pB, listOf(pA), accept = false)
        a.connectToAddress("127.0.0.1:${b.local.value.port}")
        Thread.sleep(1_500)
        assertTrue(b.devices.value.none { it.status == DeviceStatus.PAIRING || it.status == DeviceStatus.CONNECTED })
        assertTrue(a.devices.value.none { it.status == DeviceStatus.PAIRING || it.status == DeviceStatus.CONNECTED })
        assertTrue(a.devices.value.none { it.trusted })
    }

    @Test
    fun manualConnectToNonOmnicronPortFailsCleanly() {
        val a = node(newDir(), "PC", freeUdpPort(), listOf(freeUdpPort()))
        java.net.ServerSocket(0).use { ss ->
            Thread {
                runCatching { ss.accept().use { s -> s.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); Thread.sleep(500) } }
            }.start()
            a.connectToAddress("127.0.0.1:${ss.localPort}")
            Thread.sleep(1_500)
        }
        assertTrue(a.devices.value.isEmpty())
    }
}
