package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.LocalState
import xo.core.security.ConnectionPassword
import xo.core.security.EventKind
import xo.core.security.SecurityEvent
import xo.core.security.SecurityLog
import xo.core.security.SessionRecord
import xo.core.service.Access
import xo.core.service.Feature
import java.io.File
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale

private enum class SecTab(val label: String, val icon: ImageVector) {
    OVERVIEW("Overview", XoIcons.Shield), SESSIONS("Active sessions", XoIcons.Signal), HISTORY("History", XoIcons.History),
    PASSWORD("Password", XoIcons.Key), DATA("Records", XoIcons.List),
}

@Composable
internal fun SecurityPage(ctx: AppCtx, devices: List<DeviceView>, local: LocalState) {
    var tab by remember { mutableStateOf(SecTab.OVERVIEW) }
    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.SECURITY) {
            PillTabs(SecTab.entries.map { it.label }, tab.ordinal, { tab = SecTab.entries[it] }, icons = SecTab.entries.map { it.icon }, iconsOnly = true)
        }
        Text(tab.label, style = Xo.Heading, modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp))
        when (tab) {
            SecTab.OVERVIEW -> Overview(ctx, devices, local) { tab = it }
            SecTab.SESSIONS -> Sessions(ctx, devices)
            SecTab.HISTORY -> ConnectionHistory(ctx, devices, null, Modifier.weight(1f))
            SecTab.PASSWORD -> Scrolling { PasswordSettings(ctx, local) }
            SecTab.DATA -> Scrolling { RecordsSettings(ctx, local) }
        }
    }
}

@Composable
internal fun Scrolling(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        content()
        Spacer(Modifier.heightIn(min = 16.dp))
    }
}

// ---------------------------------------------------------------- overview

@Composable
private fun Overview(ctx: AppCtx, devices: List<DeviceView>, local: LocalState, open: (SecTab) -> Unit) {
    val log by ctx.node.securityLog.events.collectAsState()
    val viewers by ctx.screen.viewers.collectAsState()
    val controllers by ctx.remote.controllers.collectAsState()
    val since = System.currentTimeMillis() - 7 * 86_400_000L
    val week = log.filter { it.ts > since }
    fun count(k: EventKind) = week.count { it.kind == k.name }
    val trusted = devices.filter { it.trusted }
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED }

    Scrolling {
        // Plain facts, not a score.
        AdaptiveGrid(
            listOf(
                Triple("Trusted devices", "${trusted.size}", XoIcons.ShieldCheck),
                Triple("Connected now", "${connected.size}", XoIcons.Signal),
                Triple("Seeing this screen", "${viewers.size}", XoIcons.Monitor),
                Triple("Controlling this computer", "${controllers.size}", XoIcons.Mouse),
                Triple("Wrong passwords · 7 days", "${count(EventKind.PASSWORD_FAILED)}", XoIcons.Key),
                Triple("Pairing requests · 7 days", "${count(EventKind.PAIRING_REQUEST)}", XoIcons.Plus),
                Triple("Blocked or declined · 7 days", "${count(EventKind.PAIRING_BLOCKED) + count(EventKind.PAIRING_DECLINED) + count(EventKind.LOCKED_OUT)}", XoIcons.ShieldAlert),
                Triple("Permission changes · 7 days", "${count(EventKind.PERMISSION_CHANGED)}", XoIcons.Edit),
            ),
            min = 200.dp,
        ) { (label, value, icon) -> Stat(label, value, icon) }

        DetailSection("Protection on this computer", XoIcons.Shield) {
            Check(true, "Connections are encrypted", "TLS 1.3 plus AES-256-GCM, with fresh keys for every connection. Always on.")
            Check(
                ctx.node.store.platformProtected, "Stored data is encrypted",
                "Keys, trusted devices, connection history and transfer records are encrypted with AES-256-GCM. " +
                    if (ctx.node.store.platformProtected) "The key is sealed with ${ctx.node.store.protection}, tied to your account on this computer."
                    else "This system offers no key store X Omnicron can use yet, so the key is kept in an owner-only file: it keeps copied files unreadable, not someone signed in as you.",
            )
            Check(true, "Devices prove who they are", "Each device has its own key. A paired device's key is pinned, so another device can't pretend to be it.")
            Check(local.passwordEnabled, "Connection password", if (local.passwordEnabled) "On: a new device must know it to pair." else "Off: pairing needs only your approval and matching codes.") {
                TextButton(onClick = { open(SecTab.PASSWORD) }) { Text(if (local.passwordEnabled) "Manage" else "Set up") }
            }
            Check(local.acceptNewPairings, "New pairing requests", if (local.acceptNewPairings) "Allowed, each one with your approval." else "Turned off: only trusted devices can connect.") {
                TextButton(onClick = { ctx.node.setAcceptNewPairings(!local.acceptNewPairings) }) { Text(if (local.acceptNewPairings) "Turn off" else "Allow") }
            }
            Check(true, "Works without internet", "Pairing, passwords, permissions and these records never use a server.")
            local.lockedUntil?.let { Notice("Pairing is paused until ${SimpleDateFormat("HH:mm:ss").format(Date(it))} after repeated wrong passwords.", Xo.Warn, XoIcons.Lock) }
        }

        val alerts = log.filter { it.eventKind?.alert == true && it.ts > System.currentTimeMillis() - 30 * 86_400_000L }.reversed()
        DetailSection("Alerts · last 30 days", XoIcons.ShieldAlert) {
            if (alerts.isEmpty()) {
                Text("Nothing needs your attention. Wrong passwords, blocked pairings and removed devices trying again would show here.", style = Xo.Caption, color = Xo.Subtle)
            } else {
                alerts.take(8).forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { EventLine(e) }
                        e.deviceId?.takeIf { id -> devices.any { it.id == id } }?.let { id ->
                            TextButton(onClick = { ctx.openDevice(id) }) { Text("Review") }
                        }
                    }
                }
                if (alerts.size > 8) TextButton(onClick = { open(SecTab.HISTORY) }) { Text("All ${alerts.size} alerts") }
            }
        }

        DetailSection("Trusted devices", XoIcons.ShieldCheck) {
            if (trusted.isEmpty()) {
                Text("No trusted devices yet. A device becomes trusted when you pair with it.", style = Xo.Caption, color = Xo.Subtle)
            }
            trusted.forEach { d ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DeviceIcon(deviceIcon(d), statusColor(d), size = 38.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = Xo.Emphasis, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val allowed = d.access.filterValues { it == Access.ALLOWED }.keys.map(Feature::shortLabel)
                        val ask = d.access.filterValues { it == Access.ASK }.keys.map(Feature::shortLabel)
                        Text(
                            listOfNotNull(
                                d.pairedAt?.let { "Paired ${dateTime(it)}" },
                                allowed.takeIf { it.isNotEmpty() }?.let { "Allowed: ${it.joinToString()}" },
                                ask.takeIf { it.isNotEmpty() }?.let { "Asks: ${it.joinToString()}" },
                            ).joinToString(" · "),
                            style = Xo.Small, color = Xo.Subtle,
                        )
                    }
                    TextButton(onClick = { ctx.openDevice(d.id) }, icon = XoIcons.Next) { Text("Manage") }
                }
            }
        }

        DetailSection("This computer's identity", XoIcons.Key) {
            InfoRow("Device ID", local.id, mono = true)
            InfoRow("Name others see", local.name)
            InfoRow("Password stored", local.passwordProtectedBy?.let { "Salted PBKDF2 hash, sealed with $it" } ?: if (local.passwordEnabled) "Salted PBKDF2 hash, in the app's private folder" else "No password set")
        }
    }
}

