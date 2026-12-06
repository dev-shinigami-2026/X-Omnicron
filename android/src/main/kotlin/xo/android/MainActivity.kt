package xo.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

private val XoColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0B1020),
    background = Color(0xFF0B0E16),
    surface = Color(0xFF121726),
    surfaceVariant = Color(0xFF1A2033),
    onSurface = Color(0xFFE6E9F2),
    outline = Color(0xFF2A3147),
    error = Bad,
)

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        startService()
        val app = application as XoApp
        setContent {
            MaterialTheme(colorScheme = XoColors) {
                val node by app.node.collectAsStateWithLifecycle()
                val current = node
                if (current == null) {
                    StoppedScreen(onStart = ::startService)
                } else {
                    PhoneApp(current, onStop = ::stopService)
                }
            }
        }
    }

    private fun startService() {
        ContextCompat.startForegroundService(this, Intent(this, NodeService::class.java))
    }

    private fun stopService() {
        startService(Intent(this, NodeService::class.java).setAction(NodeService.ACTION_STOP))
    }
}

@Composable
private fun StoppedScreen(onStart: () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("X Omnicron is stopped", fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface)
            Text("Other devices can't see or connect to this phone.", color = Muted, fontSize = 13.sp)
            Button(onClick = onStart) { Text("Start") }
        }
    }
}

@Composable
private fun PhoneApp(node: OmnicronNode, onStop: () -> Unit) {
    val devices by node.devices.collectAsStateWithLifecycle()
    val local by node.local.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var renameTarget by remember { mutableStateOf<DeviceView?>(null) }
    var revokeTarget by remember { mutableStateOf<DeviceView?>(null) }

    LaunchedEffect(node) {
        node.events.collect { e ->
            when (e) {
                is NodeEvent.Info -> snackbar.showSnackbar(e.message)
                is NodeEvent.Error -> snackbar.showSnackbar("Error: ${e.message}")
                is NodeEvent.Paired -> snackbar.showSnackbar("Paired with ${e.name}")
                is NodeEvent.PairingRequest -> Unit
            }
        }
    }

    val pairing = devices.filter { it.status == DeviceStatus.PAIRING }
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED || it.status == DeviceStatus.CONNECTING }
    val disconnected = devices.filter { it.status == DeviceStatus.DISCONNECTED }
    val available = devices.filter { it.status == DeviceStatus.AVAILABLE }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(
            // imePadding keeps the focused address field above the on-screen keyboard.
            Modifier.fillMaxSize().padding(pad).imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Spacer(Modifier.height(12.dp))
                Text("X Omnicron", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Accent)
                Text("One Ecosystem. All Your Devices. Zero Internet Dependency.", fontSize = 12.sp, color = Muted)
            }
            item { ThisDeviceCard(local, node, onStop) }

            if (pairing.isNotEmpty()) {
                item { Section("Pairing requests", pairing.size) }
                items(pairing, key = { "p" + it.id }) { PairingCard(it, node) }
            }
            item { Section("Connected", connected.size) }
            if (connected.isEmpty()) item { Hint("No devices connected yet.") }
            items(connected, key = { "k" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }

            item { Section("Trusted · disconnected", disconnected.size) }
            if (disconnected.isEmpty()) item { Hint("Paired devices that aren't connected appear here.") }
            items(disconnected, key = { "d" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }

            item { Section("Available nearby", available.size) }
            if (available.isEmpty()) item { Hint("Searching… open X Omnicron on a computer on the same Wi-Fi or hotspot.", searching = true) }
            items(available, key = { "a" + it.id }) { DeviceCard(it, node, { renameTarget = it }, { revokeTarget = it }) }

            item { ConnectCard(node) }
            item { NetworkCard(local) }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    renameTarget?.let { d ->
        var alias by remember(d.id) { mutableStateOf(d.alias ?: "") }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename ${d.reportedName}") },
            text = {
                Column {
                    Text("Only used on this phone. Leave empty to use the device's own name.", fontSize = 13.sp, color = Muted)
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
            text = { Text("${d.name} will be disconnected and must pair again with a new code before it can connect.") },
            confirmButton = {
                Button(onClick = { node.revoke(d.id); revokeTarget = null }, colors = ButtonDefaults.buttonColors(containerColor = Bad)) {
                    Text("Remove device")
                }
            },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ThisDeviceCard(local: LocalState, node: OmnicronNode, onStop: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(local.name) { mutableStateOf(local.name) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (editing) {
                OutlinedTextField(draft, { draft = it }, singleLine = true, label = { Text("Device name") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { node.setDeviceName(draft); editing = false }, enabled = draft.isNotBlank()) { Text("Save") }
                    TextButton(onClick = { draft = local.name; editing = false }) { Text("Cancel") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(local.name, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                    TextButton(onClick = { editing = true }) { Text("Rename") }
                }
            }
            Text("${local.os} · ID ${local.id}", fontSize = 12.sp, color = Muted, fontFamily = FontFamily.Monospace)
            local.interfaces.forEach { ni ->
                Text("${ni.kind}: ${ni.addresses.joinToString()}", fontSize = 13.sp, color = Accent, fontFamily = FontFamily.Monospace)
            }
            StatusLine(if (local.listening) Ok else Bad, if (local.listening) "Listening on port ${local.port}" else "Not accepting connections")
            local.listenError?.let { Text(it, color = Warn, fontSize = 12.sp) }
            StatusLine(if (local.discoveryActive && local.discoveryError == null) Ok else Warn, if (local.discoveryActive) "Discovery active" else "Discovery unavailable")
            local.discoveryError?.let { Text(it, color = Warn, fontSize = 12.sp) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow new pairing requests", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text("Trusted devices can always connect", fontSize = 11.sp, color = Muted)
                }
                Switch(local.acceptNewPairings, onCheckedChange = { node.setAcceptNewPairings(it) })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { node.scan() }) { Text("Scan") }
                TextButton(onClick = onStop) { Text("Stop X Omnicron", color = Bad) }
            }
        }
    }
}

@Composable
private fun ConnectCard(node: OmnicronNode) {
    var address by remember { mutableStateOf("") }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connect manually", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text("Enter the IP address shown on your computer.", fontSize = 12.sp, color = Muted)
            OutlinedTextField(address, { address = it }, singleLine = true, placeholder = { Text("192.168.1.20") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { node.connectToAddress(address) }, enabled = address.isNotBlank()) { Text("Connect") }
        }
    }
}

@Composable
private fun NetworkCard(local: LocalState) {
    Text(
        if (local.interfaces.isEmpty()) {
            "No active local network. Join the same Wi-Fi as your computer, or turn on this phone's hotspot and connect the computer to it. No internet is needed."
        } else {
            "Devices must share a local network (Wi-Fi, hotspot or USB tethering). No internet connection is used."
        },
        fontSize = 11.sp, color = if (local.interfaces.isEmpty()) Warn else Muted,
    )
}

@Composable
private fun Section(title: String, count: Int) {
    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(8.dp))
        Text("$count", fontSize = 13.sp, color = Muted)
    }
}

@Composable
private fun Hint(text: String, searching: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Muted)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = Muted, fontSize = 13.sp)
    }
}

