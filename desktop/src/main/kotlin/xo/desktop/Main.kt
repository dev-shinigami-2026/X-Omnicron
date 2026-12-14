package xo.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.res.useResource
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import kotlinx.coroutines.flow.MutableSharedFlow
import xo.core.messages.MessageService
import xo.core.messages.NotificationService
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import xo.core.DEFAULT_TCP_PORT
import xo.core.NodeConfig
import xo.core.OmnicronNode
import xo.core.identity.FileIdentity
import xo.core.security.SecureStore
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
 *   --minimized       start in the system tray without opening the window (used when starting with Windows)
 *   --web-dev-port=N  with the web viewer on, also serve it on http://localhost:N (testing the page on this computer)
 */
fun main(args: Array<String>) {
    // Also set in the launcher's JVM args; repeated here for runs from an IDE.
    System.setProperty("java.net.preferIPv4Stack", "true")
    val minimized = "--minimized" in args
    val opts = args.mapNotNull { a ->
        a.removePrefix("--").split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] }
    }.toMap()
    val dataDir = File(opts["data-dir"] ?: defaultDataDir())
    val port = opts["port"]?.toIntOrNull() ?: DEFAULT_TCP_PORT
    // Already running (perhaps only in the tray): bring that window forward instead.
    val instance = SingleInstance.acquire(dataDir) ?: return

    // Filled in below; read only when another device asks for this computer's details.
    var canShare = false
    var canBeControlled = false
    // Everything kept in the data folder is encrypted; the key is sealed with DPAPI on Windows.
    val protector = desktopProtector()
    val store = SecureStore.open(dataDir, protector) { println(it) }
    val node = OmnicronNode(
        identity = FileIdentity(dataDir, store),
        storageDir = dataDir,
        defaultName = computerName(),
        os = osDescription(),
        config = NodeConfig(
            tcpPort = port,
            extraBeaconHosts = listOf("127.0.0.1"),
            // --mdns=off disables mDNS (e.g. a second instance on the same computer).
            mdns = if (opts["mdns"] == "off") null else JmdnsPlatform { println(it) },
            details = { desktopDetails(screenCapable = canShare, controllable = canBeControlled) },
            protector = protector,
        ),
        logger = { println(it) },
    )
    val receiveFolder = ReceiveFolder(dataDir)
    val transfers = TransferEngine(
        storageDir = dataDir,
        files = LocalFileAccess({ receiveFolder.current }, File(dataDir, "parts")),
        history = SqliteTransferHistory(File(dataDir, "history.db"), store),
        logger = { println(it) },
        store = store,
    )
    node.register(transfers)
    val clipboardAccess = AwtClipboard { println(it) }
    val clipboard = ClipboardService(clipboardAccess) { println(it) }
    node.register(clipboard)
    clipboardAccess.watch(clipboard::localChanged)
    val remote = RemoteControlService(createInjector { println(it) }) { println(it) }
    node.register(remote)
    val settings = DesktopSettings(dataDir)
    val screenSource = createScreenSource(settings) { println(it) }
    val screen = ScreenShareService(screenSource) { println(it) }
    node.register(screen)
    val messages = MessageService(logger = { println(it) })
    node.register(messages)
    val notifications = NotificationService(source = null) { println(it) }
    node.register(notifications)
    canShare = screen.canShare
    canBeControlled = remote.canBeControlled
    node.start()
    val usb = UsbBridge({ node.local.value.port }) { println(it) }
    usb.setEnabled(settings.usbBridge)
    usb.start()
    val web = DesktopWebViewer(node, dataDir, settings, opts["web-dev-port"]?.toIntOrNull()) { println(it) }
    web.applySetting()

    val showRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    instance.listen { showRequests.tryEmit(Unit) }
    val openMessages = MutableSharedFlow<String?>(extraBufferCapacity = 4)

    application {
        val tray = isTraySupported
        var visible by remember { mutableStateOf(!(minimized && tray)) }
        val trayState = rememberTrayState()
        val icon = remember { BitmapPainter(useResource("xo-icon.png", ::loadImageBitmap)) }
        fun quit() {
            web.stop()
            usb.stop()
            node.stop()
            instance.close()
            exitApplication()
        }
        LaunchedEffect(Unit) { showRequests.collect { visible = true } }
        if (tray) {
            Tray(
                icon = icon, state = trayState, tooltip = "X Omnicron",
                onAction = { visible = true },
                menu = {
                    Item("Open X Omnicron", onClick = { visible = true })
                    Item("Messages", onClick = { visible = true; openMessages.tryEmit(null) })
                    Separator()
                    Item("Quit X Omnicron", onClick = ::quit)
                },
            )
        }
        Window(
            onCloseRequest = {
                if (tray && settings.keepInTray) {
                    visible = false
                    if (!settings.trayTipShown) {
                        settings.markTrayTipShown()
                        trayState.sendNotification(Notification("X Omnicron is still running", "Your devices can still reach this computer. To quit, right-click the X Omnicron icon in the tray.", Notification.Type.Info))
                    }
                } else {
                    quit()
                }
            },
            visible = visible,
            title = "X Omnicron",
            icon = icon,
            state = rememberWindowState(size = DpSize(1180.dp, 780.dp)),
        ) {
            // Small laptops can shrink the window a long way; below this the layout would have to clip.
            LaunchedEffect(Unit) { window.minimumSize = java.awt.Dimension(560, 520) }
            LaunchedEffect(visible) {
                if (visible) {
                    if (window.extendedState == java.awt.Frame.ICONIFIED) window.extendedState = java.awt.Frame.NORMAL
                    window.toFront()
                    window.requestFocus()
                }
            }
            val dark = when (settings.theme) {
                xo.core.ThemeChoice.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                xo.core.ThemeChoice.DARK -> true
                xo.core.ThemeChoice.LIGHT -> false
            }
            XoTheme(settings.scale, dark, settings.accent, reducedMotion = remember { systemReducedMotion() }) {
                DesktopApp(
                    node, transfers, receiveFolder, clipboard, remote, screen, settings, screenSource, usb, messages, notifications, web,
                    openRequest = openMessages,
                    popup = { title, text -> if (tray) trayState.sendNotification(Notification(title, text, Notification.Type.None)) },
                    windowActive = { window.isVisible && window.isActive },
                )
            }
        }
    }
}