@Composable
private fun Stat(label: String, value: String, icon: ImageVector) {
    Column(
        Modifier.fillMaxWidth().clip(Xo.Card).background(Xo.Surface).border(1.dp, Xo.Border, Xo.Card).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = Xo.Subtle, modifier = Modifier.size(18.dp))
        Text(value, style = Xo.Display)
        Text(label, style = Xo.Caption, color = Xo.Subtle, maxLines = 2)
    }
}

@Composable
private fun Check(on: Boolean, title: String, detail: String, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp).clip(Xo.Pill).background(if (on) Xo.Ok.copy(alpha = 0.15f) else Xo.Elevated), contentAlignment = Alignment.Center) {
            Icon(if (on) XoIcons.Check else XoIcons.Info, null, tint = if (on) Xo.Ok else Xo.Subtle, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = Xo.Emphasis)
            Text(detail, style = Xo.Caption, color = Xo.Subtle)
        }
        action?.invoke()
    }
}

// ---------------------------------------------------------------- sessions

@Composable
private fun Sessions(ctx: AppCtx, devices: List<DeviceView>) {
    val live = devices.filter { it.status == DeviceStatus.CONNECTED }
    var confirmAll by remember { mutableStateOf(false) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1_000); now = System.currentTimeMillis() } }
    Scrolling {
        if (live.isEmpty()) {
            EmptyState(XoIcons.Signal, "No active sessions", "When a device connects, its session shows here with what it may do, and you can pause or end it.")
        } else {
            Notice(
                "Pause stops a device from using anything while it stays connected. Disconnect ends the session. Remove ends it and forgets the device.",
                Xo.Info, XoIcons.Info,
            ) {
                Button(onClick = { confirmAll = true }, colors = dangerButtonColors(), icon = XoIcons.Power) { Text("Disconnect all") }
            }
        }
        live.forEach { d ->
            XoCard(gap = 10.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DeviceIcon(deviceIcon(d), statusColor(d), size = 44.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = Xo.Title)
                        Text(
                            listOfNotNull(d.connectionMethod, d.connectedSince?.let { "for ${duration(now - it)}" }, d.rttMs?.let { "$it ms" }).joinToString(" · "),
                            style = Xo.Caption, color = Xo.Subtle,
                        )
                    }
                    if (d.suspended) Badge("Paused", Xo.Warn, icon = XoIcons.Pause)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Feature.ALL.forEach { f ->
                        val a = d.access[f] ?: Feature.default(f)
                        Badge(
                            "${Feature.shortLabel(f)}: ${if (a == Access.ASK) "ask" else a.label.lowercase()}",
                            when (a) { Access.ALLOWED -> Xo.Ok; Access.ASK -> Xo.ActionText; Access.BLOCKED -> Xo.Subtle },
                        )
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { ctx.node.suspendSession(d.id, !d.suspended) }, icon = if (d.suspended) XoIcons.Play else XoIcons.Pause) { Text(if (d.suspended) "Resume" else "Pause") }
                    OutlinedButton(onClick = { ctx.node.disconnect(d.id) }, icon = XoIcons.Unlink) { Text("Disconnect") }
                    TextButton(onClick = { ctx.openDevice(d.id) }, icon = XoIcons.Next) { Text("Permissions and details") }
                }
            }
        }
    }
    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            containerColor = Xo.Surface,
            icon = { Icon(XoIcons.Power, null, tint = Xo.Bad) },
            title = { Text("Disconnect all devices?", style = Xo.Heading) },
            text = { Text("Ends ${live.size} session(s) at once: screen sharing, remote control and transfers stop. Devices stay trusted, but don't reconnect until you connect them again.") },
            confirmButton = { Button(onClick = { ctx.node.disconnectAll(); confirmAll = false }, colors = dangerButtonColors()) { Text("Disconnect all") } },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
        )
    }
}

