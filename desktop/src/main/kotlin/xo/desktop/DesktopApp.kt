package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.NodeEvent
import xo.core.OmnicronNode

private val Accent = Color(0xFF7C9CFF)
private val Ok = Color(0xFF4ADE80)
private val Warn = Color(0xFFFBBF24)
private val Bad = Color(0xFFF87171)
private val Muted = Color(0xFF8B93A7)

private val XoColors: ColorScheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0B1020),
    background = Color(0xFF0B0E16),
    surface = Color(0xFF121726),
    surfaceVariant = Color(0xFF1A2033),
    onSurface = Color(0xFFE6E9F2),
    onSurfaceVariant = Color(0xFFB3BACB),
    outline = Color(0xFF2A3147),
    error = Bad,
)

@Composable
fun XoTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = XoColors, content = content)

@Composable
fun DesktopApp(node: OmnicronNode) {
    val devices by node.devices.collectAsState()
    val local by node.local.collectAsState()
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(node) {
        node.events.collect { e ->
            when (e) {
                is NodeEvent.Info -> snackbar.showSnackbar(e.message)
                is NodeEvent.Error -> snackbar.showSnackbar("Error: ${e.message}")
                is NodeEvent.Paired -> snackbar.showSnackbar("Paired with ${e.name}")
                is NodeEvent.PairingRequest -> Unit // Shown as a card at the top of the device list.
            }
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        Row(Modifier.fillMaxSize().padding(pad)) {
            Column(
                Modifier.width(360.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surface)
                    .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Header()
                ThisDevicePanel(local, node)
                ConnectPanel(node)
                DiagnosticsPanel(local)
            }
            DeviceList(devices, node, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

@Composable
private fun Header() {
    Column {
        Text("X Omnicron", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Accent)
        Text("One Ecosystem. All Your Devices. Zero Internet Dependency.", fontSize = 12.sp, color = Muted)
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Muted, letterSpacing = 1.sp)
        content()
    }
}

@Composable
private fun ThisDevicePanel(local: LocalState, node: OmnicronNode) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(local.name) { mutableStateOf(local.name) }
    Panel("This device") {
        if (editing) {
            OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Device name") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { node.setDeviceName(draft); editing = false }, enabled = draft.isNotBlank()) { Text("Save") }
                TextButton(onClick = { draft = local.name; editing = false }) { Text("Cancel") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(local.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                TextButton(onClick = { editing = true }) { Text("Rename") }
            }
        }
        Text(local.os, color = Muted, fontSize = 13.sp)
        Text("ID ${local.id}", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Muted)
        StatusLine(
            if (local.listening) Ok else Bad,
            if (local.listening) "Listening on port ${local.port}" else "Not accepting connections",
        )
        local.listenError?.let { Text(it, color = Warn, fontSize = 12.sp) }
        StatusLine(
            if (local.discoveryActive && local.discoveryError == null) Ok else Warn,
            if (local.discoveryActive) "Discovery active (UDP ${local.discoveryPort})" else "Discovery unavailable",
        )
        local.discoveryError?.let { Text(it, color = Warn, fontSize = 12.sp) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Allow new pairing requests", fontSize = 14.sp)
                Text("Trusted devices can always connect", fontSize = 11.sp, color = Muted)
            }
            Switch(local.acceptNewPairings, onCheckedChange = { node.setAcceptNewPairings(it) })
        }
    }
}

@Composable
private fun ConnectPanel(node: OmnicronNode) {
    var address by remember { mutableStateOf("") }
    Panel("Connect manually") {
        Text("Use the IP address shown on the other device.", fontSize = 12.sp, color = Muted)
        OutlinedTextField(
            address, { address = it }, singleLine = true,
            placeholder = { Text("192.168.1.20 or 192.168.1.20:47821") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { node.connectToAddress(address) }, enabled = address.isNotBlank()) { Text("Connect") }
            OutlinedButton(onClick = { node.scan() }) { Text("Scan network") }
        }
    }
}

@Composable
private fun DiagnosticsPanel(local: LocalState) {
    Panel("Network & diagnostics") {
        if (local.interfaces.isEmpty()) {
            Text(
                "No active network interface. Join the same Wi-Fi as your other device, turn on a hotspot, or connect via USB.",
                color = Warn, fontSize = 12.sp,
            )
        }
        local.interfaces.forEach { ni ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp),
            ) {
                Text(ni.kind, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(ni.addresses.joinToString(), fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Accent)
                Text(ni.displayName, fontSize = 11.sp, color = Muted)
            }
        }
        Text(
            "Not seeing your devices? Both must be on the same local network or hotspot. On Windows, allow X Omnicron " +
                "through the firewall and set the Wi-Fi profile to Private. No internet connection is used or needed.",
            fontSize = 11.sp, color = Muted,
        )
    }
}

@Composable
private fun StatusLine(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color)
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp)
    }
}

