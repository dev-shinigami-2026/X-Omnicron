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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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


/** Per-device permissions on a trusted device's card. Everything starts off after pairing. */
@Composable
fun FeatureRow(d: DeviceView, node: OmnicronNode, clip: ClipboardPeer?, remote: RemoteControlService, screen: ScreenShareService) {
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        androidx.compose.material3.HorizontalDivider(color = Xo.Border)
        val clipOn = Feature.CLIPBOARD in d.permissions
        PermissionSwitch(
            title = "Share clipboard with ${d.name}",
            detail = when {
                !clipOn -> "Off. Copied text stays on this computer."
                d.status != DeviceStatus.CONNECTED -> "On. Works when ${d.name} is connected."
                clip?.enabledThere == false -> "On here. Waiting for ${d.name} to turn it on too."
                clip?.active == true -> buildString {
                    append("Active: text you copy on either device appears on the other.")
                    clip.lastReceivedAt?.let { append(" Last received ${ago(it)}.") }
                }
                else -> "On."
            },
            detailColor = if (clipOn && clip?.active == true) Ok else Muted,
            checked = clipOn,
            onChange = { node.setPermission(d.id, Feature.CLIPBOARD, it) },
        )
        if (remote.canBeControlled) {
            val rcOn = Feature.REMOTE_CONTROL in d.permissions
            PermissionSwitch(
                title = "Allow ${d.name} to control this computer",
                detail = if (rcOn) "On. ${d.name} can move the mouse, click and type here. This window shows a banner whenever it does." else "Off. ${d.name} can't send mouse or keyboard input.",
                detailColor = if (rcOn) Warn else Muted,
                checked = rcOn,
                onChange = { node.setPermission(d.id, Feature.REMOTE_CONTROL, it) },
            )
        }
        if (screen.canShare) {
            val scOn = Feature.SCREEN in d.permissions
            PermissionSwitch(
                title = "Let ${d.name} see this screen",
                detail = if (scOn) {
                    "On. ${d.name} can show this computer's displays (second monitor). This window lists it while it watches."
                } else {
                    "Off. ${d.name} can't see this screen."
                },
                detailColor = if (scOn) Warn else Muted,
                checked = scOn,
                onChange = { node.setPermission(d.id, Feature.SCREEN, it) },
            )
        }
    }
}

/** Shown at the top of the window while another device shows this computer's screen. */
@Composable
fun ViewerBanner(viewers: Collection<ActiveViewer>, onStop: (ActiveViewer) -> Unit) {
    for (v in viewers) {
        LiveBanner(
            badge = "Screen", badgeColor = Accent,
            title = "${v.peerName} is showing this screen",
            detail = "Since ${ago(v.since)} · ${v.fps} frames/s · ${xo.core.transfer.formatBytes(v.bytesPerSecond)}/s",
        ) { onStop(v) }
    }
}

@Composable
private fun PermissionSwitch(title: String, detail: String, detailColor: Color, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = Xo.Emphasis)
            Text(detail, style = Xo.Caption, color = detailColor)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked, onCheckedChange = onChange, colors = XoSwitchColors())
    }
}

/** Shown at the top of the window, always, while another device is controlling this one. */
@Composable
fun ControlBanner(controllers: Collection<ActiveController>, onStop: (ActiveController) -> Unit) {
    for (c in controllers) {
        LiveBanner(
            badge = "Remote control", badgeColor = Warn, badgeText = Xo.Canvas,
            title = "${c.peerName} is controlling this computer",
            detail = "Mouse and keyboard input from ${c.peerName} since ${ago(c.since)}.",
        ) { onStop(c) }
    }
}

/** A black pill-cornered strip at the top of the window for anything another device is doing here right now. */
@Composable
private fun LiveBanner(badge: String, badgeColor: Color, badgeText: Color = Xo.Ink, title: String, detail: String, onStop: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp)
            .clip(Xo.Card).background(Xo.Surface).padding(horizontal = 24.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge(badge, badgeColor, badgeText)
            Text(title, style = Xo.Title)
            Text(detail, style = Xo.Caption, color = Muted)
        }
        Spacer(Modifier.width(16.dp))
        Button(onClick = onStop, colors = dangerButtonColors()) { Text("Stop and block") }
    }
}