// ---------------------------------------------------------------- connection history

private enum class Range(val label: String, val days: Int?) { WEEK("7 days", 7), MONTH("30 days", 30), YEAR("12 months", 365), ALL("All", null) }
private enum class Outcome(val label: String) { ALL("All results"), OK("Successful"), FAILED("Failed or refused"), SECURITY("Security events") }

private val failedKinds = setOf(
    EventKind.PASSWORD_FAILED, EventKind.LOCKED_OUT, EventKind.PAIRING_BLOCKED, EventKind.PAIRING_DECLINED, EventKind.REVOKED_RETURNED,
).map { it.name }.toSet()

/** One line in the history: a whole session, or a single event. */
internal data class HistoryItem(val ts: Long, val session: SessionRecord?, val event: SecurityEvent?) {
    val deviceId get() = session?.deviceId ?: event?.deviceId
    val deviceName get() = session?.deviceName ?: event?.deviceName ?: "This computer"
    val method get() = session?.method ?: event?.method
    val failed get() = event != null && event.kind in failedKinds
}

internal fun historyItems(log: SecurityLog, live: Set<String>): List<HistoryItem> {
    val sessions = log.sessions(live).map { HistoryItem(it.start, it, null) }
    val events = log.events.value
        .filter { it.kind != EventKind.SESSION_START.name && it.kind != EventKind.SESSION_END.name }
        .map { HistoryItem(it.ts, null, it) }
    return (sessions + events).sortedByDescending { it.ts }
}

