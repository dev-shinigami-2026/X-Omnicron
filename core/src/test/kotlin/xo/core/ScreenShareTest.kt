package xo.core

import xo.core.identity.FileIdentity
import xo.core.remote.InputInjector
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenSource
import xo.core.screen.IncomingFrame
import xo.core.screen.Tile
import xo.core.service.Feature
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Screen sharing between two real nodes over real sockets, with a scripted screen. */
class ScreenShareTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    /** A screen whose picture changes only when [version] changes. */
    private class FakeScreen : ScreenSource {
        override val unavailableReason: String? = null
        @Volatile var version = 1
        private var lastVersion = -1
        val captures = AtomicInteger()
        val sizes = CopyOnWriteArrayList<Pair<Int, Int>>()
        @Volatile var list = listOf(
            DisplayInfo("\\\\.\\DISPLAY1", "Built-in display", 1920, 1200, primary = true, virtual = false),
            DisplayInfo("\\\\.\\DISPLAY2", "Virtual display", 2400, 1080, primary = false, virtual = true),
        )
        override fun displays() = list
        override fun capture(displayId: String, maxW: Int, maxH: Int, quality: Float, force: Boolean): CapturedFrame? {
            captures.incrementAndGet()
            sizes += maxW to maxH
            if (!force && version == lastVersion) return null
            lastVersion = version
            return CapturedFrame(maxW, maxH, listOf(Tile(0, 0, 16, 16, "$displayId v$version".toByteArray())))
        }
    }

    private class PointRecorder : InputInjector {
        override val unavailableReason: String? = null
        val points = CopyOnWriteArrayList<String>()
        val events = CopyOnWriteArrayList<String>()
        override fun move(dx: Int, dy: Int) {}
        override fun moveTo(displayId: String, x: Double, y: Double): Boolean { points += "$displayId $x $y"; return true }
        override fun button(button: MouseButton, down: Boolean) { events += "$button $down" }
        override fun scroll(dy: Int, dx: Int) {}
        override fun text(text: String) {}
        override fun keys(keys: List<String>) {}
    }

    private inner class Device(val name: String, udp: Int, peerUdp: Int, screen: ScreenSource?, injector: InputInjector?) {
        val dir: File = Files.createTempDirectory("xo-screen").toFile().also { dirs += it }
        val screen = ScreenShareService(screen) { println("[$name] $it") }
        val frames = CopyOnWriteArrayList<IncomingFrame>().also { list -> this.screen.frameListener = { list += it } }
        val last get() = frames.lastOrNull()
        val lastText get() = last?.frame?.tiles?.single()?.jpeg?.decodeToString()
        val remote = RemoteControlService(injector) { println("[$name] $it") }
        val node = OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(
                tcpPort = 0, discoveryPort = udp, beaconPorts = listOf(peerUdp), extraBeaconHosts = listOf("127.0.0.1"),
                useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, beaconExpiryMs = 3_000, pingIntervalMs = 300,
            ),
            logger = { println("[$name] $it") },
        ).also {
            it.register(this.screen)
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

    private fun paired(screen: FakeScreen, injector: InputInjector?): Pair<Device, Device> {
        val a = free()
        val b = free()
        val pc = Device("PC", a, b, screen, injector)
        val phone = Device("Phone", b, a, null, null)
        phone.node.connectToAddress("127.0.0.1:${pc.node.local.value.port}")
        waitFor("pairing") { pc.node.devices.value.any { it.status == DeviceStatus.PAIRING } && phone.node.devices.value.any { it.status == DeviceStatus.PAIRING } }
        pc.node.acceptPairing(phone.id)
        phone.node.acceptPairing(pc.id)
        waitFor("connected") { pc.node.devices.value.any { it.id == phone.id && it.status == DeviceStatus.CONNECTED } }
        return pc to phone
    }

    @Test
    fun screenIsSharedOnlyWhenAllowedAndPacedByTheViewer() {
        val fake = FakeScreen()
        val (pc, phone) = paired(fake, null)

        waitFor("phone knows the PC") { phone.screen.targets.value[pc.id] != null }
        val before = phone.screen.targets.value[pc.id]!!
        assertEquals(false, before.allowed)
        assertTrue(before.displays.isEmpty(), "Display names must not be revealed before permission")
        assertNotNull(pc.screen.targets.value[phone.id]?.unavailableReason, "A phone can't share its screen")

        // Asking without permission: refused, nothing captured.
        phone.screen.start(pc.id, "\\\\.\\DISPLAY1", 2400, 1080)
        waitFor("refused") { phone.screen.session.value?.endedReason != null }
        assertEquals(0, fake.captures.get())
        assertTrue(phone.frames.isEmpty())

        pc.node.setPermission(phone.id, Feature.SCREEN, true)
        waitFor("allowed with displays") { phone.screen.targets.value[pc.id]?.usable == true }
        assertEquals(listOf("Built-in display", "Virtual display"), phone.screen.targets.value[pc.id]!!.displays.map { it.name })

        phone.screen.start(pc.id, "\\\\.\\DISPLAY2", 2400, 1080)
        waitFor("first frame") { phone.last != null }
        assertEquals("\\\\.\\DISPLAY2 v1", phone.lastText)
        assertEquals(2400 to 1080, fake.sizes.first(), "Frames are sized for the viewer")
        assertTrue(pc.screen.viewers.value.containsKey(phone.id), "The PC must show who is viewing it")

        // Nothing is acknowledged: the screen changes, but at most MAX_IN_FLIGHT frames are sent.
        fake.version = 2
        waitFor("second frame") { phone.last!!.seq == 2 }
        fake.version = 3
        Thread.sleep(400)
        assertEquals(2, phone.last!!.seq, "No frame beyond the in-flight limit before an ack")
        phone.screen.shown(pc.id, 2)
        waitFor("frame after ack") { phone.last!!.seq == 3 }
        assertEquals("\\\\.\\DISPLAY2 v3", phone.lastText)
        assertEquals(listOf(1, 2, 3), phone.frames.map { it.seq }, "Every frame arrives, in order")

        // The viewer lost track: it asks for a full picture and gets one although nothing changed.
        phone.screen.shown(pc.id, 3)
        phone.screen.requestFullFrame(pc.id)
        waitFor("full frame") { phone.last!!.seq == 4 }
        assertEquals("\\\\.\\DISPLAY2 v3", phone.lastText)

        // An unchanged screen sends nothing.
        phone.screen.shown(pc.id, 4)
        Thread.sleep(300)
        assertEquals(4, phone.last!!.seq)

        // Withdrawn on the PC: the stream ends and the phone is told why.
        pc.node.setPermission(phone.id, Feature.SCREEN, false)
        waitFor("phone told") { phone.screen.session.value?.endedReason == "permission withdrawn" }
        assertTrue(pc.screen.viewers.value.isEmpty())
        waitFor("phone sees it's not allowed") { phone.screen.targets.value[pc.id]?.allowed == false }
        val captures = fake.captures.get()
        fake.version = 4
        Thread.sleep(300)
        assertEquals(captures, fake.captures.get(), "No capturing after withdrawal")
    }

    @Test
    fun viewersLearnWhenDisplaysAreAddedOrRemoved() {
        val fake = FakeScreen()
        val (pc, phone) = paired(fake, null)
        pc.node.setPermission(phone.id, Feature.SCREEN, true)
        waitFor("two displays") { phone.screen.targets.value[pc.id]?.displays?.size == 2 }
        fake.list = fake.list.take(1) // The virtual display was removed on the computer.
        waitFor("one display", timeoutMs = 8_000) { phone.screen.targets.value[pc.id]?.displays?.size == 1 }
    }

    @Test
    fun viewerClosingStopsTheStream() {
        val fake = FakeScreen()
        val (pc, phone) = paired(fake, null)
        pc.node.setPermission(phone.id, Feature.SCREEN, true)
        waitFor("allowed") { phone.screen.targets.value[pc.id]?.usable == true }
        phone.screen.start(pc.id, "\\\\.\\DISPLAY1", 1280, 720)
        waitFor("streaming") { pc.screen.viewers.value.containsKey(phone.id) && phone.last != null }
        phone.screen.stop(pc.id)
        waitFor("stopped on the PC") { pc.screen.viewers.value.isEmpty() }
        assertNull(phone.screen.session.value)
    }

    @Test
    fun touchOnTheMirrorPointsAtTheSameSpotOnlyWithRemoteControl() {
        val rec = PointRecorder()
        val (pc, phone) = paired(FakeScreen(), rec)
        waitFor("phone knows the PC") { phone.remote.targets.value[pc.id] != null }

        phone.remote.pointAt(pc.id, "\\\\.\\DISPLAY1", 0.25, 0.5)
        Thread.sleep(400)
        assertTrue(rec.points.isEmpty(), "No pointing without remote control permission")

        pc.node.setPermission(phone.id, Feature.REMOTE_CONTROL, true)
        waitFor("allowed") { phone.remote.targets.value[pc.id]?.usable == true }
        repeat(50) { phone.remote.pointAt(pc.id, "\\\\.\\DISPLAY1", it / 100.0, 0.5) }
        phone.remote.pointAt(pc.id, "\\\\.\\DISPLAY1", 1.7, -0.2) // Out of range: clamped.
        phone.remote.click(pc.id, MouseButton.LEFT)
        waitFor("click") { rec.events.size == 2 }
        assertEquals("\\\\.\\DISPLAY1 1.0 0.0", rec.points.last(), "The click lands where the finger was")
        assertTrue(rec.points.size < 10, "Positions are coalesced, not sent one per touch event (${rec.points.size})")
    }
}
