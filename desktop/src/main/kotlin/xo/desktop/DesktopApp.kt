package xo.desktop

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.TooltipPlacement
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.NodeEvent
import xo.core.OmnicronNode
import xo.core.clipboard.ClipboardEvent
import xo.core.clipboard.ClipboardService
import xo.core.messages.MessageEvent
import xo.core.messages.MessageService
import xo.core.messages.NotificationService
import xo.core.remote.RemoteControlService
import xo.core.screen.ScreenShareService
import xo.core.screen.ScreenSource
import xo.core.service.Feature
import xo.core.transfer.Direction
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferEvent
import xo.core.transfer.TransferState
import xo.core.transfer.formatBytes

/** The main places. Few, flat, and always in the same order. */
internal enum class Page(val label: String, val icon: ImageVector, val subtitle: String) {
    HOME("Home", XoIcons.Home, "Your devices at a glance"),
    DEVICES("Devices", XoIcons.Laptop, "Pair, connect and manage devices"),
    TRANSFERS("Transfers", XoIcons.Transfers, "Files sent and received"),
    MESSAGES("Messages", XoIcons.Message, "Text, links and your phone's notifications"),
    SECURITY("Security", XoIcons.Shield, "Who can connect, and what they can do"),
    SETTINGS("Settings", XoIcons.Settings, "Preferences for this computer"),
}

/** Everything the screens need, in one place. */
internal class AppCtx(
    val node: OmnicronNode,
    val engine: TransferEngine,
    val receiveFolder: ReceiveFolder,
    val clipboard: ClipboardService,
    val remote: RemoteControlService,
    val screen: ScreenShareService,
    val settings: DesktopSettings,
    val source: ScreenSource?,
    val usb: UsbBridge,
    val messages: MessageService,
    val notifications: NotificationService,
    val web: DesktopWebViewer,
    val toast: (String) -> Unit,
    val go: (Page) -> Unit,
    val openDevice: (String) -> Unit,
    val send: (DeviceView, Boolean) -> Unit,
    val sendFiles: (DeviceView, List<java.io.File>) -> Unit,
    val openMessages: (String?) -> Unit,
)

/** Below this width the sidebar becomes an icon rail. */
private val RailBelow = 920.dp
/** Text stops growing past this on very large monitors; long lines are hard to read. */
internal val MaxContentWidth = 1180.dp

