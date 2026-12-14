package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.messages.DeviceNotification
import xo.core.messages.MessageService
import xo.core.messages.TextMessage
import java.text.DateFormat
import java.util.Date

/** Text and links with connected devices, and the notifications phones forward here. */
@Composable
internal fun MessagesPage(ctx: AppCtx, devices: List<DeviceView>, selected: String?, onSelect: (String) -> Unit) {
    val all by ctx.messages.messages.collectAsState()
    val received by ctx.notifications.received.collectAsState()
    val ntPeers by ctx.notifications.peers.collectAsState()
    var tab by remember { mutableStateOf(0) }
    // A web browser (web viewer) has no messages.
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED && it.trusted && !it.browser }
    val peer = connected.firstOrNull { it.id == selected } ?: connected.firstOrNull()
    val notificationCount = received.values.sumOf { it.size }

    Column(Modifier.fillMaxSize()) {
        PageHeader(Page.MESSAGES) {
            PillTabs(
                listOf("Messages", if (notificationCount > 0) "Phone notifications · $notificationCount" else "Phone notifications"),
                tab, { tab = it }, icons = listOf(XoIcons.Message, XoIcons.Bell),
            )
        }
        if (tab == 0) Conversation(ctx, connected, peer, all.filter { it.peerId == peer?.id }, onSelect)
        else PhoneNotifications(ctx, connected, received, ntPeers)
    }
}

@Composable
private fun Conversation(ctx: AppCtx, connected: List<DeviceView>, peer: DeviceView?, shown: List<TextMessage>, onSelect: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(shown.size, peer?.id) { if (shown.isNotEmpty()) list.animateScrollToItem(shown.size - 1) }
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (connected.size > 1) {
            // Which conversation: one tab per connected device.
            PillTabs(connected.map { it.name }, connected.indexOf(peer).coerceAtLeast(0), { onSelect(connected[it].id) }, icons = connected.map(::deviceIcon))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                peer == null -> EmptyState(
                    XoIcons.Message, "No device connected",
                    "Messages go to a connected device. Paired devices connect by themselves on the same Wi-Fi, hotspot or USB cable.",
                ) { OutlinedButton(onClick = { ctx.go(Page.DEVICES) }, icon = XoIcons.Laptop) { Text("Devices") } }
                shown.isEmpty() -> EmptyState(
                    XoIcons.Message, "Send text or a link to ${peer.name}",
                    "Handy for links, addresses and notes. On the phone, Share → X Omnicron in any app sends here too. " +
                        "Messages aren't saved: they're gone when X Omnicron closes.",
                )
                else -> LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(shown, key = { it.id + it.incoming }) { Bubble(it, ctx) }
                }
            }
        }
        if (peer != null) {
            val send = { if (ctx.messages.send(peer.id, draft)) draft = "" }
            Row(Modifier.padding(bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    draft, { draft = it.take(MessageService.MAX_CHARS) },
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp).onPreviewKeyEvent { e ->
                        // Enter sends; Shift+Enter starts a new line.
                        if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed) { send(); true } else false
                    },
                    shape = Xo.Field, colors = xoFieldColors(), textStyle = Xo.Body, maxLines = 6,
                    placeholder = { Text("Message to ${peer.name} · Enter to send, Shift+Enter for a new line", color = Xo.Faint, style = Xo.Body) },
                )
                Spacer(Modifier.width(10.dp))
                Button(onClick = { send() }, enabled = draft.isNotBlank(), icon = XoIcons.Send) { Text("Send") }
            }
        }
    }
}

@Composable
private fun Bubble(m: TextMessage, ctx: AppCtx) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.incoming) Arrangement.Start else Arrangement.End) {
        Column(
            Modifier.widthIn(max = 620.dp).clip(Xo.Card).background(if (m.incoming) Xo.Surface else Xo.Elevated).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SelectionContainer { Text(m.text, style = Xo.Body) }
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(m.at)) + " · " + when (m.state) {
                    TextMessage.State.RECEIVED -> "from ${m.peerName}"
                    TextMessage.State.SENDING -> "sending…"
                    TextMessage.State.WAITING -> "waiting: ${m.peerName} asks its user first"
                    TextMessage.State.NO_REPLY -> "no answer: ${m.peerName} may need a newer X Omnicron"
                    TextMessage.State.DELIVERED -> "delivered"
                    TextMessage.State.REFUSED -> "not allowed on ${m.peerName}"
                    TextMessage.State.FAILED -> "not sent: disconnected"
                },
                style = Xo.Small,
                color = when (m.state) { TextMessage.State.REFUSED, TextMessage.State.FAILED, TextMessage.State.NO_REPLY -> Xo.Bad; else -> Xo.Subtle },
            )
            if (m.incoming) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    m.link?.let { url -> TextButton(onClick = { openLink(url, ctx) }, icon = XoIcons.Globe) { Text("Open link") } }
                    TextButton(onClick = { copyText(m.text); ctx.toast("Copied") }, icon = XoIcons.Copy) { Text("Copy") }
                }
            }
        }
    }
}

