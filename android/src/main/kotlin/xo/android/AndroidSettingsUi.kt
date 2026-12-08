package xo.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import xo.core.UiScale
import xo.core.AccentChoice
import xo.core.APP_VERSION
import xo.core.OmnicronNode
import xo.core.ThemeChoice
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xo.core.screen.ScreenTarget
import xo.core.screen.StreamMode
import xo.core.screen.StreamResolution
import xo.core.screen.StreamSettings
import kotlin.math.roundToInt

/** The frame rate actually used: the chosen one, or the highest offered below it. */
fun effectiveFps(wanted: Int, offered: List<Int>): Int = offered.lastOrNull { it <= wanted } ?: offered.first()

/** What limits the frame rate between a computer's display and this phone's screen. */
class FrameRateLimit(val capture: Int?, val displayHz: Int?, val phoneHz: Int) {
    val max: Int get() = listOfNotNull(capture, displayHz, phoneHz).min()
    val offered: List<Int> get() = StreamSettings.supportedFrameRates(max, max)
    val note: String
        get() = buildString {
            append("Offered up to ${offered.last()} frames/s: ")
            val parts = listOfNotNull(
                capture?.let { "the computer captures up to $it" },
                displayHz?.let { "its display runs at $it Hz" },
                "this screen refreshes at up to $phoneHz Hz",
            )
            append(parts.joinToString(", "))
            append(".")
            if (capture == null) append(" A connected computer may offer less.")
        }

    companion object {
        fun of(target: ScreenTarget?, displayHz: Int?, phoneHz: Int) = FrameRateLimit(target?.maxFps, displayHz, phoneHz)
    }
}

/**
 * The second-monitor choices, used both in Settings and in the panel inside the viewer
 * (where every change applies to the running stream at once).
 */
@Composable
fun StreamSettingsControls(
    stream: StreamSettings,
    limit: FrameRateLimit,
    method: String?,
    settings: AndroidSettings,
    onChange: (StreamSettings) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Choice("Frame rate", limit.note) {
            ChoiceChips(limit.offered, effectiveFps(stream.fps, limit.offered), { "$it fps" }, { onChange(stream.copy(fps = it)) })
        }
        Choice(
            "Resolution",
            when (stream.resolution) {
                StreamResolution.AUTO -> if (stream.adaptToNetwork) "Full size while the connection keeps up; smaller steps when it gets busy." else "Full size (network adaptation is off)."
                StreamResolution.CUSTOM -> "${(stream.customScale * 100).roundToInt()}% of the computer's display."
                else -> "${(stream.resolution.scale * 100).roundToInt()}% of the computer's display, always."
            },
        ) {
            ChoiceChips(StreamResolution.entries, stream.resolution, { it.label }, { onChange(stream.copy(resolution = it)) })
            if (stream.resolution == StreamResolution.CUSTOM) {
                var draft by remember(stream.customScale) { mutableFloatStateOf(stream.customScale) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Slider(
                        draft, { draft = it }, Modifier.weight(1f),
                        valueRange = StreamSettings.MIN_CUSTOM_SCALE..1f, steps = 14,
                        onValueChangeFinished = { onChange(stream.copy(customScale = draft)) },
                        colors = xoSliderColors(),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text("${(draft * 100).roundToInt()}%", style = Xo.Title, modifier = Modifier.widthIn(min = 56.dp))
                }
            }
        }
        Choice(
            "Streaming quality",
            when (stream.mode) {
                StreamMode.PERFORMANCE -> "Smoothest motion and least data; text is softer."
                StreamMode.BALANCED -> "Sharp text with smooth motion on most networks."
                StreamMode.QUALITY -> "Sharpest picture; needs a fast connection."
            },
        ) {
            ChoiceChips(StreamMode.entries, stream.mode, { it.label }, { onChange(stream.copy(mode = it)) })
        }
        SettingSwitch(
            "Automatic optimisation",
            "Lowers the frame rate when the computer can't capture and encode in time, so motion stays even.",
            stream.autoFrameRate, { onChange(stream.copy(autoFrameRate = it)) },
        )
        SettingSwitch(
            "Network adaptation",
            "Lowers quality, then resolution, as soon as frames start queueing on the network, and raises them again when it clears.",
            stream.adaptToNetwork, { onChange(stream.copy(adaptToNetwork = it)) },
        )
        SettingSwitch(
            "Low-latency mode",
            "Keeps only two or three frames on the way, so the picture never falls far behind your touch.",
            stream.lowLatency, { onChange(stream.copy(lowLatency = it)) },
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("Hardware acceleration", style = Xo.Emphasis)
            Text(
                (method?.let { "Capture on the computer: $it. " } ?: "") +
                    "Turned on or off on the computer, in Settings · Screen sharing. This phone draws with its graphics processor.",
                style = Xo.Caption, color = Muted,
            )
        }
        HorizontalDivider(color = Xo.Border)
        SectionLabel("On-screen statistics")
        SettingSwitch("Show frame rate", "Frames drawn on this phone each second.", settings.showFps, { settings.changeOverlay(fps = it) })
        SettingSwitch(
            "Show latency",
            "Time from capture on the computer until this phone has drawn the frame and said so.",
            settings.showLatency, { settings.changeOverlay(latency = it) },
        )
        SettingSwitch("Show bitrate", "Picture data received each second.", settings.showBitrate, { settings.changeOverlay(bitrate = it) })
    }
}

