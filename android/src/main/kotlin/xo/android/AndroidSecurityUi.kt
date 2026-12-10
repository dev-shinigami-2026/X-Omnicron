package xo.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.OmnicronNode
import xo.core.security.ConnectionPassword
import xo.core.security.EventKind
import xo.core.security.SecurityEvent
import xo.core.security.SecurityLog
import xo.core.security.SessionRecord
import xo.core.service.Access
import xo.core.service.Feature
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal fun dateTime(t: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(t))
private fun timeOnly(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))
private fun dayLabel(t: Long): String {
    val c = Calendar.getInstance()
    val today = c.apply { timeInMillis = System.currentTimeMillis(); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
    return when {
        t >= today -> "Today"
        t >= today - 86_400_000 -> "Yesterday"
        else -> SimpleDateFormat("EEEE d MMMM yyyy", Locale.getDefault()).format(Date(t))
    }
}

internal fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s} s"
        s < 3600 -> "${s / 60} min"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}

// ---------------------------------------------------------------- pairing

/** A pairing in progress: the code to compare and, when this phone asks for one, the connection password. */
@Composable
internal fun PairingCard(d: DeviceView, node: OmnicronNode) {
    var pw by remember(d.id) { mutableStateOf("") }
    XoCard(padding = 20.dp, gap = 10.dp, highlight = Xo.ActionText) {
        Badge(if (d.incoming) "Pairing request" else "Pairing", icon = XoIcons.Shield)
        Text(if (d.incoming) "${d.name} wants to pair" else "Pairing with ${d.name}", style = Xo.Heading)
        Text(listOfNotNull(d.os, d.connectionMethod ?: d.host).joinToString(" · "), style = Xo.Caption, color = Muted)
        Text("Check that ${d.name} shows the same code:", style = Xo.Body)
        Text(
            d.pairingCode?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "--- ---",
            style = Xo.Display.copy(fontSize = 48.sp, lineHeight = 56.sp, letterSpacing = 0.06.em),
            fontFamily = Xo.Mono.fontFamily,
        )
        if (d.passwordNeeded && !d.passwordVerified && !d.incoming) {
            Text("${d.name} has a connection password. Enter it to pair; it's checked without being sent.", style = Xo.Caption, color = Muted)
            XoField(pw, { pw = it }, Modifier.fillMaxWidth(), label = "Connection password", password = true, leading = XoIcons.Lock)
            d.error?.let { Text(it, style = Xo.Caption, color = Bad) }
        }
        if (d.passwordVerified) StatusDot(Ok, "Password accepted")
        when {
            d.localAccepted && !d.remoteAccepted -> Text("Confirmed here. Waiting for ${d.name}…", style = Xo.Caption, color = Warn)
            !d.localAccepted && d.remoteAccepted -> Text("${d.name} has confirmed.", style = Xo.Caption, color = Ok)
            else -> Unit
        }
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val needPw = d.passwordNeeded && !d.passwordVerified && !d.incoming
            Button(
                onClick = {
                    if (needPw) node.submitPassword(d.id, pw.toCharArray())
                    node.acceptPairing(d.id)
                    pw = ""
                },
                enabled = !d.localAccepted && (!needPw || pw.isNotEmpty()),
                icon = XoIcons.Check,
            ) { Text("Codes match · Pair") }
            OutlinedButton(onClick = { node.rejectPairing(d.id) }) { Text("Don't pair") }
        }
    }
}