@Composable
private fun PhoneNotifications(
    ctx: AppCtx,
    connected: List<DeviceView>,
    received: Map<String, List<DeviceNotification>>,
    peers: Map<String, xo.core.messages.NotificationPeer>,
) {
    val phones = connected.filter { it.os.contains("android", ignoreCase = true) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(
                "A phone can show its notifications here while it's connected. It's turned on on the phone, per computer: " +
                    "Details & permissions → \"See this device's notifications\". Nothing is stored on this computer.",
                style = Xo.Caption, color = Xo.Subtle,
            )
        }
        item {
            SettingSwitch(
                "Pop-ups for phone notifications", "Show each new one in the corner of the screen when this window isn't in front.",
                ctx.settings.phonePopups, { ctx.settings.changePhonePopups(it) },
            )
        }
        if (phones.isEmpty()) item { EmptyState(XoIcons.Bell, "No phone connected", "Connect your phone to see its notifications here.") }
        for (p in phones) {
            val list = received[p.id].orEmpty()
            val sharing = peers[p.id]?.sharingThere
            item(key = "h" + p.id) {
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(XoIcons.Phone, null, tint = Xo.Subtle, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(p.name, style = Xo.Title, modifier = Modifier.weight(1f))
                    if (list.isNotEmpty()) TextButton(onClick = { ctx.notifications.clearShown(p.id) }) { Text("Clear here") }
                }
            }
            when {
                sharing != true -> item(key = "o" + p.id) {
                    Notice(
                        if (sharing == null) "${p.name} uses an older X Omnicron without notification sharing."
                        else "${p.name} isn't sharing its notifications with this computer. On the phone, open this computer's Details & permissions, " +
                            "allow \"See this device's notifications\", and give X Omnicron notification access when Android asks.",
                        icon = XoIcons.Bell,
                    )
                }
                list.isEmpty() -> item(key = "e" + p.id) { Text("No notifications on ${p.name} right now.", style = Xo.Caption, color = Xo.Subtle) }
                else -> items(list, key = { p.id + it.key }) { n -> NotificationRow(n, ctx) }
            }
        }
        item { Spacer(Modifier.heightIn(min = 24.dp)) }
    }
}

@Composable
private fun NotificationRow(n: DeviceNotification, ctx: AppCtx) {
    XoCard(padding = 16.dp, gap = 4.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(n.app, style = Xo.Small, color = Xo.Subtle, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ago(n.postedAt), style = Xo.Small, color = Xo.Subtle)
        }
        if (n.title.isNotBlank()) Text(n.title, style = Xo.Emphasis)
        if (n.text.isNotBlank()) SelectionContainer { Text(n.text, style = Xo.Body, maxLines = 8, overflow = TextOverflow.Ellipsis) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (n.clearable) TextButton(onClick = { ctx.notifications.dismiss(n.peerId, n.key) }, icon = XoIcons.Close) { Text("Dismiss on phone") }
            TextButton(onClick = { copyText(listOf(n.title, n.text).filter { it.isNotBlank() }.joinToString("\n")); ctx.toast("Copied") }, icon = XoIcons.Copy) { Text("Copy") }
        }
    }
}

private fun copyText(text: String) {
    runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
}

/** Opens a web link in the default browser. Only http(s) links are ever offered. */
private fun openLink(url: String, ctx: AppCtx) {
    val ok = runCatching {
        val uri = java.net.URI(url)
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true))
        java.awt.Desktop.getDesktop().browse(uri)
    }.isSuccess
    if (!ok) ctx.toast("Couldn't open the link. It was copied instead.").also { copyText(url) }
}