@Composable
private fun Choice(title: String, detail: String?, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = Xo.Emphasis)
        content()
        if (detail != null) Text(detail, style = Xo.Caption, color = Muted)
    }
}

/** Settings, opened from the gear in the header: appearance and the second-monitor defaults. */
@Composable
fun SettingsScreen(settings: AndroidSettings, screens: Collection<ScreenTarget>, node: OmnicronNode, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val local by node.local.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val phoneHz = remember { context.maxRefreshRate() }
    // The best any connected computer offers; each stream is still limited by its own display.
    val best = screens.filter { it.usable }.maxByOrNull { t -> minOf(t.maxFps, t.displays.maxOf { it.refreshHz }) }
    val limit = FrameRateLimit.of(best, best?.displays?.maxOf { it.refreshHz }, phoneHz)

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState())
                .wrapContentWidth().widthIn(max = 760.dp).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack, icon = XoIcons.Back) { Text("Back") }
            }
            Text("Settings", style = Xo.Display)
            GroupTitle("Appearance", null, Modifier.padding(top = 8.dp))
            XoCard(padding = 20.dp, gap = 14.dp) {
                Text("Theme", style = Xo.Title)
                ChoiceChips(ThemeChoice.entries, settings.theme, { it.label }, settings::changeTheme)
                Text(
                    if (settings.theme == ThemeChoice.SYSTEM) "Follows Android's dark theme setting." else "Always ${settings.theme.label.lowercase()}, whatever Android uses.",
                    style = Xo.Caption, color = Muted,
                )
                Text("Accent colour", style = Xo.Title, modifier = Modifier.padding(top = 6.dp))
                ChoiceChips(AccentChoice.entries, settings.accent, { it.label }, settings::changeAccent, swatch = { androidx.compose.ui.graphics.Color(it.fill) })
                Text("Changes apply at once to every screen, so this page is the preview.", style = Xo.Caption, color = Muted)
            }
            XoCard(padding = 20.dp, gap = 14.dp) {
                Text("Interface scaling", style = Xo.Title)
                Text(
                    "Makes X Omnicron's text, icons, buttons, cards and spacing larger or smaller together. " +
                        "Android's own display and font size are not changed.",
                    style = Xo.Caption, color = Muted,
                )
                ChoiceChips(
                    UiScale.entries, settings.scalePreset,
                    { if (it == UiScale.CUSTOM) "Custom" else "${it.label} · ${(it.scale * 100).roundToInt()}%" },
                    settings::choosePreset,
                )
                if (settings.scalePreset == UiScale.CUSTOM) {
                    // Applied when released: rescaling while dragging would move the slider under the finger.
                    var draft by remember { mutableFloatStateOf(settings.customScale) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Slider(
                            draft, { draft = it }, Modifier.weight(1f),
                            valueRange = UiScale.MIN..UiScale.MAX,
                            steps = ((UiScale.MAX - UiScale.MIN) / 0.05f).roundToInt() - 1,
                            onValueChangeFinished = { settings.changeCustomScale(draft) },
                            colors = xoSliderColors(),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text("${(draft * 100).roundToInt()}%", style = Xo.Title, modifier = Modifier.widthIn(min = 56.dp))
                    }
                    SectionLabel("Preview at ${(draft * 100).roundToInt()}%")
                    val d = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(d.density * draft / settings.scale, d.fontScale)) {
                        ScalePreview()
                    }
                }
            }
            GroupTitle("Second monitor", null, Modifier.padding(top = 8.dp))
            XoCard(padding = 20.dp, gap = 14.dp) {
                Text(
                    "Used whenever this phone shows a computer's screen. You can also change them while viewing, from the settings button at the top.",
                    style = Xo.Caption, color = Muted,
                )
                StreamSettingsControls(settings.stream, limit, best?.method, settings, settings::changeStream)
            }
            GroupTitle("Privacy", null, Modifier.padding(top = 8.dp))
            XoCard(padding = 20.dp, gap = 14.dp) {
                SettingSwitch(
                    "Share this phone's details",
                    "Model, Android version, memory, screen and X Omnicron version, sent only to trusted devices so they can show it. Off: they see only the name and \"Android\".",
                    local.shareDetails, { node.setShareDetails(it) },
                )
                SettingSwitch(
                    "Allow new pairing requests",
                    if (local.passwordEnabled) "New devices also need your connection password (Security)." else "Trusted devices can always connect. Add a connection password in Security.",
                    local.acceptNewPairings, { node.setAcceptNewPairings(it) },
                )
            }
            GroupTitle("About", null, Modifier.padding(top = 8.dp))
            XoCard(padding = 20.dp, gap = 4.dp) {
                InfoRow("Version", APP_VERSION)
                InfoRow("Device ID", local.id, mono = true)
                InfoRow("Network", "Works offline: local Wi-Fi, hotspot or USB cable. No account, no internet.")
                Text(
                    "Installers for every system are on the project's GitHub Releases page. A computer running X Omnicron can also send the Android installer to this phone (its Settings · About and downloads), without internet.",
                    style = Xo.Caption, color = Muted, modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** A device row in miniature, drawn at the size being chosen. */
@Composable
private fun ScalePreview() {
    Row(
        Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Canvas).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(XoIcons.Laptop, Ok)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("Device name", style = Xo.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Secondary text", style = Xo.Caption, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
