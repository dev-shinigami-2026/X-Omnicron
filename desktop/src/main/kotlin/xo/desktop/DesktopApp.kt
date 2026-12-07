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
import androidx.compose.ui.unit.em
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.NodeEvent
import xo.core.OmnicronNode
import xo.core.transfer.Direction
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferEvent
import xo.core.transfer.TransferState
import xo.core.transfer.TransferView
import xo.core.transfer.formatBytes
import xo.core.clipboard.ClipboardEvent
import xo.core.clipboard.ClipboardService
import xo.core.remote.RemoteControlService
import xo.core.screen.ScreenShareService
import xo.core.service.Feature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope

@Composable
fun DesktopApp(
    node: OmnicronNode,
    engine: TransferEngine,
    receiveFolder: ReceiveFolder,
    clipboard: ClipboardService,
    remote: RemoteControlService,
    screen: ScreenShareService,
) {
    val clipPeers by clipboard.peers.collectAsState()
    val viewers by screen.viewers.collectAsState()
    val controllers by remote.controllers.collectAsState()
    val devices by node.devices.collectAsState()
    val local by node.local.collectAsState()
    val transfers by engine.transfers.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf(0) }
    var historyVersion by remember { mutableStateOf(0) }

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
    LaunchedEffect(clipboard) {
        clipboard.events.collect { e ->
            when (e) {
                is ClipboardEvent.Received -> snackbar.showSnackbar("Clipboard from ${e.peerName} (${e.chars} characters)")
                is ClipboardEvent.Failed -> snackbar.showSnackbar(e.message)
                is ClipboardEvent.Sent -> Unit // Copying happens all the time; no message for each one.
            }
        }
    }
    LaunchedEffect(engine) {
        engine.events.collect { e ->
            when (e) {
                is TransferEvent.Incoming -> snackbar.showSnackbar("${e.peerName} wants to send ${e.title} (${formatBytes(e.totalBytes)})")
                is TransferEvent.Finished -> {
                    historyVersion++
                    val what = if (e.direction == Direction.SEND) "Sent ${e.title} to ${e.peerName}" else "Received ${e.title} from ${e.peerName}"
                    snackbar.showSnackbar(
                        when (e.state) {
                            TransferState.COMPLETED -> "$what · verified"
                            TransferState.DECLINED -> "${e.title}: declined${e.error?.let { " · $it" } ?: ""}"
                            TransferState.CANCELLED -> "${e.title}: cancelled"
                            else -> "${e.title}: failed${e.error?.let { " · $it" } ?: ""}"
                        },
                    )
                }
            }
        }
    }

    fun send(d: DeviceView, folder: Boolean) {
        if (!folder) {
            val files = pickFiles()
            if (files.isEmpty()) return
            engine.send(d.id, d.name, if (files.size == 1) files[0].name else "${files.size} files", false, describeFiles(files))
            tab = 1
            return
        }
        val dir = pickFolder("Choose a folder to send to ${d.name}") ?: return
        scope.launch {
            val items = withContext(Dispatchers.IO) { runCatching { describeFolder(dir) } }
            items.onSuccess {
                if (it.isEmpty()) {
                    snackbar.showSnackbar("${dir.name} has no files to send")
                } else {
                    engine.send(d.id, d.name, dir.name, true, it)
                    tab = 1
                }
            }.onFailure { snackbar.showSnackbar("Could not read ${dir.name}: ${it.message}") }
        }
    }

    val incoming = transfers.filter { it.state == TransferState.INCOMING }
    val running = transfers.count { !it.state.finished }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        Row(Modifier.fillMaxSize().padding(pad)) {
            Column(
                Modifier.width(380.dp).fillMaxHeight()
                    .verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 8.dp, top = 28.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Header()
                ThisDevicePanel(local, node)
                ReceivePanel(receiveFolder)
                ConnectPanel(node)
                DiagnosticsPanel(local)
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                ControlBanner(controllers.values) { c ->
                    node.setPermission(c.peerId, Feature.REMOTE_CONTROL, false)
                    remote.endControl(c.peerId, "stopped on this computer")
                }
                ViewerBanner(viewers.values) { v ->
                    node.setPermission(v.peerId, Feature.SCREEN, false)
                    screen.stopViewer(v.peerId, "stopped on this computer")
                }
                PillTabs(
                    listOf("Devices", if (running > 0) "Transfers · $running" else "Transfers", "History"),
                    tab, { tab = it },
                    Modifier.padding(start = 24.dp, top = 28.dp, bottom = 8.dp),
                )
                when (tab) {
                    0 -> DeviceList(devices, node, incoming, engine, ::send, Modifier.weight(1f)) { d -> FeatureRow(d, node, clipPeers[d.id], remote, screen) }
                    1 -> TransferList(transfers, engine, Modifier.weight(1f))
                    else -> HistoryList(engine, historyVersion, { historyVersion++ }, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ReceivePanel(receiveFolder: ReceiveFolder) {
    var folder by remember { mutableStateOf(receiveFolder.current) }
    Panel("Received files") {
        Text(folder.absolutePath, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = Xo.Ink)
        Text("Files are never overwritten: a name that exists gets a number.", style = Xo.Caption, color = Muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                pickFolder("Save received files in", folder)?.let { receiveFolder.set(it); folder = it }
            }) { Text("Change") }
            TextButton(onClick = { openFolder(folder) }) { Text("Open") }
            if (folder != receiveFolder.default) {
                TextButton(onClick = { receiveFolder.set(receiveFolder.default); folder = receiveFolder.default }) { Text("Reset") }
            }
        }
    }
}

@Composable
private fun TransferList(transfers: List<TransferView>, engine: TransferEngine, modifier: Modifier) {
    LazyColumn(modifier.padding(horizontal = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Spacer(Modifier.height(12.dp)) }
        if (transfers.isEmpty()) {
            item { EmptyHint("No transfers. Use Send files or Send folder on a connected device.") }
        } else if (transfers.any { it.state.finished }) {
            item { TextButton(onClick = { engine.clearFinished() }) { Text("Clear finished") } }
        }
        items(transfers, key = { it.id }) { TransferCard(it, engine) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun HistoryList(engine: TransferEngine, version: Int, onCleared: () -> Unit, modifier: Modifier) {
    val entries = remember(version) { runCatching { engine.history() }.getOrDefault(emptyList()) }
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(modifier.padding(horizontal = 28.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { Spacer(Modifier.height(12.dp)) }
        if (entries.isEmpty()) {
            item { EmptyHint("Finished transfers are listed here.") }
        } else {
            item { OutlinedButton(onClick = { confirm = true }) { Text("Clear history", color = Bad) } }
        }
        items(entries, key = { it.id }) { HistoryRow(it) }
        item { Spacer(Modifier.height(24.dp)) }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear transfer history?") },
            text = { Text("Removes the list of ${entries.size} finished transfers. Received files stay where they were saved.") },
            confirmButton = {
                Button(onClick = { engine.clearHistory(); confirm = false; onCleared() }, colors = dangerButtonColors()) {
                    Text("Clear")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Header() {
    Column(Modifier.padding(start = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("X Omnicron", style = Xo.Display, color = Xo.Ink)
        Text("One ecosystem. All your devices. Zero internet dependency.", style = Xo.Body, color = Muted)
    }
}

@Composable
private fun Panel(title: String, content: @Composable () -> Unit) {
    XoCard(gap = 10.dp) {
        SectionLabel(title)
        content()
    }
}

@Composable
private fun ThisDevicePanel(local: LocalState, node: OmnicronNode) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(local.name) { mutableStateOf(local.name) }
    Panel("This device") {
        if (editing) {
            XoField(draft, { draft = it }, Modifier.fillMaxWidth(), label = "Device name")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { node.setDeviceName(draft); editing = false }, enabled = draft.isNotBlank()) { Text("Save") }
                TextButton(onClick = { draft = local.name; editing = false }) { Text("Cancel") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(local.name, style = Xo.Heading, modifier = Modifier.weight(1f))
                TextButton(onClick = { editing = true }) { Text("Rename") }
            }
        }
        Text("${local.os} · ID ${local.id}", style = Xo.Caption, color = Muted)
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
        local.mdnsActive?.let { on ->
            StatusLine(if (on && local.mdnsError == null) Ok else Warn, if (on) "mDNS discovery active" else "mDNS discovery unavailable")
            local.mdnsError?.let { Text(it, color = Warn, fontSize = 12.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Allow new pairing requests", style = Xo.Emphasis)
                Text("Trusted devices can always connect", style = Xo.Caption, color = Muted)
            }
            Switch(local.acceptNewPairings, onCheckedChange = { node.setAcceptNewPairings(it) }, colors = XoSwitchColors())
        }
    }
}

@Composable
private fun ConnectPanel(node: OmnicronNode) {
    var address by remember { mutableStateOf("") }
    Panel("Connect manually") {
        Text("Use the IP address shown on the other device.", style = Xo.Caption, color = Muted)
        XoField(address, { address = it }, Modifier.fillMaxWidth(), placeholder = "192.168.1.20 or 192.168.1.20:47821")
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
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(ni.kind, style = Xo.Emphasis)
                Text(ni.addresses.joinToString(), fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = Xo.Ink)
                Text(ni.displayName, style = Xo.Caption, color = Muted)
            }
        }
        Text(
            "Not seeing your devices? Both must be on the same local network or hotspot. On Windows, allow X Omnicron " +
                "through the firewall and set the Wi-Fi profile to Private. No internet connection is used or needed.",
            style = Xo.Caption, color = Muted,
        )
    }
}

@Composable
private fun StatusLine(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Dot(color)
        Spacer(Modifier.width(8.dp))
        Text(text, style = Xo.Body.copy(fontSize = 14.sp))
    }
}

@Composable
private fun Dot(color: Color, size: Int = 9) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

// ---------------------------------------------------------------- device list

@Composable
private fun DeviceList(
    devices: List<DeviceView>,
    node: OmnicronNode,
    incoming: List<TransferView>,
    engine: TransferEngine,
    onSend: (DeviceView, Boolean) -> Unit,
    modifier: Modifier,
    featureRow: @Composable (DeviceView) -> Unit,
) {
    val pairing = devices.filter { it.status == DeviceStatus.PAIRING }
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED }
    val connecting = devices.filter { it.status == DeviceStatus.CONNECTING }
    val disconnected = devices.filter { it.status == DeviceStatus.DISCONNECTED }
    val available = devices.filter { it.status == DeviceStatus.AVAILABLE }

    var renameTarget by remember { mutableStateOf<DeviceView?>(null) }
    var revokeTarget by remember { mutableStateOf<DeviceView?>(null) }

    LazyColumn(modifier.padding(horizontal = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Spacer(Modifier.height(16.dp)) }
        if (incoming.isNotEmpty()) {
            item { SectionTitle("Incoming files", incoming.size) }
            items(incoming, key = { "x" + it.id }) { TransferCard(it, engine) }
        }
        if (pairing.isNotEmpty()) {
            item { SectionTitle("Pairing requests", pairing.size) }
            items(pairing, key = { "p" + it.id }) { PairingCard(it, node) }
        }
        item { SectionTitle("Connected", connected.size + connecting.size) }
        if (connected.isEmpty() && connecting.isEmpty()) item { EmptyHint("No devices connected yet.") }
        items(connecting, key = { "c" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }, onSend, featureRow) }
        items(connected, key = { "k" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }, onSend, featureRow) }

        item { SectionTitle("Trusted · disconnected", disconnected.size) }
        if (disconnected.isEmpty()) item { EmptyHint("Paired devices that aren't connected appear here.") }
        items(disconnected, key = { "d" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }, onSend, featureRow) }

        item { SectionTitle("Available nearby", available.size) }
        if (available.isEmpty()) {
            item {
                EmptyHint(
                    "Searching the local network… Open X Omnicron on your phone or another computer on the same Wi-Fi or hotspot.",
                    searching = true,
                )
            }
        }
        items(available, key = { "a" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }, onSend, featureRow) }
        item { Spacer(Modifier.height(24.dp)) }
    }

    renameTarget?.let { d ->
        var alias by remember(d.id) { mutableStateOf(d.alias ?: "") }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${d.reportedName}") },
            text = {
                Column {
                    Text("This name is only used on this computer. Leave empty to use the device's own name.", style = Xo.Caption, color = Muted)
                    Spacer(Modifier.height(12.dp))
                    XoField(alias, { alias = it }, Modifier.fillMaxWidth())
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
                    colors = dangerButtonColors(),
                ) { Text("Remove device") }
            },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Row(Modifier.padding(top = 20.dp, bottom = 2.dp), verticalAlignment = Alignment.Bottom) {
        Text(title, style = Xo.Heading)
        Spacer(Modifier.width(10.dp))
        Text("$count", style = Xo.Heading, color = Xo.Faint)
    }
}

@Composable
private fun EmptyHint(text: String, searching: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        if (searching) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Muted)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = Muted, style = Xo.Body.copy(fontSize = 14.sp))
    }
}

