package xo.core

import xo.core.discovery.MdnsPlatform
import xo.core.discovery.MdnsService
import xo.core.identity.FileIdentity
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Two real nodes with UDP beacons switched off (no broadcast, beacons aimed at unused ports)
 * must still find, pair and reconnect through mDNS alone. The mDNS network is an in-memory
 * stand-in for JmDNS / NsdManager; everything else (sockets, handshake, pairing) is real.
 */
class MdnsDiscoveryTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    /** A shared "multicast segment": every platform sees every other's advertisement. */
    private class FakeMdnsNetwork {
        val members = CopyOnWriteArrayList<FakePlatform>()

        inner class FakePlatform : MdnsPlatform {
            @Volatile var self: MdnsService? = null
            @Volatile var listener: MdnsPlatform.Listener? = null

            override fun start(self: MdnsService, listener: MdnsPlatform.Listener): Boolean {
                this.self = self
                this.listener = listener
                members += this
                members.forEach { other -> other.self?.let { listener.found("XO-${it.id}", it.copy(host = "127.0.0.1")) } }
                announce()
                return true
            }

            override fun update(self: MdnsService) {
                this.self = self
                announce()
            }

            override fun stop() {
                members -= this
                val s = self ?: return
                members.forEach { it.listener?.lost("XO-${s.id}") }
            }

            private fun announce() {
                val s = self ?: return
                members.forEach { it.listener?.found("XO-${s.id}", s.copy(host = "127.0.0.1")) }
            }
        }
    }

    private fun newDir(): File = Files.createTempDirectory("xo-mdns").toFile().also { dirs += it }
    private fun unusedUdp(): Int = DatagramSocket(0).use { it.localPort }

    private fun node(name: String, mdns: MdnsPlatform): OmnicronNode {
        val dir = newDir()
        return OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(
                tcpPort = 0, discoveryPort = unusedUdp(), beaconPorts = listOf(unusedUdp()), extraBeaconHosts = emptyList(),
                useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, beaconExpiryMs = 3_000, pingIntervalMs = 300,
                mdns = mdns,
            ),
            logger = { println("[$name] $it") },
        ).also {
            it.start()
            nodes += it
        }
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(25)
        }
        fail("Timed out waiting for: $what")
    }

    @Test
    fun devicesFoundOnlyThroughMdnsPairRenameAndReconnect() {
        val net = FakeMdnsNetwork()
        val pc = node("PC", net.FakePlatform())
        val phone = node("Phone", net.FakePlatform())

        waitFor("found via mDNS") { pc.devices.value.any { it.id == phone.id && it.status == DeviceStatus.AVAILABLE } }
        assertEquals(true, pc.local.value.mdnsActive)
        // Found devices must not expire while still advertised (mDNS only reports changes).
        Thread.sleep(3_500)
        assertEquals(DeviceStatus.AVAILABLE, pc.devices.value.first { it.id == phone.id }.status)

        pc.connectToDevice(phone.id)
        waitFor("pairing") { phone.devices.value.any { it.id == pc.id && it.status == DeviceStatus.PAIRING } }
        pc.acceptPairing(phone.id)
        phone.acceptPairing(pc.id)
        waitFor("connected") { phone.devices.value.any { it.id == pc.id && it.status == DeviceStatus.CONNECTED } }

        // A rename is re-advertised.
        phone.setDeviceName("Phone renamed")
        pc.disconnect(phone.id)
        waitFor("disconnected") { pc.devices.value.any { it.id == phone.id && it.status == DeviceStatus.DISCONNECTED } }

        // Reconnect to the trusted device by its mDNS address, without pairing again.
        pc.connectToDevice(phone.id)
        waitFor("reconnected") { pc.devices.value.any { it.id == phone.id && it.status == DeviceStatus.CONNECTED } }
        assertEquals("Phone renamed", pc.devices.value.first { it.id == phone.id }.reportedName)
    }
}
