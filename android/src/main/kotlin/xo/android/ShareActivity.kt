package xo.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import xo.core.DeviceStatus
import xo.core.DeviceView
import xo.core.ThemeChoice
import xo.core.transfer.OutgoingFile
import xo.core.transfer.formatBytes
import java.io.File
import java.util.UUID

/**
 * "X Omnicron" in Android's Share menu: send photos, files, text or a link from any app to a
 * connected device. Files go as a normal transfer (the other device's file permission applies);
 * text and links go as a message.
 *
 * Android grants read access to shared files only for a while, so files are first copied to
 * the app's cache; the copy is deleted once the transfer ends (or after a day).
 */
class ShareActivity : ComponentActivity() {
    private val app get() = application as XoApp

    private data class Shared(val text: String?, val uris: List<Uri>)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shared = read(intent)
        if (shared == null) {
            Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // Devices connect by themselves once the node runs.
        if (app.node.value == null) ContextCompat.startForegroundService(this, Intent(this, NodeService::class.java))
        setContent {
            val s = app.settings
            val dark = when (s.theme) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            XoTheme(s.scale, dark, s.accent) { ShareScreen(shared) }
        }
    }

    private fun read(i: Intent): Shared? {
        val uris = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamExtra(i))
            Intent.ACTION_SEND_MULTIPLE -> streamListExtra(i)
            else -> return null
        }
        val text = (i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: i.getStringExtra(Intent.EXTRA_SUBJECT))?.trim()?.takeIf { it.isNotEmpty() }
        return if (uris.isEmpty() && text == null) null else Shared(text, uris)
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamListExtra(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()

    @Composable
    private fun ShareScreen(shared: Shared) {
        val node by app.node.collectAsStateWithLifecycle()
        val devices by (node?.devices ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
        val connected = devices.filter { it.status == DeviceStatus.CONNECTED && it.trusted }
        var busy by remember { mutableStateOf<String?>(null) }

        Scaffold(containerColor = MaterialTheme.colorScheme.background) { pad ->
            LazyColumn(Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(32.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("Send with X Omnicron", style = Xo.Heading, modifier = Modifier.weight(1f))
                        XoIconButton(XoIcons.Close, "Cancel", { finish() })
                    }
                }
                item {
                    XoCard(padding = 18.dp, gap = 6.dp) {
                        SectionLabel("Sending")
                        if (shared.uris.isNotEmpty()) {
                            Text(if (shared.uris.size == 1) "1 file" else "${shared.uris.size} files", style = Xo.Emphasis)
                            Text("Sent as a file transfer: the other device may ask its user first.", style = Xo.Caption, color = Muted)
                        } else {
                            Text(shared.text.orEmpty(), style = Xo.Body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            Text("Sent as a message. A link can be opened on the other device.", style = Xo.Caption, color = Muted)
                        }
                    }
                }
                item { GroupTitle("Choose a device", connected.size, Modifier.padding(top = 8.dp)) }
                if (connected.isEmpty()) item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Muted)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "No device is connected yet. Keep this open: paired devices on the same Wi-Fi, hotspot or USB cable connect by themselves.",
                            style = Xo.Body, color = Muted,
                        )
                    }
                }
                items(connected, key = { it.id }) { d ->
                    XoCard(Modifier.clickable(enabled = busy == null) { send(d, shared) { busy = it } }, padding = 16.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DeviceIcon(phoneDeviceIcon(d), Ok, size = 44.dp)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(d.name, style = Xo.Title)
                                Text(listOfNotNull(d.os, d.connectionMethod).joinToString(" · "), style = Xo.Caption, color = Muted)
                            }
                            if (busy == d.id) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = Xo.Ink)
                            else Icon(XoIcons.Send, null, tint = Xo.Subtle, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }

    private fun send(d: DeviceView, shared: Shared, setBusy: (String?) -> Unit) {
        if (shared.uris.isEmpty()) {
            val ok = app.messages.send(d.id, shared.text.orEmpty())
            toast(if (ok) "Sent to ${d.name}" else "Could not send to ${d.name}")
            if (ok) finish()
            return
        }
        setBusy(d.id)
        lifecycleScope.launch {
            val copied = withContext(Dispatchers.IO) { runCatching { copyToOutbox(shared.uris) } }
            copied.onSuccess { (dir, files) ->
                if (files.isEmpty()) {
                    dir.deleteRecursively()
                    toast("Could not read the shared files")
                    setBusy(null)
                    return@launch
                }
                val title = if (files.size == 1) files[0].path else "${files.size} files"
                val id = app.transfers.send(d.id, d.name, title, false, files)
                if (id != null) app.outboxDirs[id] = dir else dir.deleteRecursively()
                val skipped = shared.uris.size - files.size
                toast("Sending $title (${formatBytes(files.sumOf { it.size })}) to ${d.name}" + if (skipped > 0) " · $skipped could not be read" else "")
                finish()
            }.onFailure {
                toast("Could not prepare the files: ${it.message}")
                setBusy(null)
            }
        }
    }

    /** Copies the shared files into a new folder of the outbox. Files that can't be read are skipped. */
    private fun copyToOutbox(uris: List<Uri>): Pair<File, List<OutgoingFile>> {
        val dir = File(app.outbox, UUID.randomUUID().toString()).apply { mkdirs() }
        val used = mutableSetOf<String>()
        val files = uris.mapIndexedNotNull { i, uri ->
            runCatching {
                val name = uniqueName(displayName(uri) ?: "shared-${i + 1}", used)
                val f = File(dir, name)
                contentResolver.openInputStream(uri)!!.use { input -> f.outputStream().use { input.copyTo(it, 256 * 1024) } }
                OutgoingFile(path = name, size = f.length(), source = f.absolutePath)
            }.getOrNull()
        }
        return dir to files
    }

    private fun displayName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    private fun uniqueName(raw: String, used: MutableSet<String>): String {
        val clean = raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().trimStart('.').ifEmpty { "file" }.take(150)
        var name = clean
        var n = 2
        while (!used.add(name.lowercase())) {
            val dot = clean.lastIndexOf('.')
            name = if (dot > 0) "${clean.substring(0, dot)} ($n)${clean.substring(dot)}" else "$clean ($n)"
            n++
        }
        return name
    }

    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
}