@Composable
private fun StatusLine(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(9.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PairingCard(d: DeviceView, node: OmnicronNode) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF1C2440)),
        modifier = Modifier.fillMaxWidth().border(1.dp, Accent, RoundedCornerShape(12.dp)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (d.incoming) "${d.name} wants to pair" else "Pairing with ${d.name}",
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
            )
            Text("${d.os} · ${d.host ?: ""}", fontSize = 12.sp, color = Muted)
            Text("Make sure the other device shows the same code:", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
            Text(
                d.pairingCode?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "------",
                fontFamily = FontFamily.Monospace, fontSize = 38.sp, fontWeight = FontWeight.Bold, color = Accent,
            )
            when {
                d.localAccepted && !d.remoteAccepted -> Text("Confirmed here. Waiting for ${d.name}…", color = Warn, fontSize = 13.sp)
                !d.localAccepted && d.remoteAccepted -> Text("${d.name} has confirmed.", color = Ok, fontSize = 13.sp)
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
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(11.dp).clip(CircleShape).background(statusColor(d)))
                Spacer(Modifier.width(10.dp))
                Text(d.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                if (d.status == DeviceStatus.CONNECTING) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Text(listOfNotNull(d.os, d.host).joinToString(" · "), fontSize = 12.sp, color = Muted)
            Text(statusText(d), fontSize = 12.sp, color = statusColor(d))
            d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Text(it, fontSize = 12.sp, color = Bad) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (d.status) {
                    DeviceStatus.CONNECTED -> {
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
        d.quality?.let { append(" · ${it.label}") }
        d.rttMs?.let { append(" ($it ms)") }
    }
    DeviceStatus.CONNECTING -> "Connecting…"
    DeviceStatus.PAIRING -> "Waiting for pairing confirmation"
    DeviceStatus.DISCONNECTED -> when {
        d.nearby -> "Disconnected · nearby"
        d.lastSeen != null -> "Disconnected · last seen ${ago(d.lastSeen!!)}"
        else -> "Disconnected"
    }
    DeviceStatus.AVAILABLE -> "Available · not paired"
}

private fun ago(time: Long): String {
    val s = (System.currentTimeMillis() - time) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}
