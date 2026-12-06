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
import xo.core.transfer.Direction
import xo.core.clipboard.ClipboardEvent
import xo.core.clipboard.ClipboardPeer
import xo.core.remote.ControlTarget
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenTarget
import xo.core.transfer.OutgoingFile
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferEvent
import xo.core.transfer.TransferState
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    private val app get() = application as XoApp

    /** Messages for the snackbar from the pickers (they finish outside Compose). */
    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private var sendTarget: DeviceView? = null
    private val destinationLabel = mutableStateOf("")

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val d = sendTarget ?: return@registerForActivityResult
        if (uris.isNotEmpty()) offer(d, isFolder = false, picked = uris.size) { null to app.fileAccess.describePicked(uris) }
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val d = sendTarget ?: return@registerForActivityResult
        if (uri != null) offer(d, isFolder = true, picked = null) { app.fileAccess.describeFolder(uri) }
    }

    private val pickDestination = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            app.fileAccess.destinationTree = uri
        }.onFailure { messages.tryEmit("Can't save to that folder: ${it.message}") }
        destinationLabel.value = app.fileAccess.destinationLabel()
    }

    /** Reads the picked files off the main thread, then offers them to [d]. */
    private fun offer(d: DeviceView, isFolder: Boolean, picked: Int?, describe: () -> Pair<String?, List<OutgoingFile>>) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { describe() } }
            result.onSuccess { (folderName, files) ->
                when {
                    files.isEmpty() -> messages.emit(if (isFolder) "$folderName has no files to send" else "Could not read the chosen files")
                    else -> {
                        val title = folderName ?: if (files.size == 1) files[0].path else "${files.size} files"
                        app.transfers.send(d.id, d.name, title, isFolder, files)
                        if (picked != null && files.size < picked) messages.emit("${picked - files.size} file(s) could not be read and were skipped")
                    }
                }
            }.onFailure { messages.emit("Could not read the selection: ${it.message}") }
        }
    }

    /** Android hides the clipboard from apps in the background: share a new copy when the app comes back. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || app.clipboard.peers.value.values.none { it.active }) return
        if (app.clipboardAccess.changedSinceLastCheck()) app.clipboard.localChanged(app.clipboardAccess.read())
    }

    private fun sendFiles(d: DeviceView) {
        sendTarget = d
        pickFiles.launch(arrayOf("*/*"))
    }

    private fun sendFolder(d: DeviceView) {
        sendTarget = d
        pickFolder.launch(null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT < 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        startService()
        destinationLabel.value = app.fileAccess.destinationLabel()
        val transferUi = TransferUi(
            engine = app.transfers,
            messages = messages,
            destination = { destinationLabel.value },
            onSendFiles = ::sendFiles,
            onSendFolder = ::sendFolder,
            onChooseDestination = { pickDestination.launch(null) },
            onResetDestination = {
                app.fileAccess.destinationTree = null
                destinationLabel.value = app.fileAccess.destinationLabel()
            },
            isCustomDestination = { destinationLabel.value.isNotEmpty() && app.fileAccess.destinationTree != null },
            clipboard = app.clipboard,
            remote = app.remote,
            screen = app.screen,
            onSendClipboard = { d -> app.clipboard.sendNow(d.id, app.clipboardAccess.read()) },
        )
        setContent {
            MaterialTheme(colorScheme = XoColors) {
                val node by app.node.collectAsStateWithLifecycle()
                val current = node
                if (current == null) {
                    StoppedScreen(onStart = ::startService)
                } else {
                    PhoneApp(current, transferUi, onStop = ::stopService)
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
private fun PhoneApp(node: OmnicronNode, tx: TransferUi, onStop: () -> Unit) {
    val devices by node.devices.collectAsStateWithLifecycle()
    val transfers by tx.engine.transfers.collectAsStateWithLifecycle()
    var historyVersion by remember { mutableStateOf(0) }
    var showHistory by remember { mutableStateOf(false) }
    val clipPeers by tx.clipboard.peers.collectAsStateWithLifecycle()
    val targets by tx.remote.targets.collectAsStateWithLifecycle()
    var controlling by remember { mutableStateOf<String?>(null) }
    val screens by tx.screen.targets.collectAsStateWithLifecycle()
    var viewing by remember { mutableStateOf<Pair<String, DisplayInfo>?>(null) }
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
    LaunchedEffect(tx.clipboard) {
        tx.clipboard.events.collect { e ->
            when (e) {
                is ClipboardEvent.Received -> snackbar.showSnackbar("Clipboard from ${e.peerName} (${e.chars} characters)")
                is ClipboardEvent.Sent -> snackbar.showSnackbar("Clipboard sent to ${e.peerName}")
                is ClipboardEvent.Failed -> snackbar.showSnackbar(e.message)
            }
        }
    }
    LaunchedEffect(tx) {
        launch { tx.messages.collect { snackbar.showSnackbar(it) } }
        tx.engine.events.collect { e ->
            if (e is TransferEvent.Finished) {
                historyVersion++
                snackbar.showSnackbar(
                    when (e.state) {
                        TransferState.COMPLETED -> (if (e.direction == Direction.SEND) "Sent " else "Received ") + "${e.title} · verified"
                        TransferState.CANCELLED -> "${e.title}: cancelled"
                        TransferState.DECLINED -> "${e.title}: declined" + (e.error?.let { " · $it" } ?: "")
                        else -> "${e.title}: failed" + (e.error?.let { " · $it" } ?: "")
                    },
                )
            }
        }
    }
    val incoming = transfers.filter { it.state == TransferState.INCOMING }
    val otherTransfers = transfers.filter { it.state != TransferState.INCOMING }
    val entries = remember(historyVersion, showHistory) { if (showHistory) runCatching { tx.engine.history(100) }.getOrDefault(emptyList()) else emptyList() }

    val pairing = devices.filter { it.status == DeviceStatus.PAIRING }
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED || it.status == DeviceStatus.CONNECTING }
    val disconnected = devices.filter { it.status == DeviceStatus.DISCONNECTED }
    val available = devices.filter { it.status == DeviceStatus.AVAILABLE }

    viewing?.let { (id, display) ->
        ScreenViewer(
            tx.screen, tx.remote, targets[id], id, devices.firstOrNull { it.id == id }?.name ?: "computer",
            display.id, display.name,
        ) { viewing = null }
        return
    }
    controlling?.let { id ->
        TouchpadScreen(targets[id], id, devices.firstOrNull { it.id == id }?.name ?: "computer", tx.remote) { controlling = null }
        return
    }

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

            if (incoming.isNotEmpty()) {
                item { Section("Incoming files", incoming.size) }
                items(incoming, key = { "x" + it.id }) { TransferCard(it, tx.engine) }
            }

            if (pairing.isNotEmpty()) {
                item { Section("Pairing requests", pairing.size) }
                items(pairing, key = { "p" + it.id }) { PairingCard(it, node) }
            }
            item { Section("Connected", connected.size) }
            if (connected.isEmpty()) item { Hint("No devices connected yet.") }
            items(connected, key = { "k" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }) { d -> controlling = d.id } }

            item { Section("Trusted · disconnected", disconnected.size) }
            if (disconnected.isEmpty()) item { Hint("Paired devices that aren't connected appear here.") }
            items(disconnected, key = { "d" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }) { d -> controlling = d.id } }

            item { Section("Available nearby", available.size) }
            if (available.isEmpty()) item { Hint("Searching… open X Omnicron on a computer on the same Wi-Fi or hotspot.", searching = true) }
            items(available, key = { "a" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }) { d -> controlling = d.id } }

            item {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Transfers", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.width(8.dp))
                    Text("${otherTransfers.size}", fontSize = 13.sp, color = Muted)
                    Spacer(Modifier.weight(1f))
                    if (otherTransfers.any { it.state.finished }) TextButton(onClick = { tx.engine.clearFinished() }) { Text("Clear finished") }
                }
            }
            if (otherTransfers.isEmpty()) item { Hint("Use Send files or Send folder on a connected device.") }
            items(otherTransfers, key = { "t" + it.id }) { TransferCard(it, tx.engine) }
            item { ReceiveCard(tx) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "Hide history" else "Show history") }
                }
            }
            if (showHistory) {
                if (entries.isEmpty()) item { Hint("Finished transfers are listed here.") }
                items(entries, key = { "h" + it.id }) { HistoryRow(it) }
                if (entries.isNotEmpty()) item {
                    TextButton(onClick = { tx.engine.clearHistory(); historyVersion++ }) { Text("Clear history", color = Bad) }
                }
            }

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
            local.mdnsActive?.let { on ->
                StatusLine(if (on && local.mdnsError == null) Ok else Warn, if (on) "mDNS (NSD) discovery active" else "mDNS discovery unavailable")
                local.mdnsError?.let { Text(it, color = Warn, fontSize = 12.sp) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow new pairing requests", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    Text("Trusted devices can always connect", fontSize = 11.sp, color = Muted)
                }
                Switch(local.acceptNewPairings, onCheckedChange = { node.setAcceptNewPairings(it) }, colors = xoSwitchColors())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { node.scan() }) { Text("Scan") }
                TextButton(onClick = onStop) { Text("Stop X Omnicron", color = Bad) }
            }
        }
    }
}