@Composable
private fun PairingCard(d: DeviceView, node: OmnicronNode) {
    XoCard {
        Badge(if (d.incoming) "Pairing request" else "Pairing")
        Text(
            if (d.incoming) "${d.name} wants to pair with this computer" else "Pairing with ${d.name}",
            style = Xo.Heading,
        )
        Text("${d.os} · ${d.host ?: ""} · ID ${d.id}", style = Xo.Caption, color = Muted)
        Text("Check that the other device shows the same code:", style = Xo.Body)
        Text(
            d.pairingCode?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "------",
            style = Xo.Display.copy(fontSize = 64.sp, lineHeight = 64.sp, letterSpacing = 0.04.em), color = Xo.Ink,
        )
        when {
            d.localAccepted && !d.remoteAccepted -> Text("Confirmed here. Waiting for confirmation on ${d.name}…", color = Warn, style = Xo.Body)
            !d.localAccepted && d.remoteAccepted -> Text("${d.name} has confirmed. Confirm here if the codes match.", color = Ok, style = Xo.Body)
            else -> Unit
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { node.acceptPairing(d.id) }, enabled = !d.localAccepted) { Text("Codes match · Pair") }
            OutlinedButton(onClick = { node.rejectPairing(d.id) }) { Text("Reject") }
        }
    }
}