@Composable
internal fun ConnectionHistory(ctx: AppCtx, devices: List<DeviceView>, initialDevice: String?, modifier: Modifier) {
    val log by ctx.node.securityLog.events.collectAsState()
    val all = remember(log) { historyItems(ctx.node.securityLog, ctx.node.liveSessionIds()) }
    var query by remember { mutableStateOf("") }
    var device by remember(initialDevice) { mutableStateOf(initialDevice) }
    var range by remember { mutableStateOf(Range.MONTH) }
    var outcome by remember { mutableStateOf(Outcome.ALL) }
    var method by remember { mutableStateOf<String?>(null) }
    var trust by remember { mutableStateOf<Boolean?>(null) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var calendar by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()

    val knownDevices = remember(all) { all.mapNotNull { i -> i.deviceId?.let { it to i.deviceName } }.distinctBy { it.first } }
    val methods = remember(all) { all.mapNotNull { it.method }.distinct() }
    val now = System.currentTimeMillis()
    val shown = all.filter { i ->
        (device == null || i.deviceId == device) &&
            (method == null || i.method == method) &&
            (trust == null || (i.session?.trusted ?: devices.any { it.id == i.deviceId && it.trusted }) == trust) &&
            when (outcome) {
                Outcome.ALL -> true
                Outcome.OK -> i.session != null || i.event?.kind == EventKind.PAIRED.name || i.event?.kind == EventKind.PASSWORD_OK.name
                Outcome.FAILED -> i.failed
                Outcome.SECURITY -> i.event != null
            } &&
            (day?.let { d -> Instant.ofEpochMilli(i.ts).atZone(zone).toLocalDate() == d } ?: (range.days?.let { i.ts > now - it * 86_400_000L } ?: true)) &&
            (query.isBlank() || i.deviceName.contains(query, true) || (i.deviceId?.contains(query, true) == true) ||
                (i.session?.os?.contains(query, true) == true) || (i.event?.detail?.contains(query, true) == true))
    }

    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    XoField(query, { query = it }, Modifier.widthIn(min = 260.dp, max = 420.dp), placeholder = "Search by device name or ID", leading = XoIcons.Search)
                    Picker("Device", knownDevices.firstOrNull { it.first == device }?.second ?: "All devices", listOf<Pair<String?, String>>(null to "All devices") + knownDevices) { device = it }
                    Picker("Connection", method ?: "All connections", listOf<Pair<String?, String>>(null to "All connections") + methods.map { it to it }) { method = it }
                    Picker("Trust", when (trust) { true -> "Trusted"; false -> "Not trusted"; null -> "Trusted or not" }, listOf<Pair<Boolean?, String>>(null to "Trusted or not", true to "Trusted", false to "Not trusted")) { trust = it }
                    Picker("Result", outcome.label, Outcome.entries.map { it to it.label }) { outcome = it }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    if (day == null) {
                        ChoiceChips(Range.entries, range, { it.label }, { range = it })
                    } else {
                        Badge("Day: ${day}", Xo.ActionText, icon = XoIcons.Calendar)
                        TextButton(onClick = { day = null }, icon = XoIcons.Close) { Text("Clear day") }
                    }
                    Spacer(Modifier.weight(1f))
                    PillTabs(listOf("Timeline", "Calendar"), if (calendar) 1 else 0, { calendar = it == 1 }, icons = listOf(XoIcons.List, XoIcons.Calendar))
                    OutlinedButton(onClick = { exporting = true }, icon = XoIcons.Export, enabled = shown.isNotEmpty()) { Text("Export") }
                }
            }
        }
        if (device != null) item { DeviceSummary(all.filter { it.deviceId == device }, knownDevices.firstOrNull { it.first == device }?.second ?: "") }
        if (calendar) {
            item { Calendar(all.filter { i -> device == null || i.deviceId == device }, day, zone) { day = it } }
        }
        if (shown.isEmpty()) {
            item {
                EmptyState(
                    XoIcons.History, if (all.isEmpty()) "No history yet" else "Nothing matches",
                    if (all.isEmpty()) "Each connection to this computer is recorded here: who, when, how long, how and what it used. Only on this computer."
                    else "Try a longer period or fewer filters.",
                )
            }
        }
        var lastDay: LocalDate? = null
        val grouped = shown.groupBy { Instant.ofEpochMilli(it.ts).atZone(zone).toLocalDate() }
        grouped.forEach { (d, list) ->
            item(key = "day$d") { SectionLabel(dayLabel(d), Modifier.padding(top = 12.dp, start = 2.dp)) }
            items(list, key = { (it.session?.sessionId ?: "e${it.event?.seq}") + it.ts }) { HistoryCard(it, now) }
            lastDay = d
        }
        item { Spacer(Modifier.heightIn(min = 24.dp)) }
    }

    if (exporting) {
        ExportDialog(shown, device?.let { id -> knownDevices.firstOrNull { it.first == id }?.second }, day?.toString() ?: range.label, ctx) { exporting = false }
    }
}

private fun dayLabel(d: LocalDate): String {
    val today = LocalDate.now()
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())}, ${d.dayOfMonth} ${d.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())} ${d.year}"
    }
}

@Composable
private fun <T> Picker(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text("$label: ", color = Xo.Subtle, style = Xo.ButtonText)
            Text(current, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        }
        DropdownMenu(open, { open = false }, containerColor = Xo.Surface) {
            options.forEach { (v, text) ->
                DropdownMenuItem(text = { Text(text, style = Xo.Body) }, onClick = { onPick(v); open = false })
            }
        }
    }
}

