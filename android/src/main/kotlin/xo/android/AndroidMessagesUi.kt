package xo.android

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.messages.MessageService
import xo.core.messages.TextMessage
import java.text.DateFormat
import java.util.Date

/** Text and links with one connected device at a time. The conversation lives in memory only. */
@Composable
internal fun MessagesScreen(service: MessageService, devices: List<DeviceView>, start: String?, clipboard: AndroidClipboard, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val all by service.messages.collectAsStateWithLifecycle()
    val connected = devices.filter { it.status == DeviceStatus.CONNECTED && it.trusted }
    var peerId by rememberSaveable { mutableStateOf(start) }
    val peer = connected.firstOrNull { it.id == peerId } ?: connected.firstOrNull().also { if (it != null) peerId = it.id }
    val shown = all.filter { it.peerId == peer?.id }
    var draft by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val context = LocalContext.current
    LaunchedEffect(shown.size) { if (shown.isNotEmpty()) list.animateScrollToItem(shown.size - 1) }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().imePadding()
            .wrapContentWidth().widthIn(max = 760.dp).padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, icon = XoIcons.Back) { Text("Back") }
            Spacer(Modifier.weight(1f))
            if (shown.isNotEmpty() && peer != null) TextButton(onClick = { service.clear(peer.id) }, icon = XoIcons.Trash) { Text("Clear") }
        }
        Text("Messages", style = Xo.Display)
        if (connected.size > 1) {
            // Which conversation: one tab per connected device.
            PillTabs(connected.map { it.name }, connected.indexOf(peer).coerceAtLeast(0), { peerId = connected[it].id }, icons = connected.map(::phoneDeviceIcon))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                peer == null -> EmptyState(XoIcons.Message, "No device connected", "Messages go to a connected device. Paired devices connect by themselves on the same Wi-Fi, hotspot or USB cable.")
                shown.isEmpty() -> EmptyState(
                    XoIcons.Message, "Send text or a link to ${peer.name}",
                    "Handy for links, addresses and notes. Messages aren't saved: they're gone when X Omnicron stops. " +
                        "You can also use Share → X Omnicron in any app.",
                )
                else -> LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                    items(shown, key = { it.id + it.incoming }) { m ->
                        Bubble(m, onCopy = { clipboard.write(m.text) }, onOpen = { url ->
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        })
                    }
                }
            }
        }
        if (peer != null) {
            val send = { if (service.send(peer.id, draft)) draft = "" }
            Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    draft, { draft = it.take(MessageService.MAX_CHARS) },
                    modifier = Modifier.weight(1f), shape = Xo.Field, colors = xoFieldColors(), textStyle = Xo.Body, maxLines = 5,
                    placeholder = { Text("Message to ${peer.name}", color = Xo.Faint) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                Spacer(Modifier.padding(4.dp))
                XoIconButton(XoIcons.Send, "Send", { send() }, enabled = draft.isNotBlank())
            }
        }
    }
}

@Composable
private fun Bubble(m: TextMessage, onCopy: () -> Unit, onOpen: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.incoming) Arrangement.Start else Arrangement.End) {
        Column(
            Modifier.widthIn(max = 520.dp).clip(Xo.Card).background(if (m.incoming) Xo.Surface else Xo.Elevated).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            androidx.compose.foundation.text.selection.SelectionContainer { Text(m.text, style = Xo.Body) }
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
                color = when (m.state) { TextMessage.State.REFUSED, TextMessage.State.FAILED, TextMessage.State.NO_REPLY -> Bad; else -> Muted },
            )
            if (m.incoming) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    m.link?.let { url -> TextButton(onClick = { onOpen(url) }, icon = XoIcons.Globe) { Text("Open link") } }
                    TextButton(onClick = onCopy, icon = XoIcons.Copy) { Text("Copy") }
                }
            }
        }
    }
}
