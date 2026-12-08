package xo.desktop

import xo.core.UiScale
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Interface scale and capture choices are saved at once and restored at the next start. */
class DesktopSettingsTest {
    @Test
    fun choicesSurviveARestart() {
        val dir = Files.createTempDirectory("xo-ui").toFile()
        try {
            assertEquals(UiScale.MEDIUM, DesktopSettings(dir).scalePreset, "Medium by default")
            assertEquals(1f, DesktopSettings(dir).scale)

            DesktopSettings(dir).choosePreset(UiScale.EXTRA_LARGE)
            assertEquals(1.25f, DesktopSettings(dir).scale)

            val s = DesktopSettings(dir)
            s.changeCustomScale(9f) // Out of range: kept within the allowed limits.
            s.changeGpu(false)
            val again = DesktopSettings(dir)
            assertEquals(UiScale.CUSTOM, again.scalePreset)
            assertEquals(UiScale.MAX, again.scale)
            assertFalse(again.gpuCapture)

            // Going back to a preset keeps the custom value for later.
            again.choosePreset(UiScale.SMALL)
            assertEquals(UiScale.SMALL.scale, DesktopSettings(dir).scale)
            assertEquals(UiScale.MAX, DesktopSettings(dir).customScale)
        } finally {
            dir.deleteRecursively()
        }
    }
}