@Composable
private fun DeviceCard(
    d: DeviceView,
    node: OmnicronNode,
    onRename: () -> Unit,
    onRevoke: () -> Unit,
    onSend: (DeviceView, Boolean) -> Unit,
    featureRow: @Composable (DeviceView) -> Unit,
) {
    XoCard(gap = 0.dp) {
        // Name and details first, at full width; the actions wrap underneath so nothing gets squeezed.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(statusColor(d), 12)
            Spacer(Modifier.width(14.dp))
            Text(d.name, style = Xo.Heading)
            if (d.alias != null) Text("  ${d.reportedName}", style = Xo.Caption, color = Muted)
            Spacer(Modifier.weight(1f))
            if (d.status == DeviceStatus.CONNECTING) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Xo.Ink)
        }
        Column(Modifier.padding(start = 26.dp, top = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                listOfNotNull(d.os, d.host?.let { h -> d.port?.let { "$h:$it" } ?: h }).joinToString(" · "),
                style = Xo.Caption, color = Muted,
            )
            Text(statusText(d), style = Xo.Caption, color = statusColor(d).let { if (it == Xo.Faint) Muted else it })
            d.security?.takeIf { d.status == DeviceStatus.CONNECTED }?.let { Text("Encrypted · $it", style = Xo.Caption, color = Muted) }
            d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Text(it, style = Xo.Caption, color = Bad) }
        }
        androidx.compose.foundation.layout.FlowRow(
            Modifier.padding(start = 26.dp, top = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (d.status) {
                DeviceStatus.CONNECTED -> {
                    Button(onClick = { onSend(d, false) }) { Text("Send files") }
                    OutlinedButton(onClick = { onSend(d, true) }) { Text("Send folder") }
                    OutlinedButton(onClick = { node.disconnect(d.id) }) { Text("Disconnect") }
                    TextButton(onClick = onRename) { Text("Rename") }
                    TextButton(onClick = onRevoke) { Text("Remove", color = Bad) }
                }
                DeviceStatus.DISCONNECTED -> {
                    Button(onClick = { node.connectToDevice(d.id) }, enabled = d.canConnect) { Text("Reconnect") }
                    TextButton(onClick = onRename) { Text("Rename") }
                    TextButton(onClick = onRevoke) { Text("Remove", color = Bad) }
                }
                DeviceStatus.AVAILABLE -> Button(onClick = { node.connectToDevice(d.id) }) { Text("Pair") }
                DeviceStatus.CONNECTING, DeviceStatus.PAIRING -> Unit
            }
        }
        if (d.trusted && d.status != DeviceStatus.PAIRING) featureRow(d)
    }
}

private fun statusColor(d: DeviceView): Color = when (d.status) {
    DeviceStatus.CONNECTED -> Ok
    DeviceStatus.PAIRING, DeviceStatus.CONNECTING -> Warn
    DeviceStatus.DISCONNECTED -> if (d.nearby) Accent else Xo.Faint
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