/** Asked when a device with an "Ask every time" permission wants to use it. */
@Composable
internal fun AccessDialog(deviceId: String, name: String, feature: String, node: OmnicronNode, onDone: () -> Unit) {
    var remember by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { node.answerAccess(deviceId, feature, false); onDone() },
        containerColor = Xo.Surface,
        icon = { Icon(featureIcon(feature), null, tint = Xo.ActionText) },
        title = { Text("Allow $name to ${askVerb(feature)}?", style = Xo.Heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("You chose to be asked each time for ${Feature.label(feature).lowercase()}.", style = Xo.Body)
                Row(
                    Modifier.fillMaxWidth().toggleable(remember, role = Role.Checkbox) { remember = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(remember, null, colors = CheckboxDefaults.colors(checkedColor = Xo.Action))
                    Spacer(Modifier.width(8.dp))
                    Text("Remember my answer for $name", style = Xo.Caption)
                }
            }
        },
        confirmButton = { Button(onClick = { node.answerAccess(deviceId, feature, true, remember); onDone() }) { Text("Allow") } },
        dismissButton = { TextButton(onClick = { node.answerAccess(deviceId, feature, false, remember); onDone() }) { Text("Don't allow") } },
    )
}

private fun askVerb(f: String) = when (f) {
    Feature.FILES -> "send files"
    Feature.CLIPBOARD -> "share the clipboard"
    Feature.SCREEN -> "see this screen"
    Feature.REMOTE_CONTROL -> "control this device"
    Feature.KEYBOARD -> "type on this device"
    Feature.MESSAGES -> "send you a message"
    Feature.NOTIFICATIONS -> "see your notifications"
    else -> "use ${Feature.label(f).lowercase()}"
}

internal fun featureIcon(f: String) = when (f) {
    Feature.FILES -> XoIcons.Download
    Feature.CLIPBOARD -> XoIcons.Clipboard
    Feature.SCREEN -> XoIcons.Monitor
    Feature.REMOTE_CONTROL -> XoIcons.Mouse
    Feature.KEYBOARD -> XoIcons.Keyboard
    Feature.MESSAGES -> XoIcons.Message
    Feature.NOTIFICATIONS -> XoIcons.Bell
    else -> XoIcons.Key
}

// ---------------------------------------------------------------- device details

