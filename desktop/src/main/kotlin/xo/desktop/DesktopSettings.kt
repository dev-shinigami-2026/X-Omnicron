package xo.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import xo.core.UiScale
import java.io.File
import java.util.Properties

/**
 * This computer's app preferences, saved in ui.properties next to the device identity and
 * restored at start. Changing one updates the interface at once (Compose state).
 * The interface scale only affects X Omnicron, never Windows' own display scaling.
 */
class DesktopSettings(dataDir: File) {
    private val file = File(dataDir, "ui.properties")
    private val props = Properties().apply { if (file.isFile) runCatching { file.inputStream().use { load(it) } } }

    var scalePreset by mutableStateOf(UiScale.of(props.getProperty("scale.preset")))
        private set
    var customScale by mutableStateOf(props.getProperty("scale.custom")?.toFloatOrNull()?.coerceIn(UiScale.MIN, UiScale.MAX) ?: 1f)
        private set
    /** Capture with the GPU (DXGI desktop duplication) when the computer supports it. */
    var gpuCapture by mutableStateOf(props.getProperty("capture.gpu")?.toBooleanStrictOrNull() ?: true)
        private set

    var theme by mutableStateOf(xo.core.ThemeChoice.of(props.getProperty("theme")))
        private set
    var accent by mutableStateOf(xo.core.AccentChoice.of(props.getProperty("accent")))
        private set
    /** Set up USB connections to phones automatically (needs Android platform tools). */
    var usbBridge by mutableStateOf(props.getProperty("usb.bridge")?.toBooleanStrictOrNull() ?: true)
        private set

    fun changeTheme(t: xo.core.ThemeChoice) { theme = t; save() }
    fun changeAccent(a: xo.core.AccentChoice) { accent = a; save() }
    fun changeUsbBridge(on: Boolean) { usbBridge = on; save() }

    /** Show a pop-up for each new phone notification while the window isn't in front. */
    var phonePopups by mutableStateOf(props.getProperty("phone.popups")?.toBooleanStrictOrNull() ?: true)
        private set
    /** Closing the window keeps X Omnicron running in the system tray (where there is one). */
    var keepInTray by mutableStateOf(props.getProperty("tray.keep")?.toBooleanStrictOrNull() ?: true)
        private set
    /** The "still running in the tray" tip was shown once. */
    var trayTipShown by mutableStateOf(props.getProperty("tray.tip")?.toBooleanStrictOrNull() ?: false)
        private set

    /** Serve the web viewer, so a tablet without the app (an iPad) can use this screen in its browser. Off until turned on. */
    var webViewer by mutableStateOf(props.getProperty("web.viewer")?.toBooleanStrictOrNull() ?: false)
        private set

    fun changeWebViewer(on: Boolean) { webViewer = on; save() }
    fun changePhonePopups(on: Boolean) { phonePopups = on; save() }
    fun changeKeepInTray(on: Boolean) { keepInTray = on; save() }
    fun markTrayTipShown() { trayTipShown = true; save() }

    val scale: Float get() = if (scalePreset == UiScale.CUSTOM) customScale else scalePreset.scale

    fun choosePreset(preset: UiScale) {
        if (preset == UiScale.CUSTOM && scalePreset != UiScale.CUSTOM) customScale = scale
        scalePreset = preset
        save()
    }

    fun changeCustomScale(value: Float) {
        customScale = value.coerceIn(UiScale.MIN, UiScale.MAX)
        scalePreset = UiScale.CUSTOM
        save()
    }

    fun changeGpu(on: Boolean) {
        gpuCapture = on
        save()
    }

    private fun save() {
        props.setProperty("scale.preset", scalePreset.id)
        props.setProperty("scale.custom", customScale.toString())
        props.setProperty("capture.gpu", gpuCapture.toString())
        props.setProperty("theme", theme.id)
        props.setProperty("accent", accent.id)
        props.setProperty("usb.bridge", usbBridge.toString())
        props.setProperty("phone.popups", phonePopups.toString())
        props.setProperty("tray.keep", keepInTray.toString())
        props.setProperty("tray.tip", trayTipShown.toString())
        props.setProperty("web.viewer", webViewer.toString())
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "X Omnicron interface settings") }
        }
    }
}
