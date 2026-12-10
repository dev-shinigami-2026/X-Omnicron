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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.NodeEvent
import xo.core.OmnicronNode
import xo.core.ThemeChoice
import androidx.compose.foundation.isSystemInDarkTheme
import xo.core.transfer.Direction
import xo.core.clipboard.ClipboardEvent
import xo.core.clipboard.ClipboardPeer
import xo.core.messages.MessageEvent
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


class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val app get() = application as XoApp

    /** Messages for the snackbar from the pickers (they finish outside Compose). */
    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private var sendTarget: DeviceView? = null
    private val destinationLabel = mutableStateOf("")
    /** Device whose conversation to open (from a message notification). */
    private val openMessages = mutableStateOf<String?>(null)

    override fun onResume() { super.onResume(); visible = true }
    override fun onPause() { super.onPause(); visible = false }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_MESSAGES)?.let { openMessages.value = it }
    }

    companion object {
        /** X Omnicron is on screen: no need to notify about a message, it shows here. */
        @Volatile var visible = false
        const val EXTRA_MESSAGES = "xo.android.MESSAGES"
    }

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
        intent?.getStringExtra(EXTRA_MESSAGES)?.let { openMessages.value = it }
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
            onMessage = { d -> openMessages.value = d.id },
        )
        setContent {
            val s = app.settings
            val dark = when (s.theme) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            // Android's "Remove animations" sets the animator scale to 0.
            val reduced = remember { android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
            XoTheme(s.scale, dark, s.accent, reduced) {
                val node by app.node.collectAsStateWithLifecycle()
                val current = node
                if (current == null) {
                    StoppedScreen(onStart = ::startService)
                } else {
                    PhoneApp(current, transferUi, app.settings, app, openMessages, onStop = ::stopService)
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
        Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("X Omnicron is stopped", style = Xo.Heading)
            Text("Other devices can't see or connect to this phone.", style = Xo.Caption, color = Muted)
            Spacer(Modifier.height(8.dp))
            Button(onClick = onStart) { Text("Start") }
        }
    }
}

@Composable
private fun PhoneApp(node: OmnicronNode, tx: TransferUi, settings: AndroidSettings, app: XoApp, openMessages: androidx.compose.runtime.MutableState<String?>, onStop: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    var showMessages by remember { mutableStateOf(false) }
    var messagesPeer by remember { mutableStateOf<String?>(null) }
    var unread by remember { mutableStateOf(0) }
    LaunchedEffect(openMessages.value) {
        openMessages.value?.let { messagesPeer = it; showMessages = true; openMessages.value = null }
    }
    LaunchedEffect(app.messages) {
        app.messages.events.collect { e ->
            when (e) {
                is MessageEvent.Received -> if (!showMessages) {
                    unread++
                    val r = snackbar.showSnackbar("${e.message.peerName}: ${e.message.text.take(80)}", actionLabel = "View", duration = androidx.compose.material3.SnackbarDuration.Long)
                    if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) { messagesPeer = e.message.peerId; showMessages = true }
                }
                is MessageEvent.Refused -> snackbar.showSnackbar("${e.peerName} doesn't accept messages from this phone")
            }
        }
    }
    var showSettings by remember { mutableStateOf(false) }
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
    val securityLog by node.securityLog.events.collectAsStateWithLifecycle()
    var renameTarget by remember { mutableStateOf<DeviceView?>(null) }
    var revokeTarget by remember { mutableStateOf<DeviceView?>(null) }
    var asking by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var showSecurity by remember { mutableStateOf(false) }
    var infoId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(node) {
        node.events.collect { e ->
            when (e) {
                is NodeEvent.Info -> snackbar.showSnackbar(e.message)
                is NodeEvent.Error -> snackbar.showSnackbar("Error: ${e.message}")
                is NodeEvent.Paired -> snackbar.showSnackbar("Paired with ${e.name}")
                is NodeEvent.PairingRequest -> Unit
                is NodeEvent.PasswordRequired -> if (e.retry) snackbar.showSnackbar("Wrong password for ${e.name}. Try again.")
                is NodeEvent.AccessRequest -> asking = Triple(e.deviceId, e.name, e.feature)
                is NodeEvent.SecurityAlert -> snackbar.showSnackbar(e.message)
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
            tx.screen, tx.remote, targets[id], screens[id], settings, id, devices.firstOrNull { it.id == id }?.name ?: "computer",
            display.id, display.name,
        ) { viewing = null }
        return
    }
    asking?.let { (id, name, feature) -> AccessDialog(id, name, feature, node) { asking = null } }
    if (showMessages) {
        LaunchedEffect(Unit) { unread = 0 }
        MessagesScreen(app.messages, devices, messagesPeer, app.clipboardAccess) { showMessages = false }
        return
    }
    if (showSettings) {
        SettingsScreen(settings, screens.values, node) { showSettings = false }
        return
    }
    if (showSecurity) {
        SecurityScreen(node, devices) { showSecurity = false }
        return
    }
    infoId?.let { id ->
        val d = devices.firstOrNull { it.id == id }
        if (d == null) infoId = null else {
            DeviceInfoScreen(d, node, onBack = { infoId = null }, onRename = { renameTarget = d }, onRemove = { revokeTarget = d })
            DeviceDialogs(renameTarget, revokeTarget, node, { renameTarget = null }) { removed -> revokeTarget = null; if (removed) infoId = null }
            return
        }
    }
    controlling?.let { id ->
        TouchpadScreen(targets[id], id, devices.firstOrNull { it.id == id }?.name ?: "computer", tx.remote) { controlling = null }
        return
    }

    val header: LazyListScope.() -> Unit = {
        item {
            Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                BrandMark(36.dp)
                Spacer(Modifier.width(12.dp))
                Text("X Omnicron", style = Xo.Heading, modifier = Modifier.weight(1f))
                val alerts = securityLog.count { it.eventKind?.alert == true && it.ts > System.currentTimeMillis() - 86_400_000 }
                Box {
                    XoIconButton(XoIcons.Shield, "Security", { showSecurity = true })
                    if (alerts > 0) Dot(Bad, 9.dp)
                }
                Box {
                    XoIconButton(XoIcons.Message, if (unread > 0) "Messages, $unread new" else "Messages", { messagesPeer = null; showMessages = true })
                    if (unread > 0) Dot(Accent, 9.dp)
                }
                XoIconButton(XoIcons.Settings, "Settings", { showSettings = true })
            }
            Text("One ecosystem. All your devices. Zero internet dependency.", style = Xo.Caption, color = Muted, modifier = Modifier.padding(top = 6.dp))
        }
        item { ThisDeviceCard(local, node, onStop) }
    }
    val tools: LazyListScope.() -> Unit = {
        item { NetworkCard(local) }
        item { Spacer(Modifier.height(24.dp)) }
    }

    // Devices and transfers; withReceive puts the received-files card among them (one-column layout).
    val main: LazyListScope.(Boolean) -> Unit = { withReceive ->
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
            items(connected, key = { "k" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }, onInfo = { infoId = it.id }) { d -> controlling = d.id } }

            item { Section("Trusted · disconnected", disconnected.size) }
            if (disconnected.isEmpty()) item { Hint("Paired devices that aren't connected appear here.") }
            items(disconnected, key = { "d" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }, onInfo = { infoId = it.id }) { d -> controlling = d.id } }

            item { Section("Available nearby", available.size) }
            if (available.isEmpty()) item { Hint("Searching… open X Omnicron on a computer on the same Wi-Fi or hotspot.", searching = true) }
            items(available, key = { "a" + it.id }) { DeviceCard(it, node, tx, clipPeers[it.id], targets[it.id], { renameTarget = it }, { revokeTarget = it }, screens[it.id], { d, disp -> viewing = d.id to disp }, onInfo = { infoId = it.id }) { d -> controlling = d.id } }

            item {
                Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupTitle("Transfers", otherTransfers.size, Modifier.weight(1f))
                    if (otherTransfers.any { it.state.finished }) TextButton(onClick = { tx.engine.clearFinished() }) { Text("Clear finished") }
                }
            }
            if (otherTransfers.isEmpty()) item { Hint("Use Send files or Send folder on a connected device.") }
            items(otherTransfers, key = { "t" + it.id }) { TransferCard(it, tx.engine) }
            if (withReceive) item { ReceiveCard(tx) }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "Hide history" else "Show history") }
                }
            }
            if (showHistory) {
                if (entries.isEmpty()) item { Hint("Finished transfers are listed here.") }
                items(entries, key = { "h" + it.id }) { HistoryRow(it) }
                if (entries.isNotEmpty()) item {
                    OutlinedButton(onClick = { tx.engine.clearHistory(); historyVersion++ }, icon = XoIcons.Trash) { Text("Clear history", color = Bad) }
                }
            }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        // imePadding keeps the focused address field above the on-screen keyboard.
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad).imePadding()) {
            // Tablets and landscape phones: this device and tools on the left, devices and transfers on the right.
            val wide = maxWidth >= 720.dp
            val sideWidth = if (maxWidth >= 1000.dp) 420.dp else 340.dp
            if (wide) {
                Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    LazyColumn(Modifier.width(sideWidth).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        header()
                        item { ReceiveCard(tx) }
                        tools()
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Spacer(Modifier.height(4.dp)) }
                        main(false)
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    header()
                    main(true)
                    tools()
                }
            }
        }
    }

    DeviceDialogs(renameTarget, revokeTarget, node, { renameTarget = null }) { revokeTarget = null }
}

