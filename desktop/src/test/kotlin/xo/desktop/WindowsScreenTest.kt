package xo.desktop

import xo.core.screen.CaptureRequest
import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Captures the real screens of the Windows computer running the tests (skipped elsewhere),
 * with the GPU path and with GDI, and prints what each costs. The pictures are the user's real
 * screens: they are checked in memory and never saved.
 */
class WindowsScreenTest {
    private val runs = System.getProperty("os.name").startsWith("Windows") && !GraphicsEnvironment.isHeadless()

    private fun median(xs: List<Double>) = xs.sorted()[xs.size / 2]

    @Test
    fun capturesEveryMonitorAsTilesSizedForTheViewer() {
        if (!runs) return println("Skipped: not an interactive Windows session")
        for (gpu in listOf(true, false)) {
            val screen = WindowsScreen({ gpu }) { println(it) }
            val displays = screen.displays()
            println("Displays: $displays · GPU capture available: ${screen.gpuAvailable}")
            assertTrue(displays.isNotEmpty())
            assertEquals(1, displays.count { it.primary }, "Exactly one main display")

            for (d in displays) {
                val full = screen.capture(CaptureRequest(d.id, 2408, 1080, quality = 0.65f, force = true))
                assertNotNull(full)
                assertTrue(full.width <= d.width && full.height <= d.height, "Never enlarged: ${full.width}x${full.height}")
                assertTrue(kotlin.math.abs(full.width.toDouble() / full.height - d.width.toDouble() / d.height) < 0.01, "Aspect ratio kept")
                assertEquals(full.width.toLong() * full.height, full.tiles.sumOf { it.w.toLong() * it.h }, "A full frame covers the whole picture")

                // Reassemble the picture from its tiles, as the phone does.
                val picture = BufferedImage(full.width, full.height, BufferedImage.TYPE_INT_RGB)
                val g = picture.createGraphics()
                for (t in full.tiles) {
                    val img = ImageIO.read(ByteArrayInputStream(t.jpeg))
                    assertNotNull(img, "Every tile is a valid JPEG")
                    assertEquals(t.w to t.h, img.width to img.height)
                    g.drawImage(img, t.x, t.y, null)
                }
                g.dispose()
                val samples = (0 until 40).flatMap { i -> (0 until 40).map { j -> picture.getRGB(i * full.width / 40, j * full.height / 40) } }
                assertTrue(samples.distinct().size > 3, "The picture has content")

                val fulls = (1..8).map {
                    val t = System.nanoTime()
                    val f = screen.capture(CaptureRequest(d.id, 2408, 1080, quality = 0.65f, force = true))!!
                    Triple((System.nanoTime() - t) / 1e6, f.captureMs, f.encodeMs)
                }
                val idle = (1..8).map {
                    val t = System.nanoTime()
                    screen.capture(CaptureRequest(d.id, 2408, 1080, quality = 0.65f, waitMs = 0))
                    (System.nanoTime() - t) / 1e6
                }
                val half = screen.capture(CaptureRequest(d.id, 2408, 1080, scale = 0.5f, quality = 0.5f, force = true))!!
                println(
                    "${screen.method} · ${d.name} ${d.width}x${d.height}@${d.refreshHz}Hz: full frame ${full.tiles.size} tiles " +
                        "${full.tiles.sumOf { it.jpeg.size } / 1024} KB in %.1f ms (capture %.1f + encode %.1f); ".format(median(fulls.map { it.first }), median(fulls.map { it.second }), median(fulls.map { it.third })) +
                        "unchanged screen %.1f ms; at 50%%: ${half.width}x${half.height} ${half.tiles.sumOf { it.jpeg.size } / 1024} KB".format(median(idle)),
                )
            }
            screen.displays().forEach { screen.release(it.id) }
        }
    }

    @Test
    fun pointerIsReportedWithItsShape() {
        if (!runs) return println("Skipped: not an interactive Windows session")
        val screen = WindowsScreen()
        val states = screen.displays().mapNotNull { screen.pointer(it.id) }
        assertTrue(states.count { it.visible } <= 1, "The pointer is on one display at most")
        val p = states.firstOrNull { it.visible } ?: return println("Pointer hidden (touch / tablet mode)")
        assertTrue(p.x in 0.0..1.0 && p.y in 0.0..1.0)
        val shape = screen.pointerShape(p.shape)
        assertNotNull(shape, "The pointer image can be rendered")
        assertTrue(shape.width in 4..256 && shape.height in 4..256 && shape.png.size > 50, "${shape.width}x${shape.height}")
        println("Pointer at %.3f, %.3f: ${shape.width}x${shape.height} hotspot ${shape.hotX},${shape.hotY}".format(p.x, p.y))
    }
}
