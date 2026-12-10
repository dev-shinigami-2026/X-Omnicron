package xo.android

import android.app.Application
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xo.core.NodeConfig
import xo.core.OmnicronNode
import xo.core.transfer.TransferEngine
import xo.core.clipboard.ClipboardService
import xo.core.remote.RemoteControlService
import xo.core.screen.ScreenShareService
import xo.core.messages.MessageService
import xo.core.messages.NotificationService
import java.io.File

class XoApp : Application() {
    private val _node = MutableStateFlow<OmnicronNode?>(null)
    /** The running node, or null while the background service is stopped. */
    val node: StateFlow<OmnicronNode?> = _node.asStateFlow()

    private val logger: (String) -> Unit = { Log.i("XOmnicron", it) } // Some vendors (vivo) drop debug-level logs.
    private val storageDir by lazy { File(filesDir, "xomnicron") }

    /** Where received files go, and how picked files are read. */
    val fileAccess by lazy { AndroidFileAccess(this, storageDir) }

    /** File transfers. Outlives a node restart: unfinished transfers continue on the next connection. */
    val transfers by lazy { TransferEngine(storageDir, fileAccess, AndroidTransferHistory(this, store), logger, store) }

    /** Seals stored secrets with a key that never leaves the Android Keystore. */
    private val protector by lazy { runCatching { KeystoreProtector.also { it.protect(byteArrayOf(1)) } }.getOrNull() }

    /** Encrypts everything X Omnicron keeps in its folder (keys, trusted devices, history). */
    val store by lazy { xo.core.security.SecureStore.open(storageDir, protector, logger) }

    val clipboardAccess by lazy { AndroidClipboard(this) }
    val clipboard by lazy { ClipboardService(clipboardAccess, logger) }

    /** This phone controls computers; it can't be controlled itself (no injector). */
    val remote by lazy { RemoteControlService(injector = null, logger = logger) }

    /** Interface scale, second-monitor stream settings and overlay choices. */
    val settings by lazy { AndroidSettings(this) }

    /** This phone shows computers' screens; it doesn't share its own (no screen source). */
    val screen by lazy { ScreenShareService(source = null, logger = logger) }

    /** Text and links to and from trusted devices (shown only; kept in memory). */
    val messages by lazy { MessageService(logger) }

    /** Forwards this phone's notifications to computers the user allowed (needs notification access). */
    val notifications by lazy { NotificationService(PhoneNotifications, logger) }

    /** Copies of files shared from other apps, kept until they've been sent (see [ShareActivity]). */
    val outbox by lazy { File(cacheDir, "outbox").apply { mkdirs() } }
    /** Outbox folder per transfer id: deleted when that transfer ends for good. */
    val outboxDirs = java.util.concurrent.ConcurrentHashMap<String, File>()

    override fun onCreate() {
        super.onCreate()
        PhoneNotifications.init(this)
        // Shared files are copied here before sending; a day is ample for any transfer to finish.
        Thread {
            val old = System.currentTimeMillis() - 86_400_000
            outbox.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
        }.start()
    }

    @Synchronized
    fun startNode(): OmnicronNode {
        _node.value?.let { if (it.running) return it }
        val n = OmnicronNode(
            identity = KeystoreIdentity(),
            storageDir = storageDir,
            defaultName = deviceName(),
            os = "Android ${Build.VERSION.RELEASE}",
            config = NodeConfig(
                router = AndroidLocalRouter(this, logger),
                mdns = NsdPlatform(this, logger),
                // A computer with this phone on a USB cable sets up this tunnel (adb reverse) by itself.
                tunnelPorts = listOf(xo.core.DEFAULT_USB_TUNNEL_PORT),
                details = { androidDetails(this) },
                protector = protector,
            ),
            logger = logger,
        )
        n.register(transfers)
        n.register(clipboard)
        n.register(remote)
        n.register(screen)
        n.register(messages)
        n.register(notifications)
        n.start()
        _node.value = n
        return n
    }

    @Synchronized
    fun stopNode() {
        _node.value?.stop()
        _node.value = null
    }

    private fun deviceName(): String {
        // Many vendors (e.g. vivo) leave DEVICE_NAME as the model code but keep the friendly
        // marketing name as the Bluetooth name, so prefer whichever isn't just the model code.
        val candidates = listOf(
            runCatching { Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull(),
            runCatching { Settings.Secure.getString(contentResolver, "bluetooth_name") }.getOrNull(),
        ).filterNotNull().map { it.trim() }.filter { it.isNotEmpty() }
        // Fall back to "vivo V2312" rather than a bare model code.
        return candidates.firstOrNull { !it.equals(Build.MODEL, ignoreCase = true) }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"
    }
}