/** Everything about one device: what it may do on this phone, its details, connection and history. */
@Composable
internal fun DeviceInfoScreen(d: DeviceView, node: OmnicronNode, onBack: () -> Unit, onRename: () -> Unit, onRemove: () -> Unit) {
    BackHandler(onBack = onBack)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val log by node.securityLog.events.collectAsStateWithLifecycle()
    val mine = remember(log, d.id) { log.filter { it.deviceId == d.id } }
    val sessions = remember(log) { node.securityLog.sessions(node.liveSessionIds()).filter { it.deviceId == d.id } }
    val det = d.details

    SubScreen(d.name, onBack) {
        item {
            XoCard(padding = 20.dp, gap = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DeviceIcon(phoneDeviceIcon(d), deviceStatusColor(d), size = 56.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(d.name, style = Xo.Heading, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (d.alias != null) Text("Calls itself “${d.reportedName}”", style = Xo.Caption, color = Muted)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        d.trusted && d.status == DeviceStatus.CONNECTED -> Badge("Identity verified", Ok, icon = XoIcons.ShieldCheck)
                        d.trusted -> Badge("Trusted", Xo.Subtle, icon = XoIcons.Shield)
                        else -> Badge("Not trusted", Warn, icon = XoIcons.ShieldAlert)
                    }
                    d.connectionMethod?.takeIf { d.status == DeviceStatus.CONNECTED }?.let {
                        Badge(it, Xo.Subtle, icon = if (d.usb) XoIcons.Usb else XoIcons.Wifi)
                    }
                    if (d.suspended) Badge("Paused", Warn, icon = XoIcons.Pause)
                }
                if (d.status == DeviceStatus.CONNECTED) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { node.suspendSession(d.id, !d.suspended) }, icon = if (d.suspended) XoIcons.Play else XoIcons.Pause) {
                            Text(if (d.suspended) "Resume" else "Pause")
                        }
                        OutlinedButton(onClick = { node.disconnect(d.id) }, icon = XoIcons.Unlink) { Text("Disconnect") }
                    }
                    if (d.suspended) Text("Paused: ${d.name} stays connected but can't use any feature until you resume.", style = Xo.Caption, color = Warn)
                }
                if (d.trusted) TextButton(onClick = onRename, icon = XoIcons.Edit) { Text("Rename") }
            }
        }
        if (d.trusted) item { PhonePermissions(d, node) }
        item {
            Section("Device", XoIcons.Info) {
                InfoRow("Operating system", det?.osVersion ?: d.os)
                InfoRow("Model", det?.model)
                InfoRow("Manufacturer", det?.manufacturer)
                InfoRow("X Omnicron version", det?.appVersion)
                InfoRow("Device ID", d.id, mono = true)
            }
        }
        item {
            Section("Hardware and display", XoIcons.Chip) {
                if (det == null) {
                    Text(
                        if (d.trusted) "${d.name} hasn't shared its details. It shares them only if its user allows it, and only with trusted devices."
                        else "Details are shared only between paired devices.",
                        style = Xo.Caption, color = Muted,
                    )
                } else {
                    InfoRow("Processor", listOfNotNull(det.arch, det.cpuCores?.let { "$it cores" }).joinToString(" · ").ifEmpty { null })
                    InfoRow("Memory", det.memoryMb?.let { if (it >= 1024) "%.1f GB".format(it / 1024.0) else "$it MB" })
                    InfoRow("Screen", det.screen)
                    InfoRow("Refresh rate", det.refreshHz?.let { "$it Hz" })
                    InfoRow("Can do", det.capabilities.joinToString(", ").ifEmpty { null })
                }
            }
        }
        item {
            Section("Connection", if (d.usb) XoIcons.Usb else XoIcons.Wifi) {
                InfoRow("Connected by", d.connectionMethod)
                InfoRow("Address", d.host?.let { h -> d.port?.let { "$h:$it" } ?: h }, mono = true)
                d.connectedSince?.let {
                    InfoRow("Connected since", dateTime(it))
                    InfoRow("This session", duration(now - it))
                }
                InfoRow("Response time", d.rttMs?.let { "$it ms · ${d.quality?.label}" })
                InfoRow("Encryption", d.security?.let { "$it + AES-256-GCM" })
                InfoRow("Paired on", d.pairedAt?.let(::dateTime))
                InfoRow("Session ID", d.sessionId, mono = true)
            }
        }
        item {
            Section("Connection history", XoIcons.History) {
                if (sessions.isEmpty()) {
                    Text("No sessions recorded yet. Each connection is recorded here, only on this phone.", style = Xo.Caption, color = Muted)
                } else {
                    InfoRow("First connection", dateTime(sessions.last().start))
                    InfoRow("Sessions", "${sessions.size} · ${duration(sessions.sumOf { (it.end ?: now) - it.start })} in total")
                    sessions.take(5).forEach { SessionLine(it, now) }
                }
                val events = mine.filter { it.kind != EventKind.SESSION_START.name && it.kind != EventKind.SESSION_END.name }.takeLast(5).reversed()
                if (events.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Xo.Border)
                    SectionLabel("Recent security events")
                    events.forEach { EventLine(it) }
                }
            }
        }
        if (d.trusted) item {
            Section("Remove", XoIcons.Trash) {
                Text("Removing ends its access at once and forgets its key. It would have to pair again, with your approval.", style = Xo.Caption, color = Muted)
                OutlinedButton(onClick = onRemove, icon = XoIcons.Trash) { Text("Remove ${d.name}…", color = Bad) }
            }
        }
    }
}

