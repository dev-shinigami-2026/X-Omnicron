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

private val Accent = Color(0xFF7C9CFF)
private val Ok = Color(0xFF4ADE80)
private val Warn = Color(0xFFFBBF24)
private val Bad = Color(0xFFF87171)
private val Muted = Color(0xFF8B93A7)

/** Per-device permissions on a trusted device's card. Everything starts off after pairing. */
@Composable
fun FeatureRow(d: DeviceView, node: OmnicronNode, clip: ClipboardPeer?, remote: RemoteControlService, screen: ScreenShareService) {
    Column(
        Modifier.fillMaxWidth().padding(start = 42.dp, end = 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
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
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp)
                .clip(RoundedCornerShape(10.dp)).background(Color(0xFF14213D)).border(1.dp, Accent, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("${v.peerName} is showing this screen", fontWeight = FontWeight.SemiBold, color = Accent)
                Text(
                    "Since ${ago(v.since)} · ${v.fps} frames/s · ${xo.core.transfer.formatBytes(v.bytesPerSecond)}/s",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Button(onClick = { onStop(v) }, colors = ButtonDefaults.buttonColors(containerColor = Bad)) { Text("Stop and block") }
        }
    }
}

@Composable
private fun PermissionSwitch(title: String, detail: String, detailColor: Color, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp)
            Text(detail, fontSize = 11.sp, color = detailColor)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onCheckedChange = onChange, colors = XoSwitchColors())
    }
}

/** Switches that stay clearly visible when off (the default dark style nearly vanished on dark cards). */
@Composable
fun XoSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = Color(0xFF0B1020),
    checkedTrackColor = Accent,
    uncheckedThumbColor = Color(0xFFB3BACB),
    uncheckedTrackColor = Color(0xFF2A3147),
    uncheckedBorderColor = Color(0xFF8B93A7),
)

/** Shown at the top of the window, always, while another device is controlling this one. */
@Composable
fun ControlBanner(controllers: Collection<ActiveController>, onStop: (ActiveController) -> Unit) {
    for (c in controllers) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp)
                .clip(RoundedCornerShape(10.dp)).background(Color(0xFF3A2A0C)).border(1.dp, Warn, RoundedCornerShape(10.dp))
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("${c.peerName} is controlling this computer", fontWeight = FontWeight.SemiBold, color = Warn)
                Text("Mouse and keyboard input from ${c.peerName} since ${ago(c.since)}.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
            }
            Button(onClick = { onStop(c) }, colors = ButtonDefaults.buttonColors(containerColor = Bad)) { Text("Stop and block") }
        }
    }
}