@Composable
private fun DeviceSummary(items: List<HistoryItem>, name: String) {
    val sessions = items.mapNotNull { it.session }
    val now = System.currentTimeMillis()
    DetailSection("Activity of $name", XoIcons.Info) {
        InfoRow("First connection", sessions.minByOrNull { it.start }?.start?.let(::dateTime))
        InfoRow("Last connection", sessions.maxByOrNull { it.start }?.start?.let(::dateTime))
        InfoRow("Sessions", "${sessions.size}")
        InfoRow("Time connected", duration(sessions.sumOf { (it.end ?: now) - it.start }))
        InfoRow("Connected by", sessions.mapNotNull { it.method }.distinct().joinToString().ifEmpty { null })
        InfoRow("Permission changes", "${items.count { it.event?.kind == EventKind.PERMISSION_CHANGED.name }}")
        InfoRow("Security events", "${items.count { it.failed }} failed or refused · ${items.count { it.event != null }} in total")
    }
}

@Composable
private fun HistoryCard(i: HistoryItem, now: Long) {
    val time = SimpleDateFormat("HH:mm")
    Row(
        Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Surface).border(1.dp, Xo.Border, Xo.Field).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val s = i.session
        val e = i.event
        val (icon, color) = when {
            s != null -> XoIcons.Signal to if (s.end == null && s.endReason == null) Xo.Ok else Xo.Subtle
            i.failed -> XoIcons.ShieldAlert to Xo.Bad
            e?.kind == EventKind.PAIRED.name || e?.kind == EventKind.PASSWORD_OK.name -> XoIcons.ShieldCheck to Xo.Ok
            else -> XoIcons.Info to Xo.Subtle
        }
        Box(Modifier.size(34.dp).clip(Xo.Tile).background(color.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (s != null) {
                val live = s.end == null && s.endReason == null
                Text("${s.deviceName} · ${if (live) "connected now" else "session"}", style = Xo.Emphasis)
                Text(
                    listOfNotNull(
                        "${time.format(Date(s.start))}–${s.end?.let { time.format(Date(it)) } ?: if (live) "now" else "?"}",
                        duration((s.end ?: if (live) now else s.start) - s.start),
                        s.method, s.os, if (s.trusted) "trusted" else "not trusted", if (s.incoming) "it connected" else "this computer connected",
                    ).joinToString(" · "),
                    style = Xo.Caption, color = Xo.Subtle,
                )
                if (s.features.isNotEmpty()) Text("Used: ${s.features.joinToString { Feature.shortLabel(it) }}", style = Xo.Caption)
                if (s.permissions.isNotEmpty()) Text("Allowed: ${s.permissions.joinToString { Feature.shortLabel(it) }}", style = Xo.Small, color = Xo.Subtle)
                s.endReason?.let { Text("Ended: $it", style = Xo.Small, color = Xo.Subtle) }
            } else if (e != null) {
                Text("${e.eventKind?.label ?: e.kind}${e.deviceName?.let { " · $it" } ?: ""}", style = Xo.Emphasis, color = if (i.failed) Xo.Bad else Xo.Ink)
                Text(listOfNotNull(time.format(Date(e.ts)), e.method, e.detail).joinToString(" · "), style = Xo.Caption, color = Xo.Subtle)
            }
        }
    }
}

@Composable
internal fun EventLine(e: SecurityEvent) {
    val bad = e.kind in failedKinds
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (bad) Xo.Bad else Xo.Subtle, 8.dp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text("${e.eventKind?.label ?: e.kind}${e.deviceName?.let { " · $it" } ?: ""}", style = Xo.Caption, color = if (bad) Xo.Bad else Xo.Ink)
            Text(listOfNotNull(dateTime(e.ts), e.detail).joinToString(" · "), style = Xo.Small, color = Xo.Subtle)
        }
    }
}

@Composable
internal fun SessionLine(s: SessionRecord, now: Long) {
    val live = s.end == null && s.endReason == null
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(if (live) Xo.Ok else Xo.Subtle, 8.dp)
        Spacer(Modifier.width(10.dp))
        Text(
            "${dateTime(s.start)} · ${duration((s.end ?: if (live) now else s.start) - s.start)}${s.method?.let { " · $it" } ?: ""}${if (live) " · now" else ""}",
            style = Xo.Caption,
        )
    }
}