/** The phone can receive files and share the clipboard; the other features are things the phone does to computers. */
@Composable
private fun PhonePermissions(d: DeviceView, node: OmnicronNode) {
    Section("What ${d.name} may do on this phone", XoIcons.Key) {
        Text("Each permission is separate: allowing one never allows another.", style = Xo.Caption, color = Muted)
        val context = androidx.compose.ui.platform.LocalContext.current
        // Re-checked each time the screen comes back (the user may have just changed it in Android's settings).
        var accessGranted by remember { mutableStateOf(PhoneNotifications.accessGranted(context)) }
        androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
            accessGranted = PhoneNotifications.accessGranted(context)
            onPauseOrDispose { }
        }
        listOf(Feature.FILES, Feature.MESSAGES, Feature.CLIPBOARD, Feature.NOTIFICATIONS).forEachIndexed { i, f ->
            if (i > 0) HorizontalDivider(color = Xo.Border)
            val a = d.access[f] ?: Feature.default(f)
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(featureIcon(f), null, tint = Xo.Subtle, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(Feature.label(f), style = Xo.Emphasis)
                        Text(
                            when (f) {
                                Feature.FILES -> when (a) {
                                    Access.ALLOWED -> "Files from ${d.name} are saved without asking."
                                    Access.ASK -> "You accept or decline each transfer."
                                    Access.BLOCKED -> "Transfers from ${d.name} are declined."
                                }
                                Feature.MESSAGES -> when (a) {
                                    Access.ALLOWED -> "Text and links from ${d.name} are shown. Links open only if you tap them."
                                    Access.ASK -> "You're asked before a message from ${d.name} is shown."
                                    Access.BLOCKED -> "Messages from ${d.name} are refused."
                                }
                                Feature.NOTIFICATIONS -> when {
                                    a != Access.ALLOWED -> "Your notifications stay on this phone."
                                    !accessGranted -> "Allowed, but Android hasn't given X Omnicron notification access yet."
                                    else -> "Notifications shown here also appear on ${d.name} while connected, and can be dismissed from there. " +
                                        "They may include messages and sign-in codes: allow only your own devices."
                                }
                                else -> if (a == Access.ALLOWED) "Copied text is shared both ways while connected." else "Copied text stays on this phone."
                            },
                            style = Xo.Caption, color = if (f == Feature.NOTIFICATIONS && a == Access.ALLOWED && !accessGranted) Warn else Muted,
                        )
                    }
                }
                if (f == Feature.NOTIFICATIONS && a == Access.ALLOWED && !accessGranted) {
                    OutlinedButton(onClick = { PhoneNotifications.openAccessSettings(context) }, icon = XoIcons.Bell) { Text("Turn on notification access") }
                }
                AccessPicker(if (Feature.canAsk(f)) Access.entries.toList() else listOf(Access.ALLOWED, Access.BLOCKED), a) { node.setAccess(d.id, f, it) }
            }
        }
    }
}

@Composable
private fun AccessPicker(options: List<Access>, selected: Access, onSelect: (Access) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(Xo.Pill).background(Xo.Elevated).padding(3.dp)) {
        options.forEach { o ->
            val on = o == selected
            val color = when (o) {
                Access.ALLOWED -> Ok
                Access.ASK -> Xo.ActionText
                Access.BLOCKED -> Xo.Subtle
            }
            Row(
                Modifier.weight(1f).heightIn(min = 44.dp).clip(Xo.Pill)
                    .background(if (on) Xo.Surface else Color.Transparent)
                    .then(if (on) Modifier.border(1.dp, Xo.Border, Xo.Pill) else Modifier)
                    .selectable(on, role = Role.RadioButton) { onSelect(o) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (on) { Dot(color, 8.dp); Spacer(Modifier.width(7.dp)) }
                Text(if (o == Access.ASK) "Ask" else o.label, style = Xo.Label, color = if (on) Xo.Ink else Xo.Subtle)
            }
        }
    }
}

@Composable
private fun SessionLine(s: SessionRecord, now: Long) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (s.end == null) Ok else Xo.Faint)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("${dateTime(s.start)} · ${duration((s.end ?: now) - s.start)}", style = Xo.Caption, color = Xo.Ink)
            Text(
                listOfNotNull(s.method, if (s.incoming) "they connected" else "this phone connected", s.endReason?.takeIf { s.end != null }).joinToString(" · "),
                style = Xo.Small, color = Muted,
            )
        }
    }
}

