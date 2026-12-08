package xo.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import xo.core.transfer.OutgoingFile
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferState
import xo.core.transfer.TransferView
import xo.core.transfer.formatBytes
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JFileChooser
import kotlin.io.path.isRegularFile


// ---------------------------------------------------------------- picking

/** The system file dialog, several files allowed. Empty when cancelled. */
fun pickFiles(): List<File> {
    val dialog = FileDialog(null as Frame?, "Choose files to send", FileDialog.LOAD).apply { isMultipleMode = true }
    dialog.isVisible = true
    return dialog.files?.filter { it.isFile }.orEmpty()
}

/** A folder chooser; null when cancelled. */
fun pickFolder(title: String, start: File? = null): File? {
    val chooser = JFileChooser(start).apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isAcceptAllFileFilterUsed = false
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

fun describeFiles(files: List<File>): List<OutgoingFile> =
    files.map { OutgoingFile(path = it.name, size = it.length(), source = it.absolutePath) }

/** Every regular file under [dir], paths relative to it with '/'. Slow for huge folders: call off the UI thread. */
fun describeFolder(dir: File): List<OutgoingFile> {
    val root = dir.toPath()
    return Files.walk(root).use { stream ->
        stream.filter { it.isRegularFile() }.map { p: Path ->
            OutgoingFile(
                path = root.relativize(p).joinToString("/") { it.toString() },
                size = Files.size(p),
                source = p.toAbsolutePath().toString(),
            )
        }.toList()
    }
}

/** Opens the folder holding [path] (selecting the file on Windows). */
fun showInFolder(path: String) {
    val f = File(path)
    runCatching {
        if (System.getProperty("os.name").startsWith("Windows") && f.exists()) {
            ProcessBuilder("explorer.exe", "/select,", f.absolutePath).start()
        } else {
            Desktop.getDesktop().open(if (f.isDirectory) f else f.parentFile)
        }
    }
}

fun openFolder(dir: File) {
    runCatching { dir.mkdirs(); Desktop.getDesktop().open(dir) }
}

// ---------------------------------------------------------------- views

@Composable
fun TransferCard(v: TransferView, engine: TransferEngine) {
    val highlight = v.state == TransferState.INCOMING
    XoCard(gap = 12.dp) {
        if (highlight) Badge("Incoming")
        Row(verticalAlignment = Alignment.CenterVertically) {
            DeviceIcon(if (v.direction == Direction.SEND) XoIcons.Send else XoIcons.Download, null, size = 44.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(v.title, style = Xo.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (v.direction == Direction.SEND) "To " else "From ") + v.peerName +
                        " · " + (if (v.isFolder) "folder, " else "") + "${v.fileCount} file${if (v.fileCount == 1) "" else "s"}" +
                        " · " + formatBytes(v.totalBytes),
                    style = Xo.Caption, color = Muted,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(stateLabel(v), style = Xo.Label, color = stateColor(v.state), maxLines = 2)
        }
        if (v.state == TransferState.INCOMING) {
            Text("${v.peerName} wants to send you ${v.title}. Saved to ${v.savedTo ?: engine.destinationLabel}.", style = Xo.Body)
        }
        if (v.state != TransferState.INCOMING && v.state != TransferState.DECLINED) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(
                    progress = { v.progress },
                    modifier = Modifier.weight(1f).height(10.dp).clip(Xo.Pill),
                    color = stateColor(v.state),
                    trackColor = Xo.Elevated,
                    drawStopIndicator = {},
                    gapSize = 0.dp,
                )
                Spacer(Modifier.width(14.dp))
                Text("${(v.progress * 100).toInt()}%", style = Xo.Title, color = Xo.Ink)
            }
            Text(progressLine(v), style = Xo.Small, color = Muted, fontFamily = FontFamily.Monospace)
        }
        v.currentFile?.takeIf { v.state == TransferState.ACTIVE }?.let {
            Text(it, style = Xo.Small, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        v.error?.let { Text(it, style = Xo.Caption, color = if (v.state.finished) Bad else Warn) }
        if (v.state == TransferState.COMPLETED && v.direction == Direction.RECEIVE && v.savedTo != null) {
            Text("Saved to ${v.savedTo}", style = Xo.Caption, color = Ok)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (v.canAccept) {
                Button(onClick = { engine.accept(v.id) }, icon = XoIcons.Check) { Text("Accept") }
                OutlinedButton(onClick = { engine.decline(v.id) }) { Text("Decline") }
            }
            if (v.canPause) OutlinedButton(onClick = { engine.pause(v.id) }) { Text("Pause") }
            if (v.canResume) Button(onClick = { engine.resume(v.id) }) { Text("Resume") }
            if (v.canRetry) Button(onClick = { engine.retry(v.id) }, icon = XoIcons.Refresh) { Text("Retry") }
            if (v.canCancel && !v.canAccept) TextButton(onClick = { engine.cancel(v.id) }) { Text("Cancel", color = Bad) }
            if (v.state == TransferState.COMPLETED && v.direction == Direction.RECEIVE && v.savedTo != null) {
                OutlinedButton(onClick = { showInFolder(v.savedTo!!) }, icon = XoIcons.Folder) { Text("Show in folder") }
            }
        }
    }
}

@Composable
fun HistoryRow(h: HistoryEntry) {
    Row(
        Modifier.fillMaxWidth().clip(Xo.Field).background(Xo.Surface).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(
            if (h.direction == Direction.SEND) XoIcons.Send else XoIcons.Download, null,
            tint = Muted, modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(h.title, style = Xo.Emphasis, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (if (h.direction == Direction.SEND) "To " else "From ") + h.peerName +
                    " · ${h.fileCount} file${if (h.fileCount == 1) "" else "s"} · ${formatBytes(h.totalBytes)} · ${ago(h.finishedAt)}",
                style = Xo.Small, color = Muted,
            )
            h.error?.let { Text(it, style = Xo.Small, color = Bad) }
            h.savedTo?.takeIf { h.state == TransferState.COMPLETED }?.let {
                Text(it, style = Xo.Small, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(h.state.name.lowercase().replaceFirstChar { it.uppercase() }, style = Xo.Label, color = stateColor(h.state))
        if (h.state == TransferState.COMPLETED && h.direction == Direction.RECEIVE && h.savedTo != null && File(h.savedTo!!).exists()) {
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { showInFolder(h.savedTo!!) }) { Text("Show") }
        }
    }
    Spacer(Modifier.height(2.dp))
}

private fun stateLabel(v: TransferView): String = when (v.state) {
    TransferState.OFFERED -> "Waiting for ${v.peerName} to accept"
    TransferState.INCOMING -> "Incoming"
    TransferState.QUEUED -> "Queued"
    TransferState.ACTIVE -> if (v.direction == Direction.SEND) "Sending" else "Receiving"
    TransferState.PAUSED -> "Paused"
    TransferState.INTERRUPTED -> "Interrupted"
    TransferState.COMPLETED -> "Completed · verified"
    TransferState.FAILED -> "Failed"
    TransferState.CANCELLED -> "Cancelled"
    TransferState.DECLINED -> "Declined"
}

internal fun stateColor(s: TransferState): Color = when (s) {
    TransferState.COMPLETED -> Ok
    TransferState.ACTIVE, TransferState.QUEUED -> Xo.Ink
    TransferState.OFFERED, TransferState.INCOMING -> Accent
    TransferState.PAUSED, TransferState.INTERRUPTED -> Warn
    TransferState.FAILED -> Bad
    TransferState.CANCELLED, TransferState.DECLINED -> Muted
}

private fun progressLine(v: TransferView): String = buildString {
    append("${formatBytes(v.doneBytes)} of ${formatBytes(v.totalBytes)}")
    append(" · ${(v.progress * 100).toInt()}%")
    if (v.fileCount > 1) append(" · ${v.filesDone}/${v.fileCount} files")
    val speed = v.speedBps
    if (v.state == TransferState.ACTIVE && speed != null && speed > 0) {
        append(" · ${formatBytes(speed)}/s")
        val left = (v.totalBytes - v.doneBytes) / speed
        append(" · ${eta(left)} left")
    }
}

internal fun eta(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}