@Composable
private fun Calendar(items: List<HistoryItem>, selected: LocalDate?, zone: ZoneId, onPick: (LocalDate?) -> Unit) {
    var month by remember { mutableStateOf(YearMonth.from(selected ?: LocalDate.now())) }
    val perDay = remember(items) { items.groupBy { Instant.ofEpochMilli(it.ts).atZone(zone).toLocalDate() } }
    XoCard(gap = 10.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            XoIconButton(XoIcons.Back, "Previous month", { month = month.minusMonths(1) })
            Text("${month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${month.year}", style = Xo.Title, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            XoIconButton(XoIcons.Next, "Next month", { month = month.plusMonths(1) })
        }
        Row {
            listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").forEach {
                Text(it, style = Xo.Small, color = Xo.Subtle, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
            }
        }
        val first = month.atDay(1)
        val offset = first.dayOfWeek.value - 1
        val cells = (0 until offset).map { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
        cells.chunked(7).forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { d ->
                    val list = d?.let { perDay[it] }.orEmpty()
                    val on = d != null && d == selected
                    Column(
                        Modifier.weight(1f).heightIn(min = 46.dp).clip(Xo.Field)
                            .background(if (on) Xo.ActionSoft else if (list.isNotEmpty()) Xo.Elevated else Color.Transparent)
                            .then(if (d != null) Modifier.clickable { onPick(if (on) null else d) } else Modifier)
                            .padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (d != null) {
                            Text("${d.dayOfMonth}", style = Xo.Label, color = if (on) Xo.ActionText else if (d == LocalDate.now()) Xo.ActionText else Xo.Ink)
                            if (list.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    if (list.any { it.session != null }) Dot(Xo.Ok, 6.dp)
                                    if (list.any { it.failed }) Dot(Xo.Bad, 6.dp)
                                }
                                Text("${list.size}", style = Xo.Small, color = Xo.Subtle)
                            }
                        }
                    }
                }
                repeat(7 - week.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StatusDot(Xo.Ok, "Sessions", Xo.Small, Xo.Subtle)
            StatusDot(Xo.Bad, "Failed or refused", Xo.Small, Xo.Subtle)
            Text("Number: records that day", style = Xo.Small, color = Xo.Subtle)
        }
    }
}

// ---------------------------------------------------------------- export

