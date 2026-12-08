package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.OmnicronNode
import xo.core.clipboard.ClipboardPeer
import xo.core.remote.ActiveController
import xo.core.remote.RemoteControlService
import xo.core.screen.ActiveViewer
import xo.core.screen.ScreenShareService
import xo.core.service.Feature


/** Shown at the top of the window while another device shows this computer's screen. */
@Composable
fun ViewerBanner(viewers: Collection<ActiveViewer>, onStop: (ActiveViewer) -> Unit) {
    for (v in viewers) {
        LiveBanner(
            badge = "Screen", badgeColor = Accent,
            title = "${v.peerName} is showing this screen",
            detail = buildString {
                append("Since ${ago(v.since)} · ${v.fps} frames/s · ${xo.core.transfer.formatBytes(v.bytesPerSecond)}/s")
                if (v.latencyMs > 0) append(" · ${v.latencyMs} ms latency")
            },
        ) { onStop(v) }
    }
}

/** Shown at the top of the window, always, while another device is controlling this one. */
@Composable
fun ControlBanner(controllers: Collection<ActiveController>, onStop: (ActiveController) -> Unit) {
    for (c in controllers) {
        LiveBanner(
            badge = "Remote control", badgeColor = Warn,
            title = "${c.peerName} is controlling this computer",
            detail = "Mouse and keyboard input from ${c.peerName} since ${ago(c.since)}.",
        ) { onStop(c) }
    }
}

/** A black pill-cornered strip at the top of the window for anything another device is doing here right now. */
@Composable
private fun LiveBanner(badge: String, badgeColor: Color, badgeText: Color = Xo.Ink, title: String, detail: String, onStop: () -> Unit) {
    // Wraps the button under the text when the window is narrow, so nothing is squeezed or clipped.
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp)
            .clip(Xo.Card).background(Xo.Surface).border(1.dp, badgeColor.copy(alpha = 0.5f), Xo.Card).padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).widthIn(min = 260.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge(badge, badgeColor, badgeText)
            Text(title, style = Xo.Title)
            Text(detail, style = Xo.Caption, color = Muted)
        }
        Button(onClick = onStop, colors = dangerButtonColors(), icon = XoIcons.Close) { Text("Stop and block") }
    }
}