@Composable
private fun Dot(color: Color, size: Int = 9) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

// ---------------------------------------------------------------- device list

@Composable
private fun DeviceList(devices: List<DeviceView>, node: OmnicronNode, modifier: Modifier) {
    val pairing = devices.filter { it.status == DeviceStatus.PAIRING }
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED }
    val connecting = devices.filter { it.status == DeviceStatus.CONNECTING }
    val disconnected = devices.filter { it.status == DeviceStatus.DISCONNECTED }
    val available = devices.filter { it.status == DeviceStatus.AVAILABLE }

    var renameTarget by remember { mutableStateOf<DeviceView?>(null) }
    var revokeTarget by remember { mutableStateOf<DeviceView?>(null) }

    LazyColumn(modifier.padding(horizontal = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Spacer(Modifier.height(16.dp)) }
        if (pairing.isNotEmpty()) {
            item { SectionTitle("Pairing requests", pairing.size) }
            items(pairing, key = { "p" + it.id }) { PairingCard(it, node) }
        }
        item { SectionTitle("Connected", connected.size + connecting.size) }
        if (connected.isEmpty() && connecting.isEmpty()) item { EmptyHint("No devices connected yet.") }
        items(connecting, key = { "c" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }
        items(connected, key = { "k" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }

        item { SectionTitle("Trusted · disconnected", disconnected.size) }
        if (disconnected.isEmpty()) item { EmptyHint("Paired devices that aren't connected appear here.") }
        items(disconnected, key = { "d" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }

        item { SectionTitle("Available nearby", available.size) }
        if (available.isEmpty()) {
            item {
                EmptyHint(
                    "Searching the local network… Open X Omnicron on your phone or another computer on the same Wi-Fi or hotspot.",
                    searching = true,
                )
            }
        }
        items(available, key = { "a" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }
        item { Spacer(Modifier.height(24.dp)) }
    }

    renameTarget?.let { d ->
        var alias by remember(d.id) { mutableStateOf(d.alias ?: "") }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${d.reportedName}") },
            text = {
                Column {
                    Text("This name is only used on this computer. Leave empty to use the device's own name.", fontSize = 13.sp, color = Muted)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(alias, { alias = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { Button(onClick = { node.setAlias(d.id, alias); renameTarget = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }
    revokeTarget?.let { d ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null },
            title = { Text("Remove ${d.name}?") },
            text = {
                Text(
                    "${d.name} will be disconnected and removed from your trusted devices. " +
                        "It will need to pair again (with a new code) before it can connect.",
                )
            },
            confirmButton = {
                Button(
                    onClick = { node.revoke(d.id); revokeTarget = null },
                    colors = ButtonDefaults.buttonColors(containerColor = Bad),
                ) { Text("Remove device") }
            },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(8.dp))
        Text("$count", fontSize = 13.sp, color = Muted)
    }
}

@Composable
private fun EmptyHint(text: String, searching: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        if (searching) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Muted)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun PairingCard(d: DeviceView, node: OmnicronNode) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1C2440)),
        modifier = Modifier.fillMaxWidth().border(1.dp, Accent, RoundedCornerShape(12.dp)),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                if (d.incoming) "${d.name} wants to pair with this computer" else "Pairing with ${d.name}",
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
            Text("${d.os} · ${d.host ?: ""} · ID ${d.id}", fontSize = 12.sp, color = Muted)
            Text("Check that the other device shows the same code:", fontSize = 13.sp)
            Text(
                d.pairingCode?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "------",
                fontFamily = FontFamily.Monospace, fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Accent,
            )
            when {
                d.localAccepted && !d.remoteAccepted -> Text("Confirmed here. Waiting for confirmation on ${d.name}…", color = Warn, fontSize = 13.sp)
                !d.localAccepted && d.remoteAccepted -> Text("${d.name} has confirmed. Confirm here if the codes match.", color = Ok, fontSize = 13.sp)
                else -> Unit
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { node.acceptPairing(d.id) }, enabled = !d.localAccepted) { Text("Codes match · Pair") }
                OutlinedButton(onClick = { node.rejectPairing(d.id) }) { Text("Reject") }
            }
        }
    }
}

@Composable
private fun DeviceCard(d: DeviceView, node: OmnicronNode, onRename: () -> Unit, onRevoke: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Dot(statusColor(d), 12)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    if (d.alias != null) Text("  (${d.reportedName})", fontSize = 12.sp, color = Muted)
                }
                Text(
                    listOfNotNull(d.os, d.host?.let { h -> d.port?.let { "$h:$it" } ?: h }).joinToString(" · "),
                    fontSize = 12.sp, color = Muted,
                )
                Text(statusText(d), fontSize = 12.sp, color = statusColor(d))
                d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Text(it, fontSize = 12.sp, color = Bad) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                when (d.status) {
                    DeviceStatus.CONNECTED -> {
                        OutlinedButton(onClick = { node.disconnect(d.id) }) { Text("Disconnect") }
                        TextButton(onClick = onRename) { Text("Rename") }
                        TextButton(onClick = onRevoke) { Text("Remove", color = Bad) }
                    }
                    DeviceStatus.CONNECTING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    DeviceStatus.DISCONNECTED -> {
                        Button(onClick = { node.connectToDevice(d.id) }, enabled = d.canConnect) { Text("Reconnect") }
                        TextButton(onClick = onRename) { Text("Rename") }
                        TextButton(onClick = onRevoke) { Text("Remove", color = Bad) }
                    }
                    DeviceStatus.AVAILABLE -> Button(onClick = { node.connectToDevice(d.id) }) { Text("Pair") }
                    DeviceStatus.PAIRING -> Unit
                }
            }
        }
    }
}

private fun statusColor(d: DeviceView): Color = when (d.status) {
    DeviceStatus.CONNECTED -> Ok
    DeviceStatus.PAIRING, DeviceStatus.CONNECTING -> Warn
    DeviceStatus.DISCONNECTED -> if (d.nearby) Accent else Muted
    DeviceStatus.AVAILABLE -> Accent
}

private fun statusText(d: DeviceView): String = when (d.status) {
    DeviceStatus.CONNECTED -> buildString {
        append("Connected")
        d.connectionMethod?.let { append(" via $it") }
        d.quality?.let { q -> append(" · ${q.label}") }
        d.rttMs?.let { append(" ($it ms)") }
    }
    DeviceStatus.CONNECTING -> "Connecting…"
    DeviceStatus.PAIRING -> "Waiting for pairing confirmation"
    DeviceStatus.DISCONNECTED -> {
        val seen = d.lastSeen
        when {
            d.nearby -> "Disconnected · nearby"
            seen != null -> "Disconnected · last seen ${ago(seen)}"
            else -> "Disconnected"
        }
    }
    DeviceStatus.AVAILABLE -> "Available · not paired"
}

internal fun ago(time: Long): String {
    val s = (System.currentTimeMillis() - time) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}