@Composable
private fun ReceiveCard(tx: TransferUi) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Received files", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(tx.destination(), fontSize = 13.sp, color = Accent, fontFamily = FontFamily.Monospace)
            Text("Nothing is overwritten: a name that exists gets a number.", fontSize = 11.sp, color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = tx.onChooseDestination) { Text("Choose folder") }
                if (tx.isCustomDestination()) TextButton(onClick = tx.onResetDestination) { Text("Use Downloads") }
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
private fun DeviceCard(
    d: DeviceView,
    node: OmnicronNode,
    tx: TransferUi,
    clip: ClipboardPeer?,
    target: ControlTarget?,
    onRename: () -> Unit,
    onRevoke: () -> Unit,
    screen: ScreenTarget?,
    onShowScreen: (DeviceView, DisplayInfo) -> Unit,
    onControl: (DeviceView) -> Unit,
) {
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
            d.security?.takeIf { d.status == DeviceStatus.CONNECTED }?.let { Text("Encrypted: $it", fontSize = 11.sp, color = Muted) }
            d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Text(it, fontSize = 12.sp, color = Bad) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                when (d.status) {
                    DeviceStatus.CONNECTED -> {
                        Button(onClick = { tx.onSendFiles(d) }) { Text("Send files") }
                        OutlinedButton(onClick = { tx.onSendFolder(d) }) { Text("Send folder") }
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
            if (d.trusted && d.status != DeviceStatus.PAIRING) {
                PhoneFeatureSection(d, node, clip, target, screen, onSendClipboard = { tx.onSendClipboard(d) }, onControl = { onControl(d) }, onShowScreen = { onShowScreen(d, it) })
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
