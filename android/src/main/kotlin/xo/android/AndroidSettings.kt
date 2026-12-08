package xo.android

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import xo.core.AccentChoice
import xo.core.ThemeChoice
import xo.core.UiScale
import xo.core.screen.StreamMode
import xo.core.screen.StreamResolution
import xo.core.screen.StreamSettings
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * This phone's app preferences (SharedPreferences "xo_prefs"), restored at start. Changing one
 * updates the interface at once. The interface scale only affects X Omnicron, never Android's
 * own display size or font size.
 */
class AndroidSettings(context: Context) {
    private val prefs = context.getSharedPreferences("xo_prefs", Context.MODE_PRIVATE)

    var scalePreset by mutableStateOf(UiScale.of(prefs.getString("scale.preset", null)))
        private set
    var customScale by mutableStateOf(prefs.getFloat("scale.custom", 1f).coerceIn(UiScale.MIN, UiScale.MAX))
        private set
    val scale: Float get() = if (scalePreset == UiScale.CUSTOM) customScale else scalePreset.scale

    var stream by mutableStateOf(
        StreamSettings(
            fps = prefs.getInt("stream.fps", 60),
            mode = StreamMode.of(prefs.getString("stream.mode", null)),
            resolution = StreamResolution.of(prefs.getString("stream.res", null)),
            customScale = prefs.getFloat("stream.custom", 0.85f),
            adaptToNetwork = prefs.getBoolean("stream.adapt", true),
            autoFrameRate = prefs.getBoolean("stream.autoFps", true),
            lowLatency = prefs.getBoolean("stream.lowLatency", true),
        ),
    )
        private set
    var showFps by mutableStateOf(prefs.getBoolean("overlay.fps", false))
        private set
    var showLatency by mutableStateOf(prefs.getBoolean("overlay.latency", false))
        private set
    var showBitrate by mutableStateOf(prefs.getBoolean("overlay.bitrate", false))
        private set

    var theme by mutableStateOf(ThemeChoice.of(prefs.getString("theme", null)))
        private set
    var accent by mutableStateOf(AccentChoice.entries.firstOrNull { it.id == prefs.getString("accent", null) } ?: AccentChoice.ION)
        private set

    fun changeTheme(t: ThemeChoice) {
        theme = t
        prefs.edit().putString("theme", t.id).apply()
    }

    fun changeAccent(a: AccentChoice) {
        accent = a
        prefs.edit().putString("accent", a.id).apply()
    }

    fun choosePreset(preset: UiScale) {
        if (preset == UiScale.CUSTOM && scalePreset != UiScale.CUSTOM) customScale = scale
        scalePreset = preset
        prefs.edit().putString("scale.preset", preset.id).putFloat("scale.custom", customScale).apply()
    }

    fun changeCustomScale(value: Float) {
        customScale = value.coerceIn(UiScale.MIN, UiScale.MAX)
        scalePreset = UiScale.CUSTOM
        prefs.edit().putString("scale.preset", scalePreset.id).putFloat("scale.custom", customScale).apply()
    }

    fun changeStream(s: StreamSettings) {
        stream = s
        prefs.edit()
            .putInt("stream.fps", s.fps).putString("stream.mode", s.mode.id).putString("stream.res", s.resolution.id)
            .putFloat("stream.custom", s.customScale).putBoolean("stream.adapt", s.adaptToNetwork)
            .putBoolean("stream.autoFps", s.autoFrameRate).putBoolean("stream.lowLatency", s.lowLatency)
            .apply()
    }

    fun changeOverlay(fps: Boolean = showFps, latency: Boolean = showLatency, bitrate: Boolean = showBitrate) {
        showFps = fps; showLatency = latency; showBitrate = bitrate
        prefs.edit().putBoolean("overlay.fps", fps).putBoolean("overlay.latency", latency).putBoolean("overlay.bitrate", bitrate).apply()
    }
}

/** The display this context draws on (API 30+ knows it per context; older versions use the default display). */
@Suppress("DEPRECATION")
private fun Context.currentDisplay(): Display? =
    if (Build.VERSION.SDK_INT >= 30) runCatching { display }.getOrNull()
    else (getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)?.defaultDisplay

/** The highest refresh rate this phone's screen can run at its current resolution. */
fun Context.maxRefreshRate(): Int {
    val d = currentDisplay() ?: return 60
    val mode = d.mode
    return d.supportedModes
        .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
        .maxOfOrNull { it.refreshRate.roundToInt() } ?: d.refreshRate.roundToInt()
}

/**
 * Asks for the screen mode closest to [fps] at the current resolution, so a 90 or 120 frames/s
 * stream isn't shown at 60 Hz. Null restores the system's choice.
 */
fun Activity.preferRefreshRate(fps: Int?) {
    val d = currentDisplay() ?: return
    val attrs = window.attributes
    attrs.preferredDisplayModeId = if (fps == null) 0 else {
        val cur = d.mode
        d.supportedModes
            .filter { it.physicalWidth == cur.physicalWidth && it.physicalHeight == cur.physicalHeight }
            .filter { it.refreshRate >= fps - 1 }
            .minByOrNull { abs(it.refreshRate - fps) }?.modeId
            ?: d.supportedModes.filter { it.physicalWidth == cur.physicalWidth }.maxByOrNull { it.refreshRate }?.modeId ?: 0
    }
    window.attributes = attrs
}
