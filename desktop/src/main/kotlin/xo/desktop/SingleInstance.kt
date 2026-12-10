package xo.desktop

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileLock

/**
 * One X Omnicron per data folder. Since closing the window can leave it running in the tray,
 * opening it again from the Start menu must bring back that window, not start a second copy
 * (which couldn't use the same port or identity).
 *
 * The first instance holds a lock on a file in the data folder and listens on a loopback-only
 * port written next to it. A later instance finds the lock taken, asks the first to show its
 * window, and exits.
 */
class SingleInstance private constructor(private val lock: FileLock, private val server: ServerSocket) {
    fun listen(onShow: () -> Unit) {
        Thread({
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { s ->
                        s.soTimeout = 2_000
                        val line = s.getInputStream().bufferedReader().readLine()
                        if (line == SHOW) onShow()
                    }
                }
            }
        }, "xo-single-instance").apply { isDaemon = true }.start()
    }

    fun close() {
        runCatching { server.close() }
        runCatching { lock.release(); lock.channel().close() }
    }

    companion object {
        private const val SHOW = "show"

        /** This process is the one: returns the holder. Null: another instance runs and was asked to show itself. */
        fun acquire(dataDir: File): SingleInstance? {
            dataDir.mkdirs()
            val lockFile = File(dataDir, "instance.lock")
            val portFile = File(dataDir, "instance.port")
            val channel = RandomAccessFile(lockFile, "rw").channel
            val lock = runCatching { channel.tryLock() }.getOrNull()
            if (lock == null) {
                channel.close()
                val port = runCatching { portFile.readText().trim().toInt() }.getOrNull()
                if (port != null) runCatching {
                    Socket(InetAddress.getLoopbackAddress(), port).use { it.getOutputStream().write("$SHOW\n".toByteArray()) }
                }
                return null
            }
            val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
            portFile.writeText(server.localPort.toString())
            return SingleInstance(lock, server)
        }
    }
}

/**
 * "Start X Omnicron when I sign in to Windows": a value under the current user's Run key, so it
 * needs no administrator rights and affects only this user. Offered only in the installed app,
 * where the launcher's path is known.
 */
object Autostart {
    private const val KEY = """Software\Microsoft\Windows\CurrentVersion\Run"""
    private const val NAME = "X Omnicron"
    private val HKCU get() = com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
    private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** The installed launcher; null when run from a build (java.exe), where starting at sign-in makes no sense. */
    internal val launcher: String? by lazy {
        listOfNotNull(System.getProperty("jpackage.app-path"), ProcessHandle.current().info().command().orElse(null))
            .map(::File).firstOrNull { it.isFile && it.name.endsWith(".exe", true) && !it.name.startsWith("java", true) }?.absolutePath
    }

    val supported: Boolean get() = windows && launcher != null

    /** The command Windows runs at sign-in. */
    private val command get() = "\"$launcher\" --minimized"

    /** On, and pointing at this installation (an entry left by an older install elsewhere counts as off). */
    fun isEnabled(): Boolean = supported && runCatching {
        com.sun.jna.platform.win32.Advapi32Util.registryValueExists(HKCU, KEY, NAME) &&
            com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(HKCU, KEY, NAME) == command
    }.getOrDefault(false)

    /** True if the change was made. Only this user's Run key is touched; no administrator rights needed. */
    fun setEnabled(on: Boolean): Boolean {
        if (!supported) return false
        return runCatching {
            if (on) {
                com.sun.jna.platform.win32.Advapi32Util.registrySetStringValue(HKCU, KEY, NAME, command)
            } else if (com.sun.jna.platform.win32.Advapi32Util.registryValueExists(HKCU, KEY, NAME)) {
                com.sun.jna.platform.win32.Advapi32Util.registryDeleteValue(HKCU, KEY, NAME)
            }
        }.isSuccess
    }
}