package xo.desktop

import java.awt.GraphicsEnvironment
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Captures the real screen of the Windows computer running the tests (skipped elsewhere). */
class WindowsScreenTest {
    private val runs = System.getProperty("os.name").startsWith("Windows") && !GraphicsEnvironment.isHeadless()

    @Test
    fun capturesEveryMonitorAsTilesSizedForTheViewer() {
        if (!runs) return println("Skipped: not an interactive Windows session")
        val screen = WindowsScreen()
        val displays = screen.displays()
        println("Displays: $displays")
        assertTrue(displays.isNotEmpty())
        assertEquals(1, displays.count { it.primary }, "Exactly one main display")

        for (d in displays) {
            val full = screen.capture(d.id, 2408, 1080, 0.65f, force = true)
            assertNotNull(full)
            assertTrue(full.width <= d.width && full.height <= d.height, "Never enlarged: ${full.width}x${full.height}")
            assertTrue(full.width >= minOf(d.width, (d.width * 0.7).toInt()) || full.width <= 2408, "Only much larger displays are scaled down")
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
            // The picture is the user's real screen: it is checked, never saved.
            assertTrue((0 until 50).any { picture.getRGB(it * full.width / 50, full.height / 2) != picture.getRGB(0, 0) }, "The picture has content")

            val fullTimes = (1..8).map { val t = System.nanoTime(); screen.capture(d.id, 2408, 1080, 0.65f, force = true); (System.nanoTime() - t) / 1_000_000 }
            val deltaTimes = mutableListOf<Long>()
            var deltaTiles = 0
            repeat(8) {
                val t = System.nanoTime()
                deltaTiles += screen.capture(d.id, 2408, 1080, 0.65f, force = false)?.tiles?.size ?: 0
                deltaTimes += (System.nanoTime() - t) / 1_000_000
            }
            println(
                "${d.name} ${d.width}x${d.height} -> ${full.width}x${full.height}: full frame ${full.tiles.size} tiles, " +
                    "${full.tiles.sumOf { it.jpeg.size } / 1024} KB, ${fullTimes.sorted()[4]} ms; " +
                    "change-only frames ${deltaTimes.sorted()[4]} ms, ${deltaTiles / 8.0} tiles on average",
            )
            assertTrue(deltaTiles / 8.0 < full.tiles.size, "A mostly still screen sends fewer tiles than a full frame")
        }
    }
}