@Composable
private fun ExportDialog(items: List<HistoryItem>, device: String?, period: String, ctx: AppCtx, onClose: () -> Unit) {
    var includeIds by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Xo.Surface,
        icon = { Icon(XoIcons.Export, null, tint = Xo.ActionText) },
        title = { Text("Export connection history", style = Xo.Heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InfoRow("Records", "${items.size}")
                InfoRow("Device", device ?: "All devices")
                InfoRow("Period", period)
                SettingSwitch(
                    "Include device IDs and details", "Off: the report names devices but leaves out their IDs and event details.",
                    includeIds, { includeIds = it },
                )
                Text("The file is saved where you choose. Anyone who gets it can read it.", style = Xo.Caption, color = Xo.Subtle)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    saveFile("connection-history.csv")?.let { f -> runCatching { f.writeText(HistoryExport.csv(items, includeIds)) }.onSuccess { ctx.toast("Saved ${f.name}") }.onFailure { ctx.toast("Could not save: ${it.message}") } }
                    onClose()
                }) { Text("CSV") }
                Button(onClick = {
                    saveFile("connection-history.pdf")?.let { f ->
                        runCatching { f.writeBytes(HistoryExport.pdf(items, includeIds, device ?: "All devices", period)) }
                            .onSuccess { ctx.toast("Saved ${f.name}") }.onFailure { ctx.toast("Could not save: ${it.message}") }
                    }
                    onClose()
                }, icon = XoIcons.Export) { Text("PDF report") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

private fun saveFile(name: String): File? {
    val d = java.awt.FileDialog(null as java.awt.Frame?, "Save as", java.awt.FileDialog.SAVE)
    d.file = name
    d.isVisible = true
    return d.file?.let { File(d.directory, it) }
}

internal object HistoryExport {
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss")

    private fun rows(items: List<HistoryItem>, ids: Boolean): List<List<String>> = items.map { i ->
        val s = i.session
        val e = i.event
        listOf(
            fmt.format(Date(i.ts)),
            if (s != null) "Session" else e?.eventKind?.label ?: e?.kind.orEmpty(),
            i.deviceName,
            if (ids) i.deviceId.orEmpty() else "",
            s?.os ?: e?.os.orEmpty(),
            i.method.orEmpty(),
            s?.end?.let { fmt.format(Date(it)) }.orEmpty(),
            s?.let { r -> r.durationMs?.let { duration(it) } }.orEmpty(),
            s?.let { if (it.trusted) "yes" else "no" }.orEmpty(),
            s?.permissions?.joinToString(" ") { Feature.shortLabel(it) }.orEmpty(),
            s?.features?.joinToString(" ") { Feature.shortLabel(it) }.orEmpty(),
            s?.endReason ?: if (ids) e?.detail.orEmpty() else "",
        )
    }

    val header = listOf("Time", "Type", "Device", "Device ID", "OS", "Connection", "Ended", "Duration", "Trusted", "Allowed", "Used", "Detail")

    fun csv(items: List<HistoryItem>, ids: Boolean): String = buildString {
        (listOf(header) + rows(items, ids)).forEach { r -> append(r.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append("\r\n") }
    }

    /** A plain, text-only PDF (built here; no library). */
    fun pdf(items: List<HistoryItem>, ids: Boolean, device: String, period: String): ByteArray {
        val lines = ArrayList<String>()
        lines += "X Omnicron - Connection history"
        lines += "Device: $device    Period: $period    Created: ${fmt.format(Date())}    Records: ${items.size}"
        lines += ""
        rows(items, ids).forEach { r ->
            lines += "${r[0]}  ${r[1]}  ${r[2]}${if (ids && r[3].isNotEmpty()) " (${r[3]})" else ""}"
            val more = listOf(r[5], r[4], r[7].takeIf { it.isNotEmpty() }?.let { "duration $it" } ?: "", r[9].takeIf { it.isNotEmpty() }?.let { "allowed: $it" } ?: "", r[10].takeIf { it.isNotEmpty() }?.let { "used: $it" } ?: "", r[11]).filter { it.isNotEmpty() }
            if (more.isNotEmpty()) more.joinToString("  |  ").chunked(110).forEach { lines += "      $it" }
        }
        return SimplePdf.render(lines)
    }
}

/** Writes text lines into a minimal valid PDF (Helvetica, A4, several pages). */
internal object SimplePdf {
    fun render(all: List<String>): ByteArray {
        val perPage = 52
        val pages = all.chunked(perPage).ifEmpty { listOf(listOf("")) }
        val objects = ArrayList<String>()
        // 1 catalog, 2 pages, 3 font, then (content, page) pairs.
        val pageIds = pages.indices.map { 5 + it * 2 }
        objects += "<< /Type /Catalog /Pages 2 0 R >>"
        objects += "<< /Type /Pages /Kids [${pageIds.joinToString(" ") { "$it 0 R" }}] /Count ${pages.size} >>"
        objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
        pages.forEachIndexed { p, lines ->
            val body = buildString {
                append("BT /F1 9 Tf 40 800 Td 13 TL\n")
                lines.forEachIndexed { i, l -> if (i == 0 && p == 0) append("/F1 13 Tf (${esc(l)}) Tj T* /F1 9 Tf\n") else append("(${esc(l)}) Tj T*\n") }
                append("ET")
            }
            objects += "<< /Length ${body.toByteArray(Charsets.ISO_8859_1).size} >>\nstream\n$body\nendstream"
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents ${4 + p * 2} 0 R >>"
        }
        val out = java.io.ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n")
        val offsets = ArrayList<Int>()
        objects.forEachIndexed { i, o -> offsets += out.size(); w("${i + 1} 0 obj\n$o\nendobj\n") }
        val xref = out.size()
        w("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { w("%010d 00000 n \n".format(it)) }
        w("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private fun esc(s: String) = s.replace("→", "->").replace("·", "-").replace("×", "x").replace("–", "-").replace("“", "\"").replace("”", "\"")
        .map { if (it.code in 32..126) it else '?' }.joinToString("")
        .replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
}

// ---------------------------------------------------------------- password and records

@Composable
internal fun PasswordSettings(ctx: AppCtx, local: LocalState) {
    var current by remember { mutableStateOf("") }
    var fresh by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var mode by remember(local.passwordEnabled) { mutableStateOf(if (local.passwordEnabled) "status" else "create") }
    var forgot by remember { mutableStateOf(false) }
    val node = ctx.node
    fun reset() { current = ""; fresh = ""; confirm = "" }

    DetailSection("Connection password", XoIcons.Key) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
            Badge(if (local.passwordEnabled) "On" else "Off", if (local.passwordEnabled) Xo.Ok else Xo.Subtle, icon = if (local.passwordEnabled) XoIcons.Lock else null)
            Spacer(Modifier.width(10.dp))
            Text(
                if (local.passwordEnabled) "Set ${local.passwordSetAt?.let(::dateTime) ?: ""}" else "Optional",
                style = Xo.Caption, color = Xo.Subtle,
            )
        }
        Text(
            "With a password, a new device must know it before it can pair with this computer, on top of your approval and the matching code. " +
                "Trusted devices aren't asked again. The password is never sent: the other device proves it knows it. " +
                "Five wrong tries pause pairing (30 s, then longer).",
            style = Xo.Caption, color = Xo.Subtle,
        )
        val mismatch = confirm.isNotEmpty() && confirm != fresh
        val short = fresh.isNotEmpty() && fresh.length < ConnectionPassword.MIN_LENGTH
        when (mode) {
            "status" -> FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { reset(); mode = "change" }, icon = XoIcons.Edit) { Text("Change password") }
                OutlinedButton(onClick = { reset(); mode = "remove" }) { Text("Turn off") }
                TextButton(onClick = { forgot = true }) { Text("Forgot password?") }
            }
            else -> Column(Modifier.padding(top = 8.dp).widthIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (mode == "change" || mode == "remove") XoField(current, { current = it }, Modifier.fillMaxWidth(), label = "Current password", password = true)
                if (mode != "remove") {
                    XoField(fresh, { fresh = it }, Modifier.fillMaxWidth(), label = "New password", password = true, isError = short)
                    XoField(confirm, { confirm = it }, Modifier.fillMaxWidth(), label = "Type it again", password = true, isError = mismatch)
                    Text(
                        when {
                            short -> "Use at least ${ConnectionPassword.MIN_LENGTH} characters."
                            mismatch -> "The two passwords are different."
                            fresh.length >= 12 -> "Good length."
                            else -> "At least ${ConnectionPassword.MIN_LENGTH} characters; longer is stronger. A short phrase works well."
                        },
                        style = Xo.Small, color = if (short || mismatch) Xo.Bad else Xo.Subtle,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (mode) {
                        "create" -> Button(
                            onClick = { if (node.setPassword(fresh.toCharArray())) { ctx.toast("Connection password turned on"); reset() } },
                            enabled = fresh.length >= ConnectionPassword.MIN_LENGTH && fresh == confirm, icon = XoIcons.Lock,
                        ) { Text("Turn on password") }
                        "change" -> Button(
                            onClick = { if (node.changePassword(current.toCharArray(), fresh.toCharArray())) { ctx.toast("Password changed"); reset(); mode = "status" } },
                            enabled = current.isNotEmpty() && fresh.length >= ConnectionPassword.MIN_LENGTH && fresh == confirm,
                        ) { Text("Change password") }
                        "remove" -> Button(
                            onClick = { if (node.removePassword(current.toCharArray())) { ctx.toast("Connection password turned off"); reset() } },
                            enabled = current.isNotEmpty(), colors = dangerButtonColors(),
                        ) { Text("Turn off password") }
                    }
                    if (mode != "create") TextButton(onClick = { reset(); mode = "status" }) { Text("Cancel") }
                }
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
                    "It can't be recovered: only a one-way hash is stored. Because you're at this computer, you can reset it: " +
                        "protection turns off (and the reset is recorded), then you can set a new password. Trusted devices keep working.",
                )
            },
            confirmButton = { Button(onClick = { node.removePassword(null); forgot = false; ctx.toast("Password reset. Set a new one if you want.") }, colors = dangerButtonColors()) { Text("Reset password") } },
            dismissButton = { TextButton(onClick = { forgot = false }) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun RecordsSettings(ctx: AppCtx, local: LocalState) {
    var verify by remember { mutableStateOf<SecurityLog.Verification?>(null) }
    var clearing by remember { mutableStateOf(false) }
    DetailSection("What is recorded", XoIcons.Info) {
        Text(
            "For every connection: the device's name, model, system and ID, when it connected and disconnected, how (Wi-Fi, hotspot, USB), " +
                "whether it was trusted, its permissions and the features it used. Also pairing results, wrong passwords, permission changes and removals. " +
                "Never passwords, keys, file contents or clipboard text. Records stay on this computer.",
            style = Xo.Caption, color = Xo.Subtle,
        )
    }
    DetailSection("Keep records for", XoIcons.Calendar) {
        ChoiceChips(SecurityLog.RETENTION_DAYS, local.historyDays, { if (it == 0) "Forever" else if (it >= 365) "1 year" else "$it days" }, { ctx.node.setHistoryDays(it) })
        Text("Older records are deleted automatically.", style = Xo.Caption, color = Xo.Subtle)
    }
    DetailSection("Integrity", XoIcons.ShieldCheck) {
        Text(
            "Each record contains a fingerprint of the one before it, so a record changed or removed later shows up here. " +
                "This detects tampering; it can't prevent someone with access to your user account from rewriting the whole file.",
            style = Xo.Caption, color = Xo.Subtle,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { verify = ctx.node.securityLog.verify() }, icon = XoIcons.ShieldCheck) { Text("Check records") }
            verify?.let { StatusDot(if (it.ok) Xo.Ok else Xo.Bad, it.message, Xo.Caption) }
        }
    }
    DetailSection("Delete records", XoIcons.Trash) {
        Text("Deletes the whole connection history and event list. A note that you did so is kept.", style = Xo.Caption, color = Xo.Subtle)
        OutlinedButton(onClick = { clearing = true }, icon = XoIcons.Trash) { Text("Delete history…", color = Xo.Bad) }
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            containerColor = Xo.Surface,
            title = { Text("Delete all connection history?", style = Xo.Heading) },
            text = { Text("This can't be undone. Trusted devices and permissions aren't affected. Export first if you want a copy.") },
            confirmButton = { Button(onClick = { ctx.node.clearHistory(); clearing = false; ctx.toast("History deleted") }, colors = dangerButtonColors()) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        )
    }
}
