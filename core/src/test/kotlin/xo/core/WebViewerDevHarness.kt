package xo.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import xo.core.identity.FileIdentity
import xo.core.net.LocalCa
import xo.core.remote.InputInjector
import xo.core.remote.MouseButton
import xo.core.remote.RemoteControlService
import xo.core.screen.CaptureRequest
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.PointerShape
import xo.core.screen.PointerState
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenSource
import xo.core.screen.Tile
import xo.core.service.Feature
import xo.core.web.WebViewerServer
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.DatagramSocket
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import javax.imageio.ImageIO
import kotlin.test.Test

/**
 * Not a test: serves the real web viewer page on http://localhost:<XO_WEB_DEV port> against a
 * node whose "screen" is a generated test pattern and whose mouse is a recorder, so the page can
 * be tried in a browser on this computer without sharing anyone's real screen. Pairing and the
 * screen, mouse and keyboard permissions are accepted automatically. Runs only when XO_WEB_DEV is set.
 *
 *   $env:XO_WEB_DEV = "47890"; .\gradlew.bat :core:test --tests xo.core.WebViewerDevHarness --rerun
 */
class WebViewerDevHarness {
    @Test
    fun serve() {
        val port = System.getenv("XO_WEB_DEV")?.toIntOrNull()
        assumeTrue(port != null, "Set XO_WEB_DEV to a port to run the development viewer")
        val minutes = System.getenv("XO_WEB_DEV_MINUTES")?.toLongOrNull() ?: 15
        val log = System.getenv("XO_WEB_DEV_LOG")?.let(::File)
        fun note(s: String) { println(s); log?.appendText("${SimpleDateFormat("HH:mm:ss.SSS").format(Date())} $s\n") }

        val pattern = TestPattern()
        val dir = Files.createTempDirectory("xo-webdev").toFile()
        val node = OmnicronNode(
            FileIdentity(dir), dir, "Test PC", "TestOS",
            NodeConfig(tcpPort = 0, discoveryPort = DatagramSocket(0).use { it.localPort }, beaconPorts = emptyList(), useBroadcast = false),
            logger = { note("[node] $it") },
        )
        node.register(ScreenShareService(pattern) { note("[screen] $it") })
        node.register(RemoteControlService(pattern) { note("[remote] $it") })
        node.start()
        val web = File("../desktop/src/main/resources")
        val server = WebViewerServer(
            node, LocalCa(dir, node.store, "Test PC"),
            { name -> File(web, if (name == "icon.png") "xo-icon.png" else "web/$name").takeIf { it.isFile }?.readBytes() },
            viewerPort = 0, setupPort = 0, devLoopbackPort = port, logger = { note("[web] $it") },
        )
        server.start()
        note("READY http://localhost:$port/")

        val allowed = HashSet<String>()
        val end = System.currentTimeMillis() + minutes * 60_000
        while (System.currentTimeMillis() < end) {
            for (d in node.devices.value) {
                if (d.status == DeviceStatus.PAIRING && d.pairingCode != null) {
                    note("[harness] Accepting pairing with ${d.name}, code ${d.pairingCode}")
                    node.acceptPairing(d.id)
                }
                if (d.status == DeviceStatus.CONNECTED && allowed.add(d.id)) {
                    note("[harness] Allowing screen, mouse and keyboard for ${d.name} (${d.os})")
                    listOf(Feature.SCREEN, Feature.REMOTE_CONTROL, Feature.KEYBOARD).forEach { node.setPermission(d.id, it, true) }
                }
                if (d.status != DeviceStatus.CONNECTED) allowed.remove(d.id)
            }
            pattern.events.forEach { note("[input] $it") }
            pattern.events.clear()
            Thread.sleep(150)
        }
        server.stop()
        node.stop()
        dir.deleteRecursively()
    }

    /** A 1280x720 "display" showing a grid, the time and where the last click landed. */
    private class TestPattern : ScreenSource, InputInjector {
        override val unavailableReason: String? = null
        override val method = "Test pattern"
        val events = java.util.concurrent.ConcurrentLinkedQueue<String>()
        @Volatile private var px = 0.5
        @Volatile private var py = 0.5
        private val clicks = java.util.concurrent.ConcurrentLinkedDeque<Pair<Double, Double>>()
        @Volatile private var typed = ""
        private var last = 0L

        override fun displays() = listOf(DisplayInfo("TEST", "Test pattern", W, H, primary = true, virtual = false))

        override fun capture(request: CaptureRequest): CapturedFrame? {
            val now = System.currentTimeMillis()
            if (!request.force && now - last < 100) { Thread.sleep(20); return null }
            last = now
            val img = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.paint = GradientPaint(0f, 0f, Color(0x15, 0x17, 0x1B), W.toFloat(), H.toFloat(), Color(0x23, 0x26, 0x4F))
            g.fillRect(0, 0, W, H)
            g.color = Color(255, 255, 255, 30)
            for (x in 0..W step 80) g.drawLine(x, 0, x, H)
            for (y in 0..H step 80) g.drawLine(0, y, W, y)
            g.color = Color(0x9B, 0xA3, 0xFF)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 48)
            g.drawString("Test pattern (not a real screen)", 80, 130)
            g.font = Font(Font.MONOSPACED, Font.PLAIN, 28)
            g.color = Color.WHITE
            g.drawString(SimpleDateFormat("HH:mm:ss.S").format(Date(now)), 80, 190)
            g.drawString("Typed: ${typed.takeLast(40)}", 80, 240)
            g.stroke = BasicStroke(4f)
            clicks.forEachIndexed { i, (x, y) ->
                g.color = if (i == clicks.size - 1) Color(0x3D, 0xD6, 0x8C) else Color(0x3D, 0xD6, 0x8C, 90)
                g.drawOval((x * W).toInt() - 18, (y * H).toInt() - 18, 36, 36)
            }
            g.dispose()
            val out = ByteArrayOutputStream()
            ImageIO.write(img, "jpg", out)
            return CapturedFrame(W, H, listOf(Tile(0, 0, W, H, out.toByteArray())))
        }

        override fun pointer(displayId: String) = PointerState(px, py, true, 1)

        override fun pointerShape(shape: Long): PointerShape {
            val img = BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val xs = intArrayOf(1, 1, 7, 11, 14, 10, 17); val ys = intArrayOf(1, 19, 14, 22, 21, 13, 13)
            g.color = Color.WHITE; g.fillPolygon(xs, ys, xs.size)
            g.color = Color.BLACK; g.drawPolygon(xs, ys, xs.size)
            g.dispose()
            val out = ByteArrayOutputStream()
            ImageIO.write(img, "png", out)
            return PointerShape(out.toByteArray(), 24, 24, 1, 1, W)
        }

        override fun move(dx: Int, dy: Int) { events += "move $dx $dy" }
        override fun moveTo(displayId: String, x: Double, y: Double): Boolean { px = x; py = y; events += "moveTo $displayId %.3f %.3f".format(x, y); return true }
        override fun button(button: MouseButton, down: Boolean) {
            events += "$button ${if (down) "down" else "up"}"
            if (down) { clicks += px to py; while (clicks.size > 5) clicks.removeFirst() }
        }
        override fun scroll(dy: Int, dx: Int) { events += "scroll dy=$dy dx=$dx" }
        override fun text(text: String) { typed += text; events += "text \"$text\"" }
        override fun keys(keys: List<String>) { events += "keys $keys"; if (keys == listOf("backspace")) typed = typed.dropLast(1) }

        companion object { const val W = 1280; const val H = 720 }
    }
}
