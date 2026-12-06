package xo.desktop

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import xo.core.DEFAULT_TCP_PORT
import xo.core.NodeConfig
import xo.core.OmnicronNode
import xo.core.identity.FileIdentity
import xo.core.clipboard.ClipboardService
import xo.core.remote.RemoteControlService
import xo.core.screen.ScreenShareService
import xo.core.transfer.LocalFileAccess
import xo.core.transfer.TransferEngine
import java.io.File
import java.util.Properties

/** Where received files go. Defaults to Downloads/X Omnicron; the user can change it. */
class ReceiveFolder(dataDir: File) {
    private val file = File(dataDir, "transfer.properties")
    private val props = Properties().apply { if (file.isFile) file.inputStream().use { load(it) } }
    val default = File(File(System.getProperty("user.home"), "Downloads"), "X Omnicron")

    @Volatile var current: File = props.getProperty("folder")?.let(::File) ?: default
        private set

    fun set(folder: File) {
        current = folder
        props.setProperty("folder", folder.absolutePath)
        file.parentFile?.mkdirs()
        file.outputStream().use { props.store(it, "X Omnicron transfer settings") }
    }
}

/**
 * Optional arguments (useful for running two instances on one computer):
 *   --data-dir=PATH   where identity, trusted devices and settings are stored
 *   --port=N          TCP port to listen on (default 47821)
 */
fun main(args: Array<String>) {
    // Also set in the launcher's JVM args; repeated here for runs from an IDE.
    System.setProperty("java.net.preferIPv4Stack", "true")
    val opts = args.mapNotNull { a ->
        a.removePrefix("--").split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
    }.toMap()
    val dataDir = File(opts["data-dir"] ?: defaultDataDir())
    val port = opts["port"]?.toIntOrNull() ?: DEFAULT_TCP_PORT

    val node = OmnicronNode(
        identity = FileIdentity(dataDir),
        storageDir = dataDir,
        defaultName = System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME") ?: "My computer",
        os = osDescription(),
        config = NodeConfig(
            tcpPort = port,
            extraBeaconHosts = listOf("127.0.0.1"),
            // --mdns=off disables mDNS (e.g. a second instance on the same computer).
            mdns = if (opts["mdns"] == "off") null else JmdnsPlatform { println(it) },
        ),
        logger = { println(it) },
    )
    val receiveFolder = ReceiveFolder(dataDir)
    val transfers = TransferEngine(
        storageDir = dataDir,
        files = LocalFileAccess({ receiveFolder.current }, File(dataDir, "parts")),
        history = SqliteTransferHistory(File(dataDir, "history.db")),
        logger = { println(it) },
    )
    node.register(transfers)
    val clipboardAccess = AwtClipboard { println(it) }
    val clipboard = ClipboardService(clipboardAccess) { println(it) }
    node.register(clipboard)
    clipboardAccess.watch(clipboard::localChanged)
    val remote = RemoteControlService(createInjector { println(it) }) { println(it) }
    node.register(remote)
    val screen = ScreenShareService(createScreenSource { println(it) }) { println(it) }
    node.register(screen)
    node.start()

    application {
        Window(
            onCloseRequest = {
                node.stop()
                exitApplication()
            },
            title = "X Omnicron",
            state = rememberWindowState(size = DpSize(1180.dp, 780.dp)),
        ) {
            XoTheme { DesktopApp(node, transfers, receiveFolder, clipboard, remote, screen) }
        }
    }
}

private fun defaultDataDir(): String {
    val appData = System.getenv("APPDATA")
    return if (appData != null) File(appData, "XOmnicron").path else File(System.getProperty("user.home"), ".xomnicron").path
}

private fun osDescription(): String {
    val name = System.getProperty("os.name") ?: "Unknown OS"
    return if (name.startsWith("Windows")) name else "$name ${System.getProperty("os.version") ?: ""}".trim()
}
