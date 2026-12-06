package xo.android

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xo.core.transfer.Direction
import xo.core.transfer.HistoryEntry
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferState
import xo.core.transfer.TransferView
import xo.core.transfer.formatBytes

private val Accent = Color(0xFF7C9CFF)
private val Ok = Color(0xFF4ADE80)
private val Warn = Color(0xFFFBBF24)
private val Bad = Color(0xFFF87171)
private val Muted = Color(0xFF8B93A7)

/** What the phone screen needs for transfers; the activity supplies the system pickers. */
class TransferUi(
    val engine: TransferEngine,
    val messages: kotlinx.coroutines.flow.SharedFlow<String>,
    val destination: () -> String,
    val onSendFiles: (xo.core.DeviceView) -> Unit,
    val onSendFolder: (xo.core.DeviceView) -> Unit,
    val onChooseDestination: () -> Unit,
    val onResetDestination: () -> Unit,
    val isCustomDestination: () -> Boolean,
    val clipboard: xo.core.clipboard.ClipboardService,
    val remote: xo.core.remote.RemoteControlService,
    val screen: xo.core.screen.ScreenShareService,
    val onSendClipboard: (xo.core.DeviceView) -> Unit,
)

@Composable
fun TransferCard(v: TransferView, engine: TransferEngine) {
    val highlight = v.state == TransferState.INCOMING
    Card(
        colors = CardDefaults.cardColors(containerColor = if (highlight) Color(0xFF1C2440) else MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth().let { if (highlight) it.border(1.dp, Accent, RoundedCornerShape(12.dp)) else it },
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (v.direction == Direction.SEND) "↑" else "↓", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Accent)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        v.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        (if (v.direction == Direction.SEND) "To " else "From ") + v.peerName + " · " +
                            "${v.fileCount} file${if (v.fileCount == 1) "" else "s"} · ${formatBytes(v.totalBytes)}",
                        fontSize = 12.sp, color = Muted,
                    )
                }
            }
            Text(stateLabel(v), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = stateColor(v.state))
            if (v.state == TransferState.INCOMING) {
                Text("Will be saved to ${v.savedTo ?: engine.destinationLabel}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
            }
            if (v.state != TransferState.INCOMING && v.state != TransferState.DECLINED) {
                LinearProgressIndicator(
                    progress = { v.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = stateColor(v.state),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Text(progressLine(v), fontSize = 11.sp, color = Muted, fontFamily = FontFamily.Monospace)
            }
            v.currentFile?.takeIf { v.state == TransferState.ACTIVE }?.let {
                Text(it, fontSize = 11.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            v.error?.let { Text(it, fontSize = 12.sp, color = if (v.state.finished) Bad else Warn) }
            if (v.state == TransferState.COMPLETED && v.direction == Direction.RECEIVE && v.savedTo != null) {
                Text("Saved to ${v.savedTo}", fontSize = 12.sp, color = Ok)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (v.canAccept) {
                    Button(onClick = { engine.accept(v.id) }) { Text("Accept") }
                    OutlinedButton(onClick = { engine.decline(v.id) }) { Text("Decline") }
                }
                if (v.canPause) OutlinedButton(onClick = { engine.pause(v.id) }) { Text("Pause") }
                if (v.canResume) Button(onClick = { engine.resume(v.id) }) { Text("Resume") }
                if (v.canRetry) Button(onClick = { engine.retry(v.id) }) { Text("Retry") }
                if (v.canCancel && !v.canAccept) TextButton(onClick = { engine.cancel(v.id) }) { Text("Cancel", color = Bad) }
            }
        }
    }
}

@Composable
fun HistoryRow(h: HistoryEntry) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (h.direction == Direction.SEND) "↑ " else "↓ ", color = Accent, fontWeight = FontWeight.Bold)
            Text(
                h.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f),
            )
            Text(h.state.name.lowercase().replaceFirstChar { it.uppercase() }, fontSize = 12.sp, color = stateColor(h.state))
        }
        Text(
            (if (h.direction == Direction.SEND) "To " else "From ") + h.peerName +
                " · ${h.fileCount} file${if (h.fileCount == 1) "" else "s"} · ${formatBytes(h.totalBytes)} · ${agoText(h.finishedAt)}",
            fontSize = 11.sp, color = Muted,
        )
        h.error?.let { Text(it, fontSize = 11.sp, color = Bad) }
        h.savedTo?.takeIf { h.state == TransferState.COMPLETED }?.let { Text(it, fontSize = 11.sp, color = Muted) }
    }
}

private fun stateLabel(v: TransferView): String = when (v.state) {
    TransferState.OFFERED -> "Waiting for ${v.peerName} to accept"
    TransferState.INCOMING -> "${v.peerName} wants to send you this"
    TransferState.QUEUED -> "Queued"
    TransferState.ACTIVE -> if (v.direction == Direction.SEND) "Sending" else "Receiving"
    TransferState.PAUSED -> "Paused"
    TransferState.INTERRUPTED -> "Interrupted"
    TransferState.COMPLETED -> "Completed · verified (SHA-256)"
    TransferState.FAILED -> "Failed"
    TransferState.CANCELLED -> "Cancelled"
    TransferState.DECLINED -> "Declined"
}

private fun stateColor(s: TransferState): Color = when (s) {
    TransferState.COMPLETED -> Ok
    TransferState.ACTIVE, TransferState.OFFERED, TransferState.INCOMING, TransferState.QUEUED -> Accent
    TransferState.PAUSED, TransferState.INTERRUPTED -> Warn
    TransferState.FAILED -> Bad
    TransferState.CANCELLED, TransferState.DECLINED -> Muted
}

private fun progressLine(v: TransferView): String = buildString {
    append("${formatBytes(v.doneBytes)} / ${formatBytes(v.totalBytes)} · ${(v.progress * 100).toInt()}%")
    if (v.fileCount > 1) append(" · ${v.filesDone}/${v.fileCount}")
    val speed = v.speedBps
    if (v.state == TransferState.ACTIVE && speed != null && speed > 0) {
        append(" · ${formatBytes(speed)}/s")
        val left = (v.totalBytes - v.doneBytes) / speed
        append(
            " · " + when {
                left < 60 -> "${left}s"
                left < 3600 -> "${left / 60}m ${left % 60}s"
                else -> "${left / 3600}h ${(left % 3600) / 60}m"
            } + " left",
        )
    }
}

private fun agoText(time: Long): String {
    val s = (System.currentTimeMillis() - time) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}