@Composable
private fun DeviceDialogs(renameTarget: DeviceView?, revokeTarget: DeviceView?, node: OmnicronNode, onRenameDone: () -> Unit, onRevokeDone: (removed: Boolean) -> Unit) {
    renameTarget?.let { d ->
        var alias by remember(d.id) { mutableStateOf(d.alias ?: "") }
        AlertDialog(
            onDismissRequest = onRenameDone,
            containerColor = Xo.Surface,
            title = { Text("Rename ${d.reportedName}", style = Xo.Heading) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Only used on this phone. Leave it empty to use the device's own name.", style = Xo.Caption, color = Muted)
                    XoField(alias, { alias = it }, Modifier.fillMaxWidth(), label = "Name")
                }
            },
            confirmButton = { Button(onClick = { node.setAlias(d.id, alias); onRenameDone() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = onRenameDone) { Text("Cancel") } },
        )
    }
    revokeTarget?.let { d ->
        AlertDialog(
            onDismissRequest = { onRevokeDone(false) },
            containerColor = Xo.Surface,
            icon = { Icon(XoIcons.Trash, null, tint = Bad) },
            title = { Text("Remove ${d.name}?", style = Xo.Heading) },
            text = { Text("${d.name} is disconnected, its access ends and its key is forgotten. To connect again it must pair, and you must approve it.") },
            confirmButton = {
                Button(onClick = { node.revoke(d.id); onRevokeDone(true) }, colors = dangerButtonColors(), icon = XoIcons.Trash) { Text("Remove device") }
            },
            dismissButton = { TextButton(onClick = { onRevokeDone(false) }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ThisDeviceCard(local: LocalState, node: OmnicronNode, onStop: () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var draft by remember(local.name) { mutableStateOf(local.name) }
    XoCard(Modifier.padding(top = 8.dp), padding = 20.dp, gap = 8.dp) {
            SectionLabel("This device")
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
            Text("${local.os} · ID ${local.id}", style = Xo.Caption, color = Muted, fontFamily = FontFamily.Monospace)
            local.interfaces.forEach { ni ->
                Row {
                    Text(ni.kind, style = Xo.Caption, color = Muted, modifier = Modifier.width(72.dp))
                    Text(ni.addresses.joinToString(), style = Xo.Caption, color = Xo.Ink, fontFamily = FontFamily.Monospace)
                }
            }
            StatusLine(if (local.listening) Ok else Bad, if (local.listening) "Listening on port ${local.port}" else "Not accepting connections")
            local.listenError?.let { Text(it, style = Xo.Caption, color = Warn) }
            StatusLine(if (local.discoveryActive && local.discoveryError == null) Ok else Warn, if (local.discoveryActive) "Discovery active" else "Discovery unavailable")
            local.discoveryError?.let { Text(it, style = Xo.Caption, color = Warn) }
            local.mdnsActive?.let { on ->
                StatusLine(if (on && local.mdnsError == null) Ok else Warn, if (on) "mDNS (NSD) discovery active" else "mDNS discovery unavailable")
                local.mdnsError?.let { Text(it, style = Xo.Caption, color = Warn) }
            }
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Allow new pairing requests", style = Xo.Emphasis)
                    Text("Trusted devices can always connect", style = Xo.Caption, color = Muted)
                }
                Spacer(Modifier.width(12.dp))
                Switch(local.acceptNewPairings, onCheckedChange = { node.setAcceptNewPairings(it) }, colors = XoSwitchColors())
            }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { node.scan() }) { Text("Scan") }
                TextButton(onClick = onStop) { Text("Stop X Omnicron", color = Bad) }
            }
    }
}

@Composable
private fun ReceiveCard(tx: TransferUi) {
    XoCard(padding = 20.dp, gap = 8.dp) {
            SectionLabel("Received files")
            Text(tx.destination(), style = Xo.Caption, color = Xo.Ink, fontFamily = FontFamily.Monospace)
            Text("Nothing is overwritten: a name that exists gets a number.", style = Xo.Caption, color = Muted)
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = tx.onChooseDestination) { Text("Choose folder") }
                if (tx.isCustomDestination()) TextButton(onClick = tx.onResetDestination) { Text("Use Downloads") }
            }
    }
}

