package xo.desktop

import com.sun.jna.platform.win32.Crypt32Util
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xo.core.DEFAULT_USB_TUNNEL_PORT
import xo.core.DeviceDetails
import xo.core.security.DataProtector
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Windows DPAPI: data can only be read back by this Windows user on this computer. */
object DpapiProtector : DataProtector {
    override val label = "Windows Data Protection (DPAPI)"
    override fun protect(data: ByteArray): ByteArray = Crypt32Util.cryptProtectData(data)
    override fun unprotect(data: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(data)
}

fun desktopProtector(): DataProtector? =
    if (System.getProperty("os.name")?.startsWith("Windows") == true) DpapiProtector else null

/** What this computer may tell its trusted devices (read from the OS; nothing invented). */
fun desktopDetails(screenCapable: Boolean, controllable: Boolean): DeviceDetails {
    val os = System.getProperty("os.name") ?: "Unknown"
    val mem = runCatching {
        (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize / (1024 * 1024)
    }.getOrNull()
    val screen = runCatching {
        val d = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
        val m = d.displayMode
        Triple(m.width, m.height, m.refreshRate)
    }.getOrNull()
    val arch = when (val a = System.getProperty("os.arch")?.lowercase()) {
        "amd64", "x86_64" -> "x64"
        "aarch64", "arm64" -> "ARM64"
        else -> a
    }
    return DeviceDetails(
        model = biosValue("SystemProductName"),
        manufacturer = biosValue("SystemManufacturer"),
        osVersion = "$os ${System.getProperty("os.version") ?: ""}".trim(),
        arch = arch,
        cpuCores = Runtime.getRuntime().availableProcessors(),
        memoryMb = mem,
        screen = screen?.let { "${it.first} × ${it.second}" },
        refreshHz = screen?.third?.takeIf { it > 0 },
        capabilities = buildList {
            add("Send and receive files")
            add("Shared clipboard")
            if (screenCapable) add("Share its screen")
            if (controllable) add("Be controlled remotely")
        },
    )
}

/** The computer's model and maker as its firmware reports them (Windows registry). */
private fun biosValue(name: String): String? = runCatching {
    if (System.getProperty("os.name")?.startsWith("Windows") != true) return null
    com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(
        com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE, "HARDWARE\\DESCRIPTION\\System\\BIOS", name,
    ).trim().takeIf { it.isNotEmpty() && !it.equals("To be filled by O.E.M.", true) && !it.equals("System Product Name", true) }
}.getOrNull()

/** One Android device as adb sees it. */
data class UsbPhone(val serial: String, val state: String, val model: String?) {
    val ready get() = state == "device"
    val label get() = model?.replace('_', ' ') ?: serial
}

data class UsbState(
    /** Path of adb, or null when Android platform tools aren't installed. */
    val adb: String? = null,
    val phones: List<UsbPhone> = emptyList(),
    /** Phones whose tunnel to this computer is set up right now. */
    val tunnels: Set<String> = emptySet(),
    val error: String? = null,
    val enabled: Boolean = true,
)

/**
 * Makes USB connections automatic: when a phone with USB debugging is plugged in, this sets up
 * "adb reverse" so the phone's app reaches this computer through the cable (the phone finds it
 * by itself, see NodeConfig.tunnelPorts). Uses the Android platform tools when installed;
 * nothing is downloaded.
 */
class UsbBridge(private val listenPort: () -> Int, private val log: (String) -> Unit) {
    private val _state = MutableStateFlow(UsbState(adb = findAdb()))
    val state: StateFlow<UsbState> = _state.asStateFlow()
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        thread(name = "xo-usb", isDaemon = true) {
            while (running) {
                runCatching { poll() }.onFailure { e -> _state.value = _state.value.copy(error = e.message) }
                Thread.sleep(if (_state.value.adb == null) 15_000 else 3_000)
            }
        }
    }

    fun stop() {
        running = false
    }

    fun setEnabled(on: Boolean) {
        _state.value = _state.value.copy(enabled = on)
        if (!on) thread(isDaemon = true) { removeTunnels() }
    }

    private fun poll() {
        val adb = _state.value.adb ?: findAdb()?.also { _state.value = _state.value.copy(adb = it) } ?: return
        if (!_state.value.enabled) return
        val out = run(adb, "devices", "-l") ?: return
        val phones = out.lines().drop(1).mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 2) return@mapNotNull null
            UsbPhone(parts[0], parts[1], parts.firstOrNull { it.startsWith("model:") }?.removePrefix("model:"))
        }
        val port = listenPort()
        val tunnels = HashSet<String>()
        for (p in phones.filter { it.ready }) {
            val list = run(adb, "-s", p.serial, "reverse", "--list").orEmpty()
            val wanted = "tcp:$DEFAULT_USB_TUNNEL_PORT tcp:$port"
            if (list.contains(wanted)) {
                tunnels += p.serial
            } else if (port > 0 && run(adb, "-s", p.serial, "reverse", "tcp:$DEFAULT_USB_TUNNEL_PORT", "tcp:$port") != null) {
                log("[usb] Tunnel ready for ${p.label}")
                tunnels += p.serial
            }
        }
        _state.value = _state.value.copy(phones = phones, tunnels = tunnels, error = null)
    }

    private fun removeTunnels() {
        val adb = _state.value.adb ?: return
        for (serial in _state.value.tunnels) run(adb, "-s", serial, "reverse", "--remove", "tcp:$DEFAULT_USB_TUNNEL_PORT")
        _state.value = _state.value.copy(tunnels = emptySet())
    }

    private fun run(vararg cmd: String): String? = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(10, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            null
        } else if (p.exitValue() == 0) text else null
    } catch (e: Exception) {
        null
    }

    companion object {
        /** adb from PATH, ANDROID_HOME / ANDROID_SDK_ROOT or the default Android Studio SDK folder. */
        fun findAdb(): String? {
            val exe = if (System.getProperty("os.name")?.startsWith("Windows") == true) "adb.exe" else "adb"
            val candidates = buildList {
                System.getenv("PATH")?.split(File.pathSeparator)?.forEach { add(File(it, exe)) }
                listOf("ANDROID_HOME", "ANDROID_SDK_ROOT").mapNotNull { System.getenv(it) }.forEach { add(File(File(it, "platform-tools"), exe)) }
                System.getenv("LOCALAPPDATA")?.let { add(File(it, "Android/Sdk/platform-tools/$exe")) }
                System.getProperty("user.home")?.let {
                    add(File(it, "Library/Android/sdk/platform-tools/$exe"))
                    add(File(it, "Android/Sdk/platform-tools/$exe"))
                }
            }
            return candidates.firstOrNull { it.isFile }?.absolutePath
        }
    }
}
