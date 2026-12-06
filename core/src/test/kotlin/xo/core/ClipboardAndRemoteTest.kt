package xo.core

import xo.core.clipboard.ClipboardAccess
import xo.core.clipboard.ClipboardService
import xo.core.identity.FileIdentity
import xo.core.remote.InputInjector
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.service.Feature
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Clipboard sharing and remote control between two real nodes over real sockets. */
class ClipboardAndRemoteTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private class FakeClipboard : ClipboardAccess {
        @Volatile var text: String? = null
        val writes = CopyOnWriteArrayList<String>()
        override fun read() = text
        override fun write(text: String) {
            this.text = text
            writes += text
        }
    }

    /** Records what would have been injected into the desktop. */
    private class RecordingInjector : InputInjector {
        override val unavailableReason: String? = null
        val events = CopyOnWriteArrayList<String>()
        @Volatile var dx = 0
        @Volatile var dy = 0
        override fun move(dx: Int, dy: Int) { this.dx += dx; this.dy += dy }
        override fun button(button: MouseButton, down: Boolean) { events += "$button ${if (down) "down" else "up"}" }
        override fun scroll(dy: Int, dx: Int) { events += "scroll $dy $dx" }
        override fun text(text: String) { events += "text $text" }
        override fun keys(keys: List<String>) { events += "keys ${keys.joinToString("+")}" }
    }

    private inner class Device(val name: String, udp: Int, peerUdp: Int, injector: InputInjector?) {
        val dir: File = Files.createTempDirectory("xo-feat").toFile().also { dirs += it }
        val clip = FakeClipboard()
        val clipboard = ClipboardService(clip) { println("[$name] $it") }
        val remote = RemoteControlService(injector) { println("[$name] $it") }
        val node = OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(
                tcpPort = 0, discoveryPort = udp, beaconPorts = listOf(peerUdp), extraBeaconHosts = listOf("127.0.0.1"),
                useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, beaconExpiryMs = 3_000, pingIntervalMs = 300,
            ),
            logger = { println("[$name] $it") },
        ).also {
            it.register(clipboard)
            it.register(remote)
            it.start()
            nodes += it
        }
        val id get() = node.id
    }

    private fun waitFor(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(20)
        }
        fail("Timed out waiting for: $what")
    }

    private fun free() = DatagramSocket(0).use { it.localPort }

    private fun paired(pcInjector: InputInjector?): Pair<Device, Device> {
        val a = free()
        val b = free()
        val pc = Device("PC", a, b, pcInjector)
        val phone = Device("Phone", b, a, null)
        phone.node.connectToAddress("127.0.0.1:${pc.node.local.value.port}")
        waitFor("pairing") { pc.node.devices.value.any { it.status == DeviceStatus.PAIRING } && phone.node.devices.value.any { it.status == DeviceStatus.PAIRING } }
        pc.node.acceptPairing(phone.id)
        phone.node.acceptPairing(pc.id)
        waitFor("connected") { pc.node.devices.value.any { it.id == phone.id && it.status == DeviceStatus.CONNECTED } }
        return pc to phone
    }

    @Test
    fun clipboardNeedsBothSidesAndNeverEchoes() {
        val (pc, phone) = paired(null)
        assertTrue(pc.node.devices.value.first { it.id == phone.id }.permissions.isEmpty(), "Nothing is allowed after pairing")

        pc.clipboard.localChanged("secret before sharing")
        Thread.sleep(500)
        assertTrue(phone.clip.writes.isEmpty(), "Clipboard must not be shared while it is off")

        // Only the PC turns it on: still nothing, and the phone learns that the PC wants it.
        pc.node.setPermission(phone.id, Feature.CLIPBOARD, true)
        waitFor("phone sees PC enabled") { phone.clipboard.peers.value[pc.id]?.enabledThere == true }
        pc.clipboard.localChanged("still one-sided")
        Thread.sleep(400)
        assertTrue(phone.clip.writes.isEmpty())

        phone.node.setPermission(pc.id, Feature.CLIPBOARD, true)
        waitFor("active on both") { pc.clipboard.peers.value[phone.id]?.active == true && phone.clipboard.peers.value[pc.id]?.active == true }

        pc.clipboard.localChanged("Hello from the PC ✓")
        waitFor("phone received") { phone.clip.text == "Hello from the PC ✓" }
        // The phone now "sees" the same text locally; it must not bounce back.
        phone.clipboard.localChanged("Hello from the PC ✓")
        Thread.sleep(400)
        assertTrue(pc.clip.writes.isEmpty(), "Received text must not echo back")

        phone.clipboard.sendNow(pc.id, "From the phone")
        waitFor("pc received") { pc.clip.text == "From the phone" }

        // The phone turns it off: the PC's next copy is not delivered.
        phone.node.setPermission(pc.id, Feature.CLIPBOARD, false)
        waitFor("pc learns it's off") { pc.clipboard.peers.value[phone.id]?.enabledThere == false }
        pc.clipboard.localChanged("after phone turned it off")
        Thread.sleep(400)
        assertEquals(listOf("Hello from the PC ✓"), phone.clip.writes.toList())
    }

    @Test
    fun remoteControlOnlyWhenAllowedAndStopsWhenWithdrawn() {
        val injector = RecordingInjector()
        val (pc, phone) = paired(injector)

        waitFor("phone knows the PC") { phone.remote.targets.value[pc.id] != null }
        assertEquals(false, phone.remote.targets.value[pc.id]!!.allowed)
        // The phone itself can't be controlled.
        waitFor("pc knows the phone") { pc.remote.targets.value[phone.id] != null }
        assertTrue(pc.remote.targets.value[phone.id]!!.unavailableReason != null)

        phone.remote.click(pc.id, MouseButton.LEFT)
        phone.remote.move(pc.id, 50, 50)
        Thread.sleep(500)
        assertTrue(injector.events.isEmpty() && injector.dx == 0, "No input before permission: ${injector.events}")

        pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, true)
        waitFor("allowed") { phone.remote.targets.value[pc.id]?.usable == true }

        phone.remote.setOpen(pc.id, true)
        repeat(100) { phone.remote.move(pc.id, 3, -2) } // A finger stream, summed in transit.
        waitFor("moves arrive intact") { injector.dx == 300 && injector.dy == -200 }
        assertTrue(pc.remote.controllers.value.containsKey(phone.id), "The PC must show who is controlling it")

        phone.remote.click(pc.id, MouseButton.RIGHT)
        phone.remote.scroll(pc.id, -3)
        phone.remote.type(pc.id, "héllo wörld")
        phone.remote.press(pc.id, "ctrl", "c")
        phone.remote.press(pc.id, "ctrl", "alt", "delete", "x", "y") // Too many keys: refused.
        phone.remote.press(pc.id, "f13")                              // Unknown key: refused.
        waitFor("input injected") { injector.events.any { it.startsWith("keys") } }
        Thread.sleep(300)
        assertEquals(
            listOf("RIGHT down", "RIGHT up", "scroll -3 0", "text héllo wörld", "keys ctrl+c"),
            injector.events.toList(),
        )

        // Withdrawn on the PC: the phone is told, control ends, and input is refused.
        pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, false)
        waitFor("phone told") { phone.remote.targets.value[pc.id]?.allowed == false }
        assertTrue(pc.remote.controllers.value.isEmpty())
        val before = injector.events.size
        phone.remote.click(pc.id, MouseButton.LEFT)
        phone.remote.move(pc.id, 10, 10)
        Thread.sleep(500)
        assertEquals(before, injector.events.size)
        assertEquals(300, injector.dx)
    }

    @Test
    fun revokingADeviceClearsItsPermissions() {
        val (pc, phone) = paired(RecordingInjector())
        pc.node.setPermission(phone.id, Feature.CLIPBOARD, true)
        pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, true)
        assertEquals(setOf(Feature.CLIPBOARD, Feature.REMOTE_CONTROL), pc.node.devices.value.first { it.id == phone.id }.permissions)
        pc.node.revoke(phone.id)
        waitFor("revoked") { pc.node.devices.value.none { it.id == phone.id && it.trusted } }
        phone.node.connectToAddress("127.0.0.1:${pc.node.local.value.port}")
        waitFor("pairing again") { pc.node.devices.value.any { it.id == phone.id && it.status == DeviceStatus.PAIRING } }
        pc.node.acceptPairing(phone.id)
        phone.node.acceptPairing(pc.id)
        waitFor("connected again") { pc.node.devices.value.any { it.id == phone.id && it.status == DeviceStatus.CONNECTED } }
        assertTrue(pc.node.devices.value.first { it.id == phone.id }.permissions.isEmpty(), "Re-pairing must start with nothing allowed")
    }

    @Test
    fun clipboardAndRemoteActionsNeverSendOnTheCallingThread() {
        val (pc, phone) = paired(RecordingInjector())
        pc.node.setPermission(phone.id, Feature.CLIPBOARD, true)
        phone.node.setPermission(pc.id, Feature.CLIPBOARD, true)
        pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, true)
        waitFor("ready") { phone.remote.targets.value[pc.id]?.usable == true && phone.clipboard.peers.value[pc.id]?.active == true }
        val ui = Thread.currentThread()
        val violations = CopyOnWriteArrayList<String>()
        xo.core.net.SecureChannel.sendGuard = { if (Thread.currentThread() === ui) violations += Throwable().stackTrace.take(8).joinToString(" <- ") }
        try {
            phone.clipboard.localChanged("ui thread copy")
            phone.clipboard.sendNow(pc.id, "ui thread send")
            phone.remote.setOpen(pc.id, true)
            repeat(20) { phone.remote.move(pc.id, 1, 1) }
            phone.remote.click(pc.id, MouseButton.LEFT)
            phone.remote.buttonDown(pc.id, MouseButton.LEFT, true)
            phone.remote.buttonDown(pc.id, MouseButton.LEFT, false)
            phone.remote.scroll(pc.id, 1)
            phone.remote.type(pc.id, "x")
            phone.remote.press(pc.id, "enter")
            phone.remote.setOpen(pc.id, false)
            pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, false)
            waitFor("delivered") { pc.clip.text == "ui thread send" }
            Thread.sleep(300)
        } finally {
            xo.core.net.SecureChannel.sendGuard = null
        }
        assertTrue(violations.isEmpty(), "Network sends on the calling thread:\n" + violations.joinToString("\n"))
    }
}
