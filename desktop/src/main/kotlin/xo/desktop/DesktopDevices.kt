package xo.desktop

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.security.EventKind
import xo.core.service.Access
import xo.core.service.Feature
import java.text.SimpleDateFormat
import java.util.Date

internal fun deviceIcon(d: DeviceView): ImageVector = when {
    d.browser -> XoIcons.Globe
    d.os.contains("android", ignoreCase = true) || d.os.contains("ios", ignoreCase = true) -> XoIcons.Phone
    else -> XoIcons.Laptop
}

internal fun statusColor(d: DeviceView): Color = when (d.status) {
    DeviceStatus.CONNECTED -> if (d.suspended) Xo.Warn else Xo.Ok
    DeviceStatus.PAIRING, DeviceStatus.CONNECTING -> Xo.Warn
    DeviceStatus.DISCONNECTED -> if (d.nearby) Xo.Info else Xo.Faint
    DeviceStatus.AVAILABLE -> Xo.Info
}

internal fun statusText(d: DeviceView): String = when (d.status) {
    DeviceStatus.CONNECTED -> buildString {
        append(if (d.suspended) "Connected · paused" else "Connected")
        d.connectionMethod?.let { append(" · $it") }
        d.quality?.let { q -> append(" · ${q.label}") }
    }
    DeviceStatus.CONNECTING -> "Connecting…"
    DeviceStatus.PAIRING -> "Pairing…"
    DeviceStatus.DISCONNECTED -> when {
        d.usb -> "Not connected · on the USB cable"
        d.nearby -> "Not connected · nearby"
        d.lastSeen != null -> "Not connected · last seen ${ago(d.lastSeen!!)}"
        else -> "Not connected"
    }
    DeviceStatus.AVAILABLE -> if (d.usb) "Not paired · on the USB cable" else "Not paired · nearby"
}

private val dateTime = SimpleDateFormat("d MMM yyyy, HH:mm")
internal fun dateTime(t: Long): String = dateTime.format(Date(t))

/** A device on the Home page: what it is, its state, and the one or two things you'd do with it. */
@Composable
internal fun CompactDeviceCard(d: DeviceView, ctx: AppCtx) {
    var hover by remember { mutableStateOf(false) }
    XoCard(
        Modifier.fileDrop(d.status == DeviceStatus.CONNECTED && !d.browser, { hover = it }) { ctx.sendFiles(d, it) },
        padding = 18.dp, gap = 14.dp, highlight = if (hover) Xo.ActionText else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeviceIcon(deviceIcon(d), statusColor(d))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = Xo.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(statusText(d), style = Xo.Caption, color = Xo.Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            XoIconButton(XoIcons.Next, "Details of ${d.name}", { ctx.openDevice(d.id) }, tint = Xo.Subtle)
        }
        if (hover) {
            Text("Drop to send to ${d.name}", style = Xo.Label, color = Xo.ActionText)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (d.status) {
                // A browser (web viewer) only uses the screen, mouse and keyboard: nothing to send it.
                DeviceStatus.CONNECTED -> if (d.browser) {
                    Text("Web viewer: shows this screen in the browser", style = Xo.Caption, color = Xo.Subtle)
                } else {
                    Button(onClick = { ctx.send(d, false) }, icon = XoIcons.Send) { Text("Send files") }
                    OutlinedButton(onClick = { ctx.send(d, true) }, icon = XoIcons.Folder) { Text("Folder") }
                }
                DeviceStatus.AVAILABLE -> Button(onClick = { ctx.node.connectToDevice(d.id) }, icon = XoIcons.Plus) { Text("Pair") }
                DeviceStatus.DISCONNECTED -> if (d.browser) {
                    Text("Connects when the web viewer is opened on it", style = Xo.Caption, color = Xo.Subtle)
                } else {
                    OutlinedButton(onClick = { ctx.node.connectToDevice(d.id) }, enabled = d.canConnect, icon = XoIcons.Refresh) { Text("Reconnect") }
                }
                DeviceStatus.CONNECTING -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text("Connecting…", style = Xo.Caption, color = Xo.Subtle) }
                DeviceStatus.PAIRING -> Text("Confirm the pairing code in the open dialog.", style = Xo.Caption, color = Xo.Subtle)
            }
        }
        if (d.status == DeviceStatus.CONNECTED && !d.browser) Text("Tip: drag files onto this card to send them.", style = Xo.Small, color = Xo.Faint)
    }
}