@Composable
private fun EventLine(e: SecurityEvent) {
    val k = e.eventKind
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Dot(if (k?.alert == true) Bad else Xo.Subtle, 8.dp, )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(listOfNotNull(k?.label ?: e.kind, e.deviceName).joinToString(" · "), style = Xo.Caption, color = if (k?.alert == true) Bad else Xo.Ink)
            Text(listOfNotNull(dateTime(e.ts), e.detail).joinToString(" · "), style = Xo.Small, color = Muted)
        }
    }
}

@Composable
private fun Section(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    XoCard(padding = 20.dp, gap = 4.dp) {
        Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Xo.Subtle, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, style = Xo.Title)
        }
        content()
    }
}

/** A full-screen page with a back button and a title, laid out for phones and tablets. */
@Composable
internal fun SubScreen(title: String, onBack: () -> Unit, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).wrapContentWidth().widthIn(max = 760.dp).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onBack, icon = XoIcons.Back) { Text("Back") }
                }
                Text(title, style = Xo.Display, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            content()
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

internal fun phoneDeviceIcon(d: DeviceView) =
    if (d.os.contains("android", ignoreCase = true) || d.os.contains("ios", ignoreCase = true)) XoIcons.Phone else XoIcons.Laptop

internal fun deviceStatusColor(d: DeviceView): Color = when (d.status) {
    DeviceStatus.CONNECTED -> if (d.suspended) Warn else Ok
    DeviceStatus.PAIRING, DeviceStatus.CONNECTING -> Warn
    DeviceStatus.DISCONNECTED -> if (d.nearby) Accent else Xo.Faint
    DeviceStatus.AVAILABLE -> Accent
}

// ---------------------------------------------------------------- security centre

/** Security on the phone: live sessions, alerts, the connection history, password and records. */
@Composable
internal fun SecurityScreen(node: OmnicronNode, devices: List<DeviceView>, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var tab by remember { mutableStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val log by node.securityLog.events.collectAsStateWithLifecycle()
    val local by node.local.collectAsStateWithLifecycle()
    var confirmAll by remember { mutableStateOf(false) }

    SubScreen("Security", onBack) {
        item { PillTabs(listOf("Overview", "History", "Password", "Records"), tab, { tab = it }) }
        when (tab) {
            0 -> {
                val live = devices.filter { it.status == DeviceStatus.CONNECTED }
                val trusted = devices.count { it.trusted }
                val alerts = log.filter { it.eventKind?.alert == true }.takeLast(5).reversed()
                item {
                    Section("Protection on this phone", XoIcons.ShieldCheck) {
                        Check(true, "Encrypted connections", "TLS 1.3 with pinned device keys, and AES-256-GCM per message.")
                        Check(
                            node.store.platformProtected, "Encrypted storage",
                            if (node.store.platformProtected) "Keys, trusted devices and history are encrypted with AES-256-GCM; the key stays in the ${node.store.protection}."
                            else "Encrypted with AES-256-GCM, but the Android Keystore wasn't available, so the key is in an app-private file.",
                        )
                        Check(!local.acceptNewPairings || local.passwordEnabled, "New pairings", when {
                            !local.acceptNewPairings -> "Turned off: no new device can pair."
                            local.passwordEnabled -> "Need the code check and your connection password."
                            else -> "Need the 6-digit code check. Add a password for more protection."
                        })
                        Check(true, "Records kept on this phone", "${log.size} records, checked by a hash chain. Never uploaded.")
                        Text(
                            "These measures reduce risk; no software can promise to be completely secure. Only pair devices you own and trust.",
                            style = Xo.Small, color = Muted, modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                item {
                    Section("Active sessions · ${live.size}", XoIcons.Signal) {
                        if (live.isEmpty()) Text("No device is connected.", style = Xo.Caption, color = Muted)
                        live.forEachIndexed { i, d ->
                            if (i > 0) HorizontalDivider(color = Xo.Border)
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                DeviceIcon(phoneDeviceIcon(d), deviceStatusColor(d), size = 40.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(d.name, style = Xo.Emphasis, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOfNotNull(d.connectionMethod, d.connectedSince?.let { duration(now - it) }, if (d.suspended) "paused" else null).joinToString(" · "),
                                        style = Xo.Caption, color = if (d.suspended) Warn else Muted,
                                    )
                                }
                                XoIconButton(if (d.suspended) XoIcons.Play else XoIcons.Pause, if (d.suspended) "Resume ${d.name}" else "Pause ${d.name}", { node.suspendSession(d.id, !d.suspended) })
                                XoIconButton(XoIcons.Unlink, "Disconnect ${d.name}", { node.disconnect(d.id) })
                            }
                        }
                        if (live.isNotEmpty()) {
                            OutlinedButton(onClick = { confirmAll = true }, icon = XoIcons.Power, modifier = Modifier.padding(top = 6.dp)) { Text("Disconnect all", color = Bad) }
                        }
                    }
                }
                item {
                    Section("Alerts", XoIcons.Alert) {
                        if (alerts.isEmpty()) Text("No security alerts recorded.", style = Xo.Caption, color = Muted)
                        alerts.forEach { EventLine(it) }
                    }
                }
                item {
                    Section("Identity", XoIcons.Key) {
                        InfoRow("This phone", local.name)
                        InfoRow("Device ID", local.id, mono = true)
                        InfoRow("Trusted devices", trusted.toString())
                    }
                }
            }
            1 -> phoneHistory(node, log, now)
            2 -> item { PasswordCard(node, local) }
            3 -> item { RecordsCard(node, local) }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            containerColor = Xo.Surface,
            icon = { Icon(XoIcons.Power, null, tint = Bad) },
            title = { Text("Disconnect all devices?", style = Xo.Heading) },
            text = { Text("Every connected device is disconnected now. Trusted devices stay trusted and can reconnect later.") },
            confirmButton = { Button(onClick = { node.disconnectAll(); confirmAll = false }, colors = dangerButtonColors()) { Text("Disconnect all") } },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Check(ok: Boolean, title: String, detail: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(if (ok) XoIcons.Check else XoIcons.Alert, null, tint = if (ok) Ok else Warn, modifier = Modifier.size(18.dp).padding(top = 2.dp))
        Spacer(Modifier.width(10.dp))
        Column { Text(title, style = Xo.Emphasis); Text(detail, style = Xo.Caption, color = Muted) }
    }
}

private enum class Range(val label: String, val ms: Long?) { DAY("24 h", 86_400_000), WEEK("7 days", 7 * 86_400_000L), MONTH("30 days", 30 * 86_400_000L), ALL("All", null) }

/** Connection history: one card per session, grouped by day, with search and filters. */
private fun androidx.compose.foundation.lazy.LazyListScope.phoneHistory(node: OmnicronNode, log: List<SecurityEvent>, now: Long) {
    item { HistoryFilters(node, log, now) }
}

@Composable
private fun HistoryFilters(node: OmnicronNode, log: List<SecurityEvent>, now: Long) {
    var query by remember { mutableStateOf("") }
    var range by remember { mutableStateOf(Range.ALL) }
    var usbOnly by remember { mutableStateOf<Boolean?>(null) }
    val all = remember(log) { node.securityLog.sessions(node.liveSessionIds()) }
    val since = range.ms?.let { now - it }
    val shown = all.filter { s ->
        (since == null || s.start >= since) &&
            (usbOnly == null || (s.method == "USB cable") == usbOnly) &&
            (query.isBlank() || listOfNotNull(s.deviceName, s.os, s.model, s.method, s.deviceId).any { it.contains(query.trim(), ignoreCase = true) })
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        XoField(query, { query = it }, Modifier.fillMaxWidth(), placeholder = "Search device, model or connection", leading = XoIcons.Search)
        ChoiceChips(Range.entries, range, { it.label }, { range = it })
        ChoiceChips(listOf(null, false, true), usbOnly, { when (it) { null -> "Any connection"; true -> "USB cable"; false -> "Network" } }, { usbOnly = it })
        Text(
            if (all.isEmpty()) "No sessions yet." else "${shown.size} of ${all.size} sessions · ${duration(shown.sumOf { (it.end ?: now) - it.start })} connected",
            style = Xo.Caption, color = Muted,
        )
        if (shown.isEmpty()) {
            EmptyState(
                XoIcons.History,
                if (all.isEmpty()) "No connections recorded" else "Nothing matches",
                if (all.isEmpty()) "Each connection is recorded here, only on this phone." else "Change the search or filters.",
            )
        }
        shown.groupBy { dayLabel(it.start) }.forEach { (day, list) ->
            SectionLabel(day, Modifier.padding(top = 6.dp))
            list.forEach { s ->
                XoCard(padding = 16.dp, gap = 4.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(if (s.end == null) Ok else Xo.Faint)
                        Spacer(Modifier.width(10.dp))
                        Text(s.deviceName, style = Xo.Emphasis, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (s.end == null) "Now" else duration(s.end!! - s.start), style = Xo.Caption, color = Muted)
                    }
                    Text(
                        "${timeOnly(s.start)}–${s.end?.let(::timeOnly) ?: "now"} · " + listOfNotNull(s.method, s.os, s.model).joinToString(" · "),
                        style = Xo.Caption, color = Muted,
                    )
                    Text(
                        listOfNotNull(
                            if (s.trusted) "Trusted" else "Not trusted",
                            if (s.incoming) "They connected" else "This phone connected",
                            s.features.takeIf { it.isNotEmpty() }?.joinToString(", ") { Feature.shortLabel(it) }?.let { "Used: $it" },
                            s.endReason?.takeIf { s.end != null },
                        ).joinToString(" · "),
                        style = Xo.Small, color = Muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun PasswordCard(node: OmnicronNode, local: LocalState) {
    var current by remember { mutableStateOf("") }
    var new1 by remember { mutableStateOf("") }
    var new2 by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var forgot by remember { mutableStateOf(false) }
    val tooShort = new1.isNotEmpty() && new1.length < ConnectionPassword.MIN_LENGTH
    val mismatch = new2.isNotEmpty() && new1 != new2
    val valid = new1.length >= ConnectionPassword.MIN_LENGTH && new1 == new2

    Section("Connection password", XoIcons.Lock) {
        Text(
            "Optional. When on, a new device must enter it before pairing; devices you already trust connect without it. " +
                "It's stored only as a salted, slow hash" + (local.passwordProtectedBy?.let { ", sealed by $it" } ?: "") +
                ", and checked without being sent.",
            style = Xo.Caption, color = Muted,
        )
        StatusDot(if (local.passwordEnabled) Ok else Xo.Faint, if (local.passwordEnabled) "On" + (local.passwordSetAt?.let { " · set ${dateTime(it)}" } ?: "") else "Off")
        if (local.lockedUntil != null && local.lockedUntil!! > System.currentTimeMillis()) {
            Text("Pairing is locked after repeated wrong passwords until ${timeOnly(local.lockedUntil!!)}.", style = Xo.Caption, color = Warn)
        }
        Spacer(Modifier.height(6.dp))
        if (local.passwordEnabled) XoField(current, { current = it }, Modifier.fillMaxWidth(), label = "Current password", password = true)
        XoField(new1, { new1 = it }, Modifier.fillMaxWidth(), label = if (local.passwordEnabled) "New password" else "Password", password = true, isError = tooShort)
        if (tooShort) Text("At least ${ConnectionPassword.MIN_LENGTH} characters.", style = Xo.Small, color = Bad)
        XoField(new2, { new2 = it }, Modifier.fillMaxWidth(), label = "Repeat it", password = true, isError = mismatch)
        if (mismatch) Text("The two passwords differ.", style = Xo.Small, color = Bad)
        message?.let { (ok, text) -> Text(text, style = Xo.Caption, color = if (ok) Ok else Bad) }
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val ok = if (local.passwordEnabled) node.changePassword(current.toCharArray(), new1.toCharArray()) else node.setPassword(new1.toCharArray())
                    message = if (ok) true to (if (local.passwordEnabled) "Password changed." else "Password turned on.") else false to "The current password is wrong."
                    if (ok) { current = ""; new1 = ""; new2 = "" }
                },
                enabled = valid && (!local.passwordEnabled || current.isNotEmpty()),
                icon = XoIcons.Lock,
            ) { Text(if (local.passwordEnabled) "Change password" else "Turn on password") }
            if (local.passwordEnabled) {
                OutlinedButton(onClick = {
                    val ok = node.removePassword(current.toCharArray())
                    message = if (ok) true to "Password turned off." else false to "The current password is wrong."
                    if (ok) current = ""
                }, enabled = current.isNotEmpty()) { Text("Turn off") }
                TextButton(onClick = { forgot = true }) { Text("Forgot it?") }
            }
        }
    }
    if (forgot) {
        AlertDialog(
            onDismissRequest = { forgot = false },
            containerColor = Xo.Surface,
            title = { Text("Forgot the password?", style = Xo.Heading) },
            text = {
                Text(
                    "It can't be recovered: only a hash is stored. You can turn it off here, because you hold this phone. " +
                        "Devices already trusted keep working; new devices pair without a password until you set a new one.",
                )
            },
            confirmButton = {
                Button(onClick = { node.removePassword(null); forgot = false; message = true to "Password turned off. Set a new one when you're ready." }) { Text("Turn it off") }
            },
            dismissButton = { TextButton(onClick = { forgot = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordsCard(node: OmnicronNode, local: LocalState) {
    var result by remember { mutableStateOf<SecurityLog.Verification?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val log by node.securityLog.events.collectAsStateWithLifecycle()
    Section("Security records", XoIcons.List) {
        Text(
            "Connections, pairings, password results and permission changes, kept only on this phone. " +
                "Each record carries the hash of the one before it, so edits in the middle show up. " +
                "This shows tampering; it can't prevent someone with full access to this phone from rewriting everything.",
            style = Xo.Caption, color = Muted,
        )
        InfoRow("Records", log.size.toString())
        InfoRow("Oldest", log.firstOrNull()?.ts?.let(::dateTime))
        SectionLabel("Keep records for", Modifier.padding(top = 8.dp))
        ChoiceChips(SecurityLog.RETENTION_DAYS, local.historyDays, { if (it == 0) "Forever" else "$it days" }, { node.setHistoryDays(it) })
        result?.let { Text(it.message, style = Xo.Caption, color = if (it.ok) Ok else Bad, modifier = Modifier.padding(top = 6.dp)) }
        FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { result = node.securityLog.verify() }, icon = XoIcons.ShieldCheck) { Text("Check integrity") }
            TextButton(onClick = { confirmClear = true }, icon = XoIcons.Trash) { Text("Delete history", color = Bad) }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Xo.Surface,
            icon = { Icon(XoIcons.Trash, null, tint = Bad) },
            title = { Text("Delete all history?", style = Xo.Heading) },
            text = { Text("All ${log.size} records on this phone are deleted and can't be restored. One record noting the deletion is kept.") },
            confirmButton = { Button(onClick = { node.clearHistory(); confirmClear = false; result = null }, colors = dangerButtonColors()) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