@Composable
fun DesktopApp(
    node: OmnicronNode,
    engine: TransferEngine,
    receiveFolder: ReceiveFolder,
    clipboard: ClipboardService,
    remote: RemoteControlService,
    screen: ScreenShareService,
    settings: DesktopSettings,
    source: ScreenSource?,
    usb: UsbBridge,
    messages: MessageService,
    notifications: NotificationService,
    web: DesktopWebViewer,
    /** Bring the window forward and open a conversation (null: just the Messages page). Set by the tray. */
    openRequest: kotlinx.coroutines.flow.Flow<String?> = kotlinx.coroutines.flow.emptyFlow(),
    /** A pop-up outside the window (the system tray), for when the window isn't in front. */
    popup: (title: String, text: String) -> Unit = { _, _ -> },
    windowActive: () -> Boolean = { true },
) {
    val viewers by screen.viewers.collectAsState()
    val controllers by remote.controllers.collectAsState()
    val devices by node.devices.collectAsState()
    val local by node.local.collectAsState()
    val transfers by engine.transfers.collectAsState()
    val log by node.securityLog.events.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(Page.HOME) }
    var selectedDevice by remember { mutableStateOf<String?>(null) }
    var messagesPeer by remember { mutableStateOf<String?>(null) }
    var unread by remember { mutableStateOf(0) }
    LaunchedEffect(page) { if (page == Page.MESSAGES) unread = 0 }
    LaunchedEffect(openRequest) { openRequest.collect { id -> if (id != null) messagesPeer = id; page = Page.MESSAGES } }
    LaunchedEffect(messages) {
        messages.events.collect { e ->
            when (e) {
                is MessageEvent.Received -> {
                    val m = e.message
                    if (!windowActive()) popup("Message from ${m.peerName}", m.text.take(200))
                    if (page != Page.MESSAGES) unread++
                    if (page != Page.MESSAGES) scope.launch {
                        val r = snackbar.showSnackbar("${m.peerName}: ${m.text.take(80)}", actionLabel = "View", duration = androidx.compose.material3.SnackbarDuration.Long)
                        if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) { messagesPeer = m.peerId; page = Page.MESSAGES }
                    }
                }
                is MessageEvent.Refused -> snackbar.showSnackbar("${e.peerName} doesn't accept messages from this computer. They can allow it in its settings.")
            }
        }
    }
    LaunchedEffect(notifications) {
        notifications.arrived.collect { n ->
            if (settings.phonePopups && !(windowActive() && page == Page.MESSAGES)) {
                popup(listOf(n.app, n.title).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { n.peerName }, n.text.take(200))
            }
        }
    }

    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }

    LaunchedEffect(node) {
        node.events.collect { e ->
            when (e) {
                is NodeEvent.Info -> snackbar.showSnackbar(e.message)
                is NodeEvent.Error -> snackbar.showSnackbar(e.message)
                is NodeEvent.Paired -> snackbar.showSnackbar("Paired with ${e.name}. Choose what it may do under Devices.")
                is NodeEvent.SecurityAlert -> snackbar.showSnackbar(e.message)
                // Shown as dialogs (they need an answer), not as passing messages.
                is NodeEvent.PairingRequest, is NodeEvent.PasswordRequired, is NodeEvent.AccessRequest -> Unit
            }
        }
    }
    LaunchedEffect(clipboard) {
        clipboard.events.collect { e ->
            when (e) {
                is ClipboardEvent.Received -> snackbar.showSnackbar("Clipboard text from ${e.peerName} (${e.chars} characters)")
                is ClipboardEvent.Failed -> snackbar.showSnackbar(e.message)
                is ClipboardEvent.Sent -> Unit
            }
        }
    }
    LaunchedEffect(engine) {
        engine.events.collect { e ->
            when (e) {
                is TransferEvent.Incoming -> snackbar.showSnackbar("${e.peerName} wants to send ${e.title} (${formatBytes(e.totalBytes)})")
                is TransferEvent.Finished -> {
                    val what = if (e.direction == Direction.SEND) "Sent ${e.title} to ${e.peerName}" else "Received ${e.title} from ${e.peerName}"
                    snackbar.showSnackbar(
                        when (e.state) {
                            TransferState.COMPLETED -> "$what · checked and complete"
                            TransferState.DECLINED -> "${e.title} wasn't sent: ${e.error ?: "declined"}"
                            TransferState.CANCELLED -> "${e.title}: cancelled"
                            else -> "${e.title} failed${e.error?.let { ": $it" } ?: ""}. You can retry it under Transfers."
                        },
                    )
                }
            }
        }
    }

    fun sendFiles(d: DeviceView, files: List<java.io.File>) {
        val plain = files.filter { it.isFile }
        val dirs = files.filter { it.isDirectory }
        if (plain.isNotEmpty()) engine.send(d.id, d.name, if (plain.size == 1) plain[0].name else "${plain.size} files", false, describeFiles(plain))
        for (dir in dirs) {
            scope.launch {
                val items = withContext(Dispatchers.IO) { runCatching { describeFolder(dir) } }
                items.onSuccess { if (it.isEmpty()) toast("${dir.name} has no files to send") else engine.send(d.id, d.name, dir.name, true, it) }
                    .onFailure { toast("Could not read ${dir.name}: ${it.message}") }
            }
        }
        if (files.isNotEmpty()) page = Page.TRANSFERS
    }

    fun send(d: DeviceView, folder: Boolean) {
        if (!folder) {
            sendFiles(d, pickFiles())
        } else {
            pickFolder("Choose a folder to send to ${d.name}")?.let { sendFiles(d, listOf(it)) }
        }
    }

    val ctx = AppCtx(
        node, engine, receiveFolder, clipboard, remote, screen, settings, source, usb, messages, notifications, web, ::toast,
        go = { page = it }, openDevice = { selectedDevice = it; page = Page.DEVICES }, send = ::send, sendFiles = ::sendFiles,
        openMessages = { id -> if (id != null) messagesPeer = id; page = Page.MESSAGES },
    )

    val running = transfers.count { !it.state.finished && it.state != TransferState.INCOMING }
    val waiting = transfers.count { it.state == TransferState.INCOMING } + devices.count { it.status == DeviceStatus.PAIRING || it.pendingAccess.isNotEmpty() }
    val weekAgo = System.currentTimeMillis() - 7 * 86_400_000L
    val alerts = log.count { it.ts > weekAgo && it.eventKind?.alert == true }

    Scaffold(
        snackbarHost = {
            SnackbarHost(snackbar) { data ->
                Snackbar(data, shape = Xo.Field, containerColor = Xo.Ink, contentColor = Xo.Canvas, actionColor = Xo.ActionText)
            }
        },
        containerColor = Xo.Canvas,
    ) { pad ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(pad)) {
            val rail = maxWidth < RailBelow
            Row(Modifier.fillMaxSize()) {
                Sidebar(page, rail, local, mapOf(Page.HOME to waiting, Page.TRANSFERS to running, Page.MESSAGES to unread, Page.SECURITY to alerts)) { page = it }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    ControlBanner(controllers.values) { c ->
                        node.setPermission(c.peerId, Feature.REMOTE_CONTROL, false)
                        remote.endControl(c.peerId, "stopped on this computer")
                    }
                    ViewerBanner(viewers.values) { v ->
                        node.setPermission(v.peerId, Feature.SCREEN, false)
                        screen.stopViewer(v.peerId, "stopped on this computer")
                    }
                    AnimatedContent(page, transitionSpec = { fadeIn(Xo.motion(160)) togetherWith fadeOut(Xo.motion(120)) }) { p ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Box(Modifier.widthIn(max = MaxContentWidth).fillMaxSize()) {
                                when (p) {
                                    Page.HOME -> HomePage(ctx, devices, local, transfers)
                                    Page.DEVICES -> DevicesPage(ctx, devices, selectedDevice) { selectedDevice = it }
                                    Page.TRANSFERS -> TransfersPage(ctx, transfers)
                                    Page.MESSAGES -> MessagesPage(ctx, devices, messagesPeer) { messagesPeer = it }
                                    Page.SECURITY -> SecurityPage(ctx, devices, local)
                                    Page.SETTINGS -> SettingsPage(ctx, local)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Questions that need an answer, whatever page is open.
    devices.firstOrNull { it.status == DeviceStatus.PAIRING }?.let { PairingDialog(it, node) }
    devices.firstOrNull { it.status != DeviceStatus.PAIRING && it.pendingAccess.isNotEmpty() }?.let { d ->
        AccessDialog(d, d.pendingAccess.first(), node)
    }
}

// ---------------------------------------------------------------- navigation

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Sidebar(page: Page, rail: Boolean, local: LocalState, counts: Map<Page, Int>, onSelect: (Page) -> Unit) {
    Column(
        Modifier.width(if (rail) 76.dp else 248.dp).fillMaxHeight().background(Xo.Surface)
            .border(1.dp, Xo.Border).padding(horizontal = if (rail) 12.dp else 14.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = if (rail) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Row(Modifier.padding(start = if (rail) 0.dp else 6.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            BrandMark(36.dp)
            if (!rail) {
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("X Omnicron", style = Xo.Title.copy(letterSpacing = (-0.01).em))
                    Text("Offline device link", style = Xo.Small, color = Xo.Subtle)
                }
            }
        }
        for (p in Page.entries) {
            val item = @Composable { NavItem(p, p == page, rail, counts[p] ?: 0) { onSelect(p) } }
            if (rail) {
                TooltipArea(
                    tooltip = { Tip(p.label) },
                    tooltipPlacement = TooltipPlacement.ComponentRect(Alignment.CenterEnd, Alignment.CenterEnd, DpOffset(8.dp, 0.dp)),
                ) { item() }
            } else {
                item()
            }
        }
        Spacer(Modifier.weight(1f))
        // This computer, and whether others can find it.
        val ready = local.listening && local.discoveryActive
        if (rail) {
            TooltipArea(tooltip = { Tip(if (ready) "${local.name} · ready for connections" else "${local.name} · not reachable") }) {
                Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Dot(if (ready) Xo.Ok else Xo.Warn, 11.dp) }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Raised).border(1.dp, Xo.Border, Xo.Field).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(local.name, style = Xo.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                StatusDot(if (ready) Xo.Ok else Xo.Warn, if (ready) "Ready for connections" else "Not reachable", Xo.Small, Xo.Subtle)
                if (local.passwordEnabled) StatusDot(Xo.ActionText, "Password protected", Xo.Small, Xo.Subtle)
            }
        }
    }
}

@Composable
internal fun Tip(text: String) {
    Text(text, style = Xo.Small, color = Xo.Canvas, modifier = Modifier.clip(Xo.Field).background(Xo.Ink).padding(horizontal = 10.dp, vertical = 6.dp))
}

@Composable
private fun NavItem(p: Page, selected: Boolean, rail: Boolean, count: Int, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    val bg = when {
        selected -> Xo.ActionSoft
        hovered -> Xo.Elevated
        else -> Color.Transparent
    }
    val fg = if (selected) Xo.ActionText else Xo.Ink
    Row(
        Modifier.then(if (rail) Modifier.size(48.dp) else Modifier.fillMaxWidth().heightIn(min = 44.dp))
            .clip(Xo.Field).focusRing(source, Xo.Field).background(bg)
            .selectable(selected, interactionSource = source, indication = androidx.compose.material3.ripple(), role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = p.label + if (count > 0) ", $count" else "" }
            .padding(horizontal = if (rail) 0.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (rail) Arrangement.Center else Arrangement.Start,
    ) {
        Box {
            Icon(p.icon, null, tint = fg, modifier = Modifier.size(Xo.IconSize + 2.dp))
            if (rail && count > 0) Box(Modifier.align(Alignment.TopEnd).padding(start = 14.dp).size(9.dp).clip(Xo.Pill).background(countColor(p)))
        }
        if (!rail) {
            Spacer(Modifier.width(12.dp))
            Text(p.label, style = Xo.Emphasis, color = fg, modifier = Modifier.weight(1f))
            if (count > 0) {
                Text(
                    "$count", style = Xo.Small, color = Color.White,
                    modifier = Modifier.clip(Xo.Pill).background(countColor(p)).padding(horizontal = 8.dp, vertical = 1.dp),
                )
            }
        }
    }
}

private fun countColor(p: Page) = when (p) {
    Page.SECURITY -> Xo.Bad.copy(alpha = 0.9f)
    else -> Xo.Action
}

/** The title area of a page: what it is, and its main actions on the right. */
@Composable
internal fun PageHeader(page: Page, modifier: Modifier = Modifier, actions: (@Composable () -> Unit)? = null) {
    FlowRow(
        modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).widthIn(min = 240.dp)) {
            Text(page.label, style = Xo.Display)
            Text(page.subtitle, style = Xo.Body, color = Xo.Subtle)
        }
        actions?.invoke()
    }
}

// ---------------------------------------------------------------- home

@Composable
private fun HomePage(ctx: AppCtx, devices: List<DeviceView>, local: LocalState, transfers: List<xo.core.transfer.TransferView>) {
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED || it.status == DeviceStatus.CONNECTING }
    val nearby = devices.filter { it.status == DeviceStatus.AVAILABLE }
    val saved = devices.filter { it.status == DeviceStatus.DISCONNECTED }
    val incoming = transfers.filter { it.state == TransferState.INCOMING }
    val active = transfers.filter { !it.state.finished && it.state != TransferState.INCOMING }
    val usb by ctx.usb.state.collectAsState()
    val recent = remember(transfers.count { it.state.finished }) { runCatching { ctx.engine.history(4) }.getOrDefault(emptyList()) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader(Page.HOME) {
            OutlinedButton(onClick = { ctx.node.scan() }, icon = XoIcons.Refresh) { Text("Search again") }
        }
        Column(Modifier.padding(horizontal = 32.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ReachabilityNotice(local, usb, ctx)

            if (incoming.isNotEmpty()) {
                GroupTitle("Waiting for you", incoming.size, Modifier.padding(top = 8.dp))
                incoming.forEach { TransferCard(it, ctx.engine) }
            }

            GroupTitle("Connected", connected.size, Modifier.padding(top = 8.dp))
            if (connected.isEmpty()) {
                EmptyState(
                    XoIcons.Laptop, "No device is connected",
                    if (saved.isEmpty() && nearby.isEmpty()) {
                        "Open X Omnicron on your phone or another computer on the same Wi-Fi, hotspot or USB cable. " +
                            "It shows up here by itself; there is nothing to type."
                    } else {
                        "Your devices reconnect by themselves when they are nearby. You can also pair a new one below."
                    },
                    action = if (nearby.isEmpty() && saved.isEmpty()) null else ({ OutlinedButton(onClick = { ctx.go(Page.DEVICES) }, icon = XoIcons.Laptop) { Text("Open Devices") } }),
                )
            } else {
                AdaptiveGrid(connected) { d -> CompactDeviceCard(d, ctx) }
            }

            if (active.isNotEmpty()) {
                GroupTitle("Transfers in progress", active.size, Modifier.padding(top = 8.dp))
                active.take(3).forEach { TransferCard(it, ctx.engine) }
                if (active.size > 3) TextButton(onClick = { ctx.go(Page.TRANSFERS) }, icon = XoIcons.Next) { Text("All ${active.size} transfers") }
            }

            if (nearby.isNotEmpty()) {
                GroupTitle("Nearby, not paired", nearby.size, Modifier.padding(top = 8.dp))
                AdaptiveGrid(nearby) { d -> CompactDeviceCard(d, ctx) }
            }

            if (recent.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    GroupTitle("Recent transfers", null, Modifier.weight(1f))
                    TextButton(onClick = { ctx.go(Page.TRANSFERS) }) { Text("See all") }
                }
                recent.forEach { HistoryRow(it) }
            }
        }
    }
}

/** Says when this computer can't be found, and what to do about it. Silent when all is well. */
@Composable
private fun ReachabilityNotice(local: LocalState, usb: UsbState, ctx: AppCtx) {
    when {
        !local.listening -> Notice(
            local.listenError ?: "X Omnicron can't accept connections right now.",
            Xo.Bad, XoIcons.Alert, "Other devices can't connect to this computer",
        )
        local.listenError != null -> Notice(local.listenError!!, Xo.Warn, XoIcons.Alert, "Another copy of X Omnicron may be running")
        local.interfaces.isEmpty() && usb.tunnels.isEmpty() -> Notice(
            "Join the same Wi-Fi as your other device, turn on a mobile hotspot, or connect a phone with a USB cable. No internet is needed.",
            Xo.Warn, XoIcons.Wifi, "Not on any local network",
        )
        !local.acceptNewPairings -> Notice(
            "Trusted devices can still connect. New devices can't ask to pair until you allow it again.",
            Xo.Info, XoIcons.Lock, "New pairing requests are turned off",
        ) { TextButton(onClick = { ctx.node.setAcceptNewPairings(true) }) { Text("Allow again") } }
        else -> Unit
    }
}

/** Cards side by side when there's room, one per row when there isn't. */
@Composable
internal fun <T> AdaptiveGrid(items: List<T>, min: androidx.compose.ui.unit.Dp = 340.dp, card: @Composable (T) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = (maxWidth / min).toInt().coerceIn(1, 3)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { Box(Modifier.weight(1f)) { card(it) } }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
private fun PairingDialog(d: DeviceView, node: OmnicronNode) {
    var password by remember(d.id) { mutableStateOf("") }
    var sent by remember(d.id, d.passwordNeeded) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Xo.Surface,
        icon = { DeviceIcon(deviceIcon(d), Xo.Warn) },
        title = { Text(if (d.incoming) "${d.name} wants to pair" else "Pairing with ${d.name}", style = Xo.Heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Pair only with a device you have in front of you. Check that it shows the same code:",
                    style = Xo.Body, color = Xo.Subtle,
                )
                Text(
                    d.pairingCode?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "--- ---",
                    style = Xo.Display.copy(fontSize = 52.sp, lineHeight = 56.sp, letterSpacing = 0.06.em),
                    modifier = Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Elevated).padding(vertical = 10.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Text("${d.os}${d.connectionMethod?.let { " · $it" } ?: ""} · ID ${d.id}", style = Xo.Small, color = Xo.Subtle)
                if (d.passwordNeeded) {
                    Notice("${d.name} is protected with a connection password. Type it to continue; it is checked there and never sent.", Xo.Info, XoIcons.Key)
                    XoField(password, { password = it }, Modifier.fillMaxWidth(), label = "Password of ${d.name}", password = true, leading = XoIcons.Lock)
                    Button(
                        onClick = { node.submitPassword(d.id, password.toCharArray()); password = ""; sent = true },
                        enabled = password.isNotEmpty() && !sent, loading = sent, icon = XoIcons.Key,
                    ) { Text("Check password") }
                } else if (d.passwordVerified) {
                    StatusDot(Xo.Ok, "Connection password accepted", Xo.Caption)
                }
                when {
                    d.localAccepted && !d.remoteAccepted -> StatusDot(Xo.Warn, "Confirmed here. Waiting for ${d.name}…", Xo.Caption)
                    !d.localAccepted && d.remoteAccepted -> StatusDot(Xo.Ok, "${d.name} has confirmed. Confirm here if the codes match.", Xo.Caption)
                    else -> Unit
                }
            }
        },
        confirmButton = {
            Button(onClick = { node.acceptPairing(d.id) }, enabled = !d.localAccepted, icon = XoIcons.Check) { Text("Codes match · Pair") }
        },
        dismissButton = { TextButton(onClick = { node.rejectPairing(d.id) }) { Text("Don't pair") } },
    )
}

@Composable
private fun AccessDialog(d: DeviceView, feature: String, node: OmnicronNode) {
    var remember by remember(d.id, feature) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Xo.Surface,
        icon = { Icon(XoIcons.ShieldAlert, null, tint = Xo.Warn, modifier = Modifier.size(28.dp)) },
        title = { Text("Allow ${d.name}: ${Feature.shortLabel(feature).lowercase()}?", style = Xo.Heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${d.name} wants to ${askText(feature)}.", style = Xo.Body)
                Text("This permission is set to ask every time. Allowing it applies until ${d.name} disconnects.", style = Xo.Caption, color = Xo.Subtle)
                SettingSwitch("Remember my answer", "Make it the permanent setting for ${d.name}", remember, { remember = it })
            }
        },
        confirmButton = { Button(onClick = { node.answerAccess(d.id, feature, true, remember) }, icon = XoIcons.Check) { Text("Allow") } },
        dismissButton = { OutlinedButton(onClick = { node.answerAccess(d.id, feature, false, remember) }) { Text("Don't allow") } },
    )
}

internal fun askText(feature: String) = when (feature) {
    Feature.SCREEN -> "see this computer's screen"
    Feature.REMOTE_CONTROL -> "move the mouse and click on this computer"
    Feature.KEYBOARD -> "type on this computer's keyboard"
    Feature.MESSAGES -> "send you a message"
    Feature.FILES -> "send files to this computer"
    Feature.CLIPBOARD -> "share the clipboard"
    else -> "use $feature"
}

@Composable
internal fun Spinner(size: androidx.compose.ui.unit.Dp = 18.dp) {
    CircularProgressIndicator(Modifier.size(size), strokeWidth = 2.dp, color = Xo.Subtle)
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

internal fun duration(ms: Long): String {
    val s = ms / 1000
    return when {
        s < 60 -> "${s} s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}