// ---------------------------------------------------------------- devices page

@Composable
internal fun DevicesPage(ctx: AppCtx, devices: List<DeviceView>, selected: String?, onSelect: (String?) -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var historyDevice by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.DEVICES) {
            PillTabs(listOf("Devices", "Connection history"), tab, { tab = it }, icons = listOf(XoIcons.Laptop, XoIcons.History))
        }
        if (tab == 1) {
            ConnectionHistory(ctx, devices, historyDevice, Modifier.weight(1f))
            return@Column
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val twoPane = maxWidth >= 860.dp
            val current = devices.firstOrNull { it.id == selected }
            if (twoPane) {
                Row(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    DeviceListPane(ctx, devices, selected, onSelect, Modifier.width(330.dp).fillMaxHeight())
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (current != null) {
                            DeviceDetails(current, ctx) { historyDevice = current.id; tab = 1 }
                        } else {
                            EmptyState(
                                XoIcons.Laptop, "Choose a device",
                                "Select a device on the left to see what it is, how it's connected, what it may do here, and its connection history.",
                            )
                        }
                    }
                }
            } else if (current != null) {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    TextButton(onClick = { onSelect(null) }, icon = XoIcons.Back) { Text("All devices") }
                    DeviceDetails(current, ctx) { historyDevice = current.id; tab = 1 }
                }
            } else {
                DeviceListPane(ctx, devices, selected, onSelect, Modifier.fillMaxSize().padding(horizontal = 24.dp))
            }
        }
    }
}