/** Each OS's usual place for app data. An existing ~/.xomnicron (earlier builds) keeps being used. */
private fun defaultDataDir(): String {
    val home = System.getProperty("user.home")
    val os = System.getProperty("os.name").orEmpty()
    System.getenv("APPDATA")?.takeIf { os.startsWith("Windows") }?.let { return File(it, "XOmnicron").path }
    File(home, ".xomnicron").takeIf { it.isDirectory }?.let { return it.path }
    return when {
        os.startsWith("Mac") -> File(home, "Library/Application Support/XOmnicron").path
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "xomnicron").path
    }
}

/** The name other devices see first (the user can rename it). GUI apps on macOS and Linux often have no HOSTNAME variable. */
private fun computerName(): String =
    System.getenv("COMPUTERNAME")?.takeIf { it.isNotBlank() }
        ?: System.getenv("HOSTNAME")?.takeIf { it.isNotBlank() }
        ?: runCatching { java.net.InetAddress.getLocalHost().hostName.removeSuffix(".local") }.getOrNull()?.takeIf { it.isNotBlank() && it != "localhost" }
        ?: "My computer"

private fun osDescription(): String {
    val name = System.getProperty("os.name") ?: "Unknown OS"
    return if (name.startsWith("Windows")) name else "$name ${System.getProperty("os.version") ?: ""}".trim()
}

/** Windows' "Show animations in Windows" switch (off: less motion). */
private fun systemReducedMotion(): Boolean = runCatching {
    if (System.getProperty("os.name")?.startsWith("Windows") != true) return false
    val v = com.sun.jna.ptr.IntByReference()
    // SPI_GETCLIENTAREAANIMATION = 0x1042
    MotionApi.lib.SystemParametersInfoW(0x1042, 0, v, 0) && v.value == 0
}.getOrDefault(false)

private interface MotionApi : com.sun.jna.win32.StdCallLibrary {
    fun SystemParametersInfoW(action: Int, param: Int, value: com.sun.jna.ptr.IntByReference, winIni: Int): Boolean

    companion object {
        val lib: MotionApi by lazy { com.sun.jna.Native.load("user32", MotionApi::class.java) }
    }
}