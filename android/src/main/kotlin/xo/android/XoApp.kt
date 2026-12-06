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
import java.io.File

class XoApp : Application() {
    private val _node = MutableStateFlow<OmnicronNode?>(null)
    /** The running node, or null while the background service is stopped. */
    val node: StateFlow<OmnicronNode?> = _node.asStateFlow()

    @Synchronized
    fun startNode(): OmnicronNode {
        _node.value?.let { if (it.running) return it }
        val logger: (String) -> Unit = { Log.i("XOmnicron", it) } // Some vendors (vivo) drop debug-level logs.
        val n = OmnicronNode(
            identity = KeystoreIdentity(),
            storageDir = File(filesDir, "xomnicron"),
            defaultName = deviceName(),
            os = "Android ${Build.VERSION.RELEASE}",
            config = NodeConfig(router = AndroidLocalRouter(this, logger)),
            logger = logger,
        )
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