@Composable
private fun NetworkCard(local: LocalState) {
    Text(
        if (local.interfaces.isEmpty()) {
            "No active local network. Join the same Wi-Fi as your computer, or turn on this phone's hotspot and connect the computer to it. No internet is needed."
        } else {
            "Devices find each other by themselves on the same Wi-Fi or hotspot. A USB cable is used automatically when the computer has " +
                "Android platform tools (adb) and USB debugging is on here; it's then preferred over Wi-Fi. No internet connection is used."
        },
        style = Xo.Caption, color = if (local.interfaces.isEmpty()) Warn else Muted,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun Section(title: String, count: Int) {
    GroupTitle(title, count, Modifier.padding(top = 16.dp))
}

@Composable
private fun Hint(text: String, searching: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Muted)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = Xo.Body, color = Muted)
    }
}

@Composable
private fun StatusLine(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(10.dp))
        Text(text, style = Xo.Caption, color = Xo.Ink)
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
    onInfo: () -> Unit,
    onControl: (DeviceView) -> Unit,
) {
    XoCard(padding = 20.dp, gap = 4.dp) {
            Row {
                DeviceIcon(phoneDeviceIcon(d), deviceStatusColor(d), size = 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(d.name, style = Xo.Heading, modifier = Modifier.weight(1f))
                        if (d.status == DeviceStatus.CONNECTING) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Xo.Ink)
                    }
                    Text(listOfNotNull(d.os, d.host.takeIf { !d.usb }).joinToString(" · "), style = Xo.Caption, color = Muted)
                    if (d.suspended) Text("Paused: it can't use any feature until you resume", style = Xo.Caption, color = Warn)
                    Text(statusText(d), style = Xo.Label, color = deviceStatusColor(d).let { if (it == Xo.Faint) Muted else it })
                    d.security?.takeIf { d.status == DeviceStatus.CONNECTED }?.let { Text("Encrypted: $it", style = Xo.Small, color = Muted) }
                    d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Text(it, style = Xo.Caption, color = Bad) }
                }
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (d.status) {
                    DeviceStatus.CONNECTED -> {
                        Button(onClick = { tx.onSendFiles(d) }, icon = XoIcons.Send) { Text("Send files") }
                        OutlinedButton(onClick = { tx.onSendFolder(d) }, icon = XoIcons.Folder) { Text("Send folder") }
                        OutlinedButton(onClick = { tx.onMessage(d) }, icon = XoIcons.Message) { Text("Message") }
                        OutlinedButton(onClick = { node.disconnect(d.id) }, icon = XoIcons.Unlink) { Text("Disconnect") }
                    }
                    DeviceStatus.DISCONNECTED -> {
                        Button(onClick = { node.connectToDevice(d.id) }, enabled = d.canConnect, icon = XoIcons.Refresh) { Text("Reconnect") }
                    }
                    DeviceStatus.AVAILABLE -> Button(onClick = { node.connectToDevice(d.id) }, icon = XoIcons.Plus) { Text("Pair") }
                    DeviceStatus.CONNECTING, DeviceStatus.PAIRING -> Unit
                }
                if (d.trusted) TextButton(onClick = onInfo, icon = XoIcons.Info) { Text("Details & permissions") }
            }
            if (d.trusted && d.status != DeviceStatus.PAIRING) {
                PhoneFeatureSection(d, node, clip, target, screen, onSendClipboard = { tx.onSendClipboard(d) }, onControl = { onControl(d) }, onShowScreen = { onShowScreen(d, it) })
            }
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