@Composable
private fun DeviceListPane(ctx: AppCtx, devices: List<DeviceView>, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier) {
    var query by remember { mutableStateOf("") }
    val shown = devices.filter { query.isBlank() || it.name.contains(query, true) || it.os.contains(query, true) || it.id.contains(query, true) }
    val groups = listOf(
        "Connected" to shown.filter { it.status == DeviceStatus.CONNECTED || it.status == DeviceStatus.CONNECTING || it.status == DeviceStatus.PAIRING },
        "Trusted, not connected" to shown.filter { it.status == DeviceStatus.DISCONNECTED },
        "Nearby, not paired" to shown.filter { it.status == DeviceStatus.AVAILABLE },
    )
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { XoField(query, { query = it }, Modifier.fillMaxWidth().padding(bottom = 6.dp), placeholder = "Search devices", leading = XoIcons.Search) }
        if (devices.isEmpty()) {
            item {
                EmptyState(
                    XoIcons.Wifi, "Looking for devices…",
                    "Open X Omnicron on your other device. Devices on the same Wi-Fi or hotspot, or on a USB cable, appear here by themselves.",
                ) { OutlinedButton(onClick = { ctx.node.scan() }, icon = XoIcons.Refresh) { Text("Search again") } }
            }
        }
        for ((title, list) in groups) {
            if (list.isEmpty()) continue
            item(key = "h$title") { SectionLabel("$title · ${list.size}", Modifier.padding(top = 10.dp, bottom = 2.dp, start = 4.dp)) }
            items(list, key = { "d" + it.id }) { d -> DeviceRow(d, d.id == selected) { onSelect(d.id) } }
        }
        if (devices.isNotEmpty() && devices.none { it.status == DeviceStatus.AVAILABLE }) {
            item {
                Row(Modifier.padding(top = 12.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spinner(14.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Looking for new devices nearby…", style = Xo.Small, color = Xo.Subtle)
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(d: DeviceView, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().clip(Xo.Field).focusRing(source, Xo.Field)
            .background(if (selected) Xo.ActionSoft else if (hovered) Xo.Elevated else Xo.Surface)
            .border(1.dp, if (selected) Xo.ActionText.copy(alpha = 0.5f) else Xo.Border, Xo.Field)
            .selectable(selected, interactionSource = source, indication = androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(deviceIcon(d), statusColor(d), size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(d.name, style = Xo.Emphasis, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(statusText(d), style = Xo.Small, color = Xo.Subtle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (d.usb) Icon(XoIcons.Usb, "USB", tint = Xo.Subtle, modifier = Modifier.size(18.dp))
        if (d.pendingAccess.isNotEmpty() || d.status == DeviceStatus.PAIRING) Dot(Xo.Warn)
    }
}

// ---------------------------------------------------------------- device details

@Composable
private fun DeviceDetails(d: DeviceView, ctx: AppCtx, onFullHistory: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    var renaming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var dropHover by remember { mutableStateOf(false) }
    val log by ctx.node.securityLog.events.collectAsState()
    val mine = remember(log, d.id) { log.filter { it.deviceId == d.id } }
    val clipPeers by ctx.clipboard.peers.collectAsState()
    val det = d.details

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .fileDrop(d.status == DeviceStatus.CONNECTED && !d.browser, { dropHover = it }) { ctx.sendFiles(d, it) },
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Who it is, how it's doing, and what you can do.
        XoCard(gap = 16.dp, highlight = if (dropHover) Xo.ActionText else null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DeviceIcon(deviceIcon(d), statusColor(d), size = 60.dp)
                Spacer(Modifier.width(18.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(d.name, style = Xo.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (d.alias != null) Text("Calls itself “${d.reportedName}”", style = Xo.Caption, color = Xo.Subtle)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Badge(statusText(d).substringBefore(" ·"), statusColor(d).let { if (it == Xo.Faint) Xo.Subtle else it })
                        when {
                            d.trusted && d.status == DeviceStatus.CONNECTED -> Badge("Identity verified", Xo.Ok, icon = XoIcons.ShieldCheck)
                            d.trusted -> Badge("Trusted", Xo.Subtle, icon = XoIcons.Shield)
                            else -> Badge("Not trusted", Xo.Warn, icon = XoIcons.ShieldAlert)
                        }
                        d.connectionMethod?.takeIf { d.status == DeviceStatus.CONNECTED }?.let {
                            Badge(it, Xo.Subtle, icon = if (it == "USB cable") XoIcons.Usb else XoIcons.Wifi)
                        }
                    }
                }
            }
            if (dropHover) Notice("Drop to send these files to ${d.name}", Xo.Info, XoIcons.Send)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (d.status) {
                    DeviceStatus.CONNECTED -> {
                        if (!d.browser) {
                            Button(onClick = { ctx.send(d, false) }, icon = XoIcons.Send) { Text("Send files") }
                            OutlinedButton(onClick = { ctx.send(d, true) }, icon = XoIcons.Folder) { Text("Send folder") }
                            OutlinedButton(onClick = { ctx.openMessages(d.id) }, icon = XoIcons.Message) { Text("Message") }
                        }
                        OutlinedButton(onClick = { ctx.node.suspendSession(d.id, !d.suspended) }, icon = if (d.suspended) XoIcons.Play else XoIcons.Pause) {
                            Text(if (d.suspended) "Resume" else "Pause")
                        }
                        OutlinedButton(onClick = { ctx.node.disconnect(d.id) }, icon = XoIcons.Unlink) { Text("Disconnect") }
                    }
                    DeviceStatus.DISCONNECTED -> if (d.browser) {
                        Text("A browser connects by itself when the web viewer is opened on it.", style = Xo.Caption, color = Xo.Subtle)
                    } else {
                        Button(onClick = { ctx.node.connectToDevice(d.id) }, enabled = d.canConnect, icon = XoIcons.Refresh) { Text("Reconnect") }
                        if (!d.canConnect) Text("Not nearby right now. It reconnects by itself when it's back.", style = Xo.Caption, color = Xo.Subtle, modifier = Modifier.align(Alignment.CenterVertically))
                    }
                    DeviceStatus.AVAILABLE -> Button(onClick = { ctx.node.connectToDevice(d.id) }, icon = XoIcons.Plus) { Text("Pair with ${d.name}") }
                    DeviceStatus.CONNECTING -> Row(verticalAlignment = Alignment.CenterVertically) { Spinner(); Spacer(Modifier.width(10.dp)); Text("Connecting…", style = Xo.Caption) }
                    DeviceStatus.PAIRING -> Text("Confirm the pairing code in the dialog.", style = Xo.Caption, color = Xo.Subtle)
                }
                if (d.trusted) TextButton(onClick = { renaming = true }, icon = XoIcons.Edit) { Text("Rename") }
            }
            if (d.suspended) Text("Paused: ${d.name} stays connected but can't use any feature until you resume.", style = Xo.Caption, color = Xo.Warn)
            d.error?.takeIf { d.status != DeviceStatus.CONNECTED }?.let { Notice(it, Xo.Bad, XoIcons.Alert, "Last connection attempt failed") }
        }

        if (d.trusted) PermissionsCard(d, ctx, clipPeers[d.id])

        DetailSection("Device", XoIcons.Info) {
            InfoRow("Type", if (deviceIcon(d) == XoIcons.Phone) "Phone or tablet" else "Computer")
            InfoRow("Operating system", det?.osVersion ?: d.os)
            InfoRow("Model", det?.model)
            InfoRow("Manufacturer", det?.manufacturer)
            InfoRow("X Omnicron version", det?.appVersion)
            InfoRow("Device ID", d.id, mono = true)
        }
        DetailSection("Hardware and display", XoIcons.Chip) {
            if (det == null) {
                Text(
                    if (d.trusted) "${d.name} hasn't shared its details. It shares them only if its user allows it (Settings, Privacy), and only with trusted devices."
                    else "Details are shared only between paired devices.",
                    style = Xo.Caption, color = Xo.Subtle,
                )
            } else {
                InfoRow("Processor", listOfNotNull(det.arch, det.cpuCores?.let { "$it cores" }).joinToString(" · ").ifEmpty { null })
                InfoRow("Memory", det.memoryMb?.let { if (it >= 1024) "%.1f GB".format(it / 1024.0) else "$it MB" })
                InfoRow("Screen", det.screen)
                InfoRow("Refresh rate", det.refreshHz?.let { "$it Hz" })
                InfoRow("Can do", det.capabilities.joinToString(", ").ifEmpty { null })
            }
        }
        DetailSection("Connection", if (d.usb) XoIcons.Usb else XoIcons.Wifi) {
            InfoRow("Status", statusText(d))
            InfoRow("Connected by", d.connectionMethod ?: if (d.usb) "USB cable available" else null)
            InfoRow("Address", d.host?.let { h -> d.port?.let { "$h:$it" } ?: h }, mono = true)
            d.connectedSince?.let {
                InfoRow("Connected since", dateTime(it))
                InfoRow("This session", duration(now - it))
            }
            InfoRow("Last connected", d.lastSeen?.let { "${dateTime(it)} (${ago(it)})" } ?: if (d.status == DeviceStatus.CONNECTED) "Now" else null)
            InfoRow("Response time", d.rttMs?.let { "$it ms · ${d.quality?.label}" })
            InfoRow("Session ID", d.sessionId, mono = true)
        }
        DetailSection("Security", XoIcons.Shield) {
            InfoRow(
                "Identity",
                when {
                    d.trusted && d.status == DeviceStatus.CONNECTED -> "Verified: it proved it holds the key pinned at pairing"
                    d.trusted -> "Key pinned at pairing; checked at every connection"
                    else -> "Not paired: no key pinned yet"
                },
                valueColor = if (d.trusted && d.status == DeviceStatus.CONNECTED) Xo.Ok else Xo.Ink,
            )
            InfoRow("Trust", if (d.trusted) "Trusted device" else "Not trusted")
            InfoRow("Paired on", d.pairedAt?.let(::dateTime))
            InfoRow("Encryption", d.security?.let { "$it + AES-256-GCM per message" } ?: if (d.status == DeviceStatus.CONNECTED) null else "Applies while connected")
            InfoRow("Last authenticated", mine.lastOrNull { it.kind == EventKind.SESSION_START.name }?.ts?.let(::dateTime))
            val events = mine.filter { it.kind != EventKind.SESSION_START.name && it.kind != EventKind.SESSION_END.name }.takeLast(5).reversed()
            if (events.isNotEmpty()) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Xo.Border)
                SectionLabel("Recent security events")
                events.forEach { EventLine(it) }
            }
        }
        DetailSection("Connection history", XoIcons.History) {
            val sessions = remember(log) { ctx.node.securityLog.sessions(ctx.node.liveSessionIds()).filter { it.deviceId == d.id } }
            if (sessions.isEmpty()) {
                Text("No sessions recorded yet. Each connection is recorded here, only on this computer.", style = Xo.Caption, color = Xo.Subtle)
            } else {
                InfoRow("First connection", dateTime(sessions.last().start))
                InfoRow("Sessions", "${sessions.size} · ${duration(sessions.sumOf { (it.end ?: now) - it.start })} in total")
                sessions.take(4).forEach { SessionLine(it, now) }
                TextButton(onClick = onFullHistory, icon = XoIcons.Next) { Text("Full history of ${d.name}") }
            }
        }
        if (d.trusted) {
            DetailSection("Remove", XoIcons.Trash) {
                Text("Removing ends its access at once and forgets its key. It would have to pair again, with your approval.", style = Xo.Caption, color = Xo.Subtle)
                OutlinedButton(onClick = { removing = true }, icon = XoIcons.Trash) { Text("Remove ${d.name}…", color = Xo.Bad) }
            }
        }
        Spacer(Modifier.heightIn(min = 16.dp))
    }

    if (renaming) {
        var alias by remember(d.id) { mutableStateOf(d.alias ?: "") }
        AlertDialog(
            onDismissRequest = { renaming = false },
            containerColor = Xo.Surface,
            title = { Text("Rename ${d.reportedName}", style = Xo.Heading) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("This name is only used on this computer. Leave it empty to use the device's own name.", style = Xo.Caption, color = Xo.Subtle)
                    XoField(alias, { alias = it }, Modifier.fillMaxWidth(), label = "Name")
                }
            },
            confirmButton = { Button(onClick = { ctx.node.setAlias(d.id, alias); renaming = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } },
        )
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            containerColor = Xo.Surface,
            icon = { Icon(XoIcons.Trash, null, tint = Xo.Bad) },
            title = { Text("Remove ${d.name}?", style = Xo.Heading) },
            text = { Text("${d.name} is disconnected, its access ends and its key is forgotten. To connect again it must pair, and you must approve it.") },
            confirmButton = { Button(onClick = { ctx.node.revoke(d.id); removing = false }, colors = dangerButtonColors(), icon = XoIcons.Trash) { Text("Remove device") } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun DetailSection(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    XoCard(gap = 4.dp) {
        Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Xo.Subtle, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, style = Xo.Title)
        }
        content()
    }
}

/** Per-feature permissions: allowed, ask every time, or blocked. Each is independent of the others. */
@Composable
private fun PermissionsCard(d: DeviceView, ctx: AppCtx, clip: xo.core.clipboard.ClipboardPeer?) {
    DetailSection("What ${d.name} may do here", XoIcons.Key) {
        Text(
            "Each permission is separate: allowing one never allows another." +
                if (d.browser) " A web browser can only use the screen, the mouse and the keyboard." else "",
            style = Xo.Caption, color = Xo.Subtle, modifier = Modifier.padding(bottom = 6.dp),
        )
        val features = Feature.ALL.filter {
            if (d.browser && it !in listOf(Feature.SCREEN, Feature.REMOTE_CONTROL, Feature.KEYBOARD)) return@filter false
            when (it) {
                Feature.SCREEN -> ctx.screen.canShare
                Feature.REMOTE_CONTROL, Feature.KEYBOARD -> ctx.remote.canBeControlled
                // A computer has no notifications to forward; phones forward theirs (set on the phone).
                Feature.NOTIFICATIONS -> ctx.notifications.canForward
                else -> true
            }
        }
        features.forEachIndexed { i, f ->
            if (i > 0) HorizontalDivider(color = Xo.Border)
            val a = d.access[f] ?: Feature.default(f)
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(Modifier.weight(1f).widthIn(min = 220.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(featureIcon(f), null, tint = Xo.Subtle, modifier = Modifier.size(Xo.IconSize))
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(Feature.label(f), style = Xo.Emphasis)
                            Text(permissionDetail(f, a, d, clip), style = Xo.Caption, color = if (a == Access.ALLOWED && f in listOf(Feature.SCREEN, Feature.REMOTE_CONTROL, Feature.KEYBOARD)) Xo.Warn else Xo.Subtle)
                        }
                    }
                    val options = if (Feature.canAsk(f)) Access.entries.toList() else listOf(Access.ALLOWED, Access.BLOCKED)
                    AccessPicker(options, a) { ctx.node.setAccess(d.id, f, it) }
                }
            }
        }
        if (Feature.KEYBOARD in features && (d.access[Feature.KEYBOARD] ?: Access.BLOCKED) != Access.BLOCKED && d.access[Feature.REMOTE_CONTROL] == Access.BLOCKED) {
            Text("Typing also needs mouse control to be allowed or asked.", style = Xo.Small, color = Xo.Subtle)
        }
    }
}

@Composable
private fun AccessPicker(options: List<Access>, selected: Access, onSelect: (Access) -> Unit) {
    Row(Modifier.clip(Xo.Pill).background(Xo.Elevated).padding(3.dp)) {
        options.forEach { o ->
            val on = o == selected
            val color = when (o) {
                Access.ALLOWED -> Xo.Ok
                Access.ASK -> Xo.ActionText
                Access.BLOCKED -> Xo.Subtle
            }
            Row(
                Modifier.heightIn(min = 36.dp).clip(Xo.Pill)
                    .background(if (on) Xo.Surface else Color.Transparent)
                    .then(if (on) Modifier.border(1.dp, Xo.Border, Xo.Pill) else Modifier)
                    .selectable(on, role = Role.RadioButton) { onSelect(o) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (on) { Dot(color, 8.dp); Spacer(Modifier.width(7.dp)) }
                Text(if (o == Access.ASK) "Ask" else o.label, style = Xo.Label, color = if (on) Xo.Ink else Xo.Subtle)
            }
        }
    }
}

private fun featureIcon(f: String) = when (f) {
    Feature.FILES -> XoIcons.Download
    Feature.CLIPBOARD -> XoIcons.Clipboard
    Feature.SCREEN -> XoIcons.Monitor
    Feature.REMOTE_CONTROL -> XoIcons.Mouse
    Feature.KEYBOARD -> XoIcons.Keyboard
    Feature.MESSAGES -> XoIcons.Message
    Feature.NOTIFICATIONS -> XoIcons.Bell
    else -> XoIcons.Key
}

private fun permissionDetail(f: String, a: Access, d: DeviceView, clip: xo.core.clipboard.ClipboardPeer?): String = when (f) {
    Feature.FILES -> when (a) {
        Access.ALLOWED -> "Files from ${d.name} are accepted without asking."
        Access.ASK -> "You accept or decline each transfer."
        Access.BLOCKED -> "Transfers from ${d.name} are declined."
    }
    Feature.CLIPBOARD -> when {
        a != Access.ALLOWED -> "Copied text stays on this computer."
        d.status != DeviceStatus.CONNECTED -> "On. Works while ${d.name} is connected."
        clip?.enabledThere == false -> "On here. ${d.name} must turn it on too."
        clip?.active == true -> "Active" + (clip.lastReceivedAt?.let { " · last text ${ago(it)}" } ?: "")
        else -> "On."
    }
    Feature.SCREEN -> when (a) {
        Access.ALLOWED -> "${d.name} can show this screen (mirror or second monitor). A banner shows while it does."
        Access.ASK -> "You're asked each time ${d.name} wants to show this screen."
        Access.BLOCKED -> "${d.name} can't see this screen."
    }
    Feature.REMOTE_CONTROL -> when (a) {
        Access.ALLOWED -> "${d.name} can move the mouse and click. A banner shows while it does."
        Access.ASK -> "You're asked when ${d.name} starts controlling."
        Access.BLOCKED -> "${d.name} can't move the mouse."
    }
    Feature.KEYBOARD -> when (a) {
        Access.ALLOWED -> "${d.name} can type text and press keys and shortcuts."
        Access.ASK -> "You're asked when ${d.name} first types."
        Access.BLOCKED -> "${d.name} can't type here."
    }
    Feature.MESSAGES -> when (a) {
        Access.ALLOWED -> "Text and links from ${d.name} are shown under Messages. Links open only if you click them."
        Access.ASK -> "You're asked before a message from ${d.name} is shown."
        Access.BLOCKED -> "Messages from ${d.name} are refused."
    }
    else -> a.label
}
