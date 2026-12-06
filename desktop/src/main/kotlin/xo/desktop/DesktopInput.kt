package xo.desktop

import com.sun.jna.platform.win32.BaseTSD
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import xo.core.clipboard.ClipboardAccess
import xo.core.remote.InputInjector
import xo.core.remote.MouseButton
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

fun createInjector(log: (String) -> Unit): InputInjector? = when {
    GraphicsEnvironment.isHeadless() -> null
    System.getProperty("os.name").startsWith("Windows") -> runCatching { WindowsInjector(log) }.onFailure { log("Remote control unavailable: $it") }.getOrNull()
    else -> runCatching { RobotInjector() }.onFailure { log("Remote control unavailable: $it") }.getOrNull()
}

/**
 * Windows input through SendInput: relative mouse motion, all buttons, both wheels, Unicode
 * text and media keys. Windows doesn't let it type into apps running as administrator or
 * on the lock / UAC screen; that limit is the operating system's, not X Omnicron's.
 */
class WindowsInjector(private val log: (String) -> Unit) : InputInjector {
    override val unavailableReason: String? = null
    private val user32 = User32.INSTANCE

    override fun move(dx: Int, dy: Int) = mouse(listOf(Triple(dx, dy, MOVE) to 0))

    /** Absolute position on one monitor. */
    override fun moveTo(displayId: String, x: Double, y: Double): Boolean = WinDisplays.physical {
        val m = WinDisplays.monitors().firstOrNull { it.id == displayId } ?: return@physical false
        // Physical pixels, exact on any layout. (SendInput's normalized absolute coordinates drift
        // when monitors use different scaling, e.g. a 125% laptop next to a 100% virtual display.)
        User32Ex.I.SetPhysicalCursorPos((m.x + x * (m.w - 1)).roundToInt(), (m.y + y * (m.h - 1)).roundToInt())
    }

    override fun button(button: MouseButton, down: Boolean) {
        val flag = when (button) {
            MouseButton.LEFT -> if (down) 0x0002 else 0x0004
            MouseButton.RIGHT -> if (down) 0x0008 else 0x0010
            MouseButton.MIDDLE -> if (down) 0x0020 else 0x0040
        }
        mouse(listOf(Triple(0, 0, flag) to 0))
    }

    override fun scroll(dy: Int, dx: Int) {
        val events = buildList {
            if (dy != 0) add(Triple(0, 0, 0x0800) to dy * 120)
            if (dx != 0) add(Triple(0, 0, 0x1000) to dx * 120)
        }
        if (events.isNotEmpty()) mouse(events)
    }

    override fun text(text: String) {
        val events = mutableListOf<Triple<Int, Int, Int>>() // (vk, scan, flags)
        for (ch in text) {
            when (ch) {
                '\n' -> { events += Triple(VK_RETURN, 0, 0); events += Triple(VK_RETURN, 0, KEYUP) }
                '\r' -> Unit
                '\t' -> { events += Triple(0x09, 0, 0); events += Triple(0x09, 0, KEYUP) }
                else -> { events += Triple(0, ch.code, UNICODE); events += Triple(0, ch.code, UNICODE or KEYUP) }
            }
        }
        events.chunked(200).forEach(::keyboard)
    }

    override fun keys(keys: List<String>) {
        val vks = keys.map { vk(it) ?: return log("[remote] Unknown key $it") }
        val down = vks.map { Triple(it, 0, if (it in EXTENDED) EXTENDEDKEY else 0) }
        val up = vks.reversed().map { Triple(it, 0, KEYUP or (if (it in EXTENDED) EXTENDEDKEY else 0)) }
        keyboard(down + up)
    }

    private fun mouse(events: List<Pair<Triple<Int, Int, Int>, Int>>) {
        @Suppress("UNCHECKED_CAST")
        val arr = WinUser.INPUT().toArray(events.size) as Array<WinUser.INPUT>
        events.forEachIndexed { i, (e, data) ->
            arr[i].type = WinDef.DWORD(WinUser.INPUT.INPUT_MOUSE.toLong())
            arr[i].input.setType("mi")
            arr[i].input.mi.dx = WinDef.LONG(e.first.toLong())
            arr[i].input.mi.dy = WinDef.LONG(e.second.toLong())
            arr[i].input.mi.mouseData = WinDef.DWORD(data.toLong() and 0xFFFFFFFFL)
            arr[i].input.mi.dwFlags = WinDef.DWORD(e.third.toLong())
            arr[i].input.mi.time = WinDef.DWORD(0)
            arr[i].input.mi.dwExtraInfo = BaseTSD.ULONG_PTR(0)
        }
        send(arr)
    }

    private fun keyboard(events: List<Triple<Int, Int, Int>>) {
        if (events.isEmpty()) return
        @Suppress("UNCHECKED_CAST")
        val arr = WinUser.INPUT().toArray(events.size) as Array<WinUser.INPUT>
        events.forEachIndexed { i, (vk, scan, flags) ->
            arr[i].type = WinDef.DWORD(WinUser.INPUT.INPUT_KEYBOARD.toLong())
            arr[i].input.setType("ki")
            arr[i].input.ki.wVk = WinDef.WORD(vk.toLong())
            arr[i].input.ki.wScan = WinDef.WORD(scan.toLong())
            arr[i].input.ki.dwFlags = WinDef.DWORD(flags.toLong())
            arr[i].input.ki.time = WinDef.DWORD(0)
            arr[i].input.ki.dwExtraInfo = BaseTSD.ULONG_PTR(0)
        }
        send(arr)
    }

    private fun send(arr: Array<WinUser.INPUT>) {
        val sent = user32.SendInput(WinDef.DWORD(arr.size.toLong()), arr, arr[0].size()).toInt()
        if (sent != arr.size) log("[remote] Windows accepted $sent of ${arr.size} input events (blocked by an administrator window or the lock screen?)")
    }

    private companion object {
        const val MOVE = 0x0001
        const val KEYUP = 0x0002
        const val UNICODE = 0x0004
        const val EXTENDEDKEY = 0x0001
        const val VK_RETURN = 0x0D

        val NAMED = mapOf(
            "ctrl" to 0x11, "alt" to 0x12, "shift" to 0x10, "win" to 0x5B, "esc" to 0x1B, "tab" to 0x09,
            "enter" to 0x0D, "backspace" to 0x08, "delete" to 0x2E, "insert" to 0x2D, "space" to 0x20,
            "left" to 0x25, "up" to 0x26, "right" to 0x27, "down" to 0x28, "home" to 0x24, "end" to 0x23,
            "pageup" to 0x21, "pagedown" to 0x22, "printscreen" to 0x2C, "capslock" to 0x14,
            "volumeup" to 0xAF, "volumedown" to 0xAE, "mute" to 0xAD, "playpause" to 0xB3, "nexttrack" to 0xB0, "prevtrack" to 0xB1,
        )
        val EXTENDED = setOf(0x2E, 0x2D, 0x25, 0x26, 0x27, 0x28, 0x24, 0x23, 0x21, 0x22, 0x5B, 0x2C)

        fun vk(key: String): Int? = NAMED[key]
            ?: key.singleOrNull()?.let { c -> if (c in 'a'..'z') c.uppercaseChar().code else if (c in '0'..'9') c.code else null }
            ?: key.removePrefix("f").toIntOrNull()?.takeIf { key.startsWith("f") && it in 1..12 }?.let { 0x6F + it }
    }
}

/** Other desktops (Linux, macOS): java.awt.Robot. Typing is limited to keys Robot can press. */
class RobotInjector : InputInjector {
    private val robot = Robot()
    override val unavailableReason: String? = null

    override fun move(dx: Int, dy: Int) {
        val p = MouseInfo.getPointerInfo()?.location ?: return
        robot.mouseMove(p.x + dx, p.y + dy)
    }

    override fun moveTo(displayId: String, x: Double, y: Double): Boolean {
        val d = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.firstOrNull { it.iDstring == displayId } ?: return false
        val b = d.defaultConfiguration.bounds
        robot.mouseMove(b.x + (x * (b.width - 1)).roundToInt(), b.y + (y * (b.height - 1)).roundToInt())
        return true
    }

    override fun button(button: MouseButton, down: Boolean) {
        val mask = when (button) {
            MouseButton.LEFT -> InputEvent.BUTTON1_DOWN_MASK
            MouseButton.RIGHT -> InputEvent.BUTTON3_DOWN_MASK
            MouseButton.MIDDLE -> InputEvent.BUTTON2_DOWN_MASK
        }
        if (down) robot.mousePress(mask) else robot.mouseRelease(mask)
    }

    override fun scroll(dy: Int, dx: Int) {
        if (dy != 0) robot.mouseWheel(-dy)
    }

    override fun text(text: String) {
        for (ch in text) {
            val code = if (ch == '\n') KeyEvent.VK_ENTER else KeyEvent.getExtendedKeyCodeForChar(ch.code)
            if (code == KeyEvent.VK_UNDEFINED) continue
            val shift = ch.isUpperCase()
            if (shift) robot.keyPress(KeyEvent.VK_SHIFT)
            robot.keyPress(code); robot.keyRelease(code)
            if (shift) robot.keyRelease(KeyEvent.VK_SHIFT)
        }
    }

    override fun keys(keys: List<String>) {
        val codes = keys.mapNotNull(::code)
        codes.forEach(robot::keyPress)
        codes.reversed().forEach(robot::keyRelease)
    }

    private fun code(k: String): Int? = when (k) {
        "ctrl" -> KeyEvent.VK_CONTROL; "alt" -> KeyEvent.VK_ALT; "shift" -> KeyEvent.VK_SHIFT; "win" -> KeyEvent.VK_WINDOWS
        "esc" -> KeyEvent.VK_ESCAPE; "tab" -> KeyEvent.VK_TAB; "enter" -> KeyEvent.VK_ENTER; "backspace" -> KeyEvent.VK_BACK_SPACE
        "delete" -> KeyEvent.VK_DELETE; "insert" -> KeyEvent.VK_INSERT; "space" -> KeyEvent.VK_SPACE
        "left" -> KeyEvent.VK_LEFT; "right" -> KeyEvent.VK_RIGHT; "up" -> KeyEvent.VK_UP; "down" -> KeyEvent.VK_DOWN
        "home" -> KeyEvent.VK_HOME; "end" -> KeyEvent.VK_END; "pageup" -> KeyEvent.VK_PAGE_UP; "pagedown" -> KeyEvent.VK_PAGE_DOWN
        "printscreen" -> KeyEvent.VK_PRINTSCREEN; "capslock" -> KeyEvent.VK_CAPS_LOCK
        else -> k.singleOrNull()?.let { KeyEvent.getExtendedKeyCodeForChar(it.code) }
            ?: k.removePrefix("f").toIntOrNull()?.takeIf { k.startsWith("f") && it in 1..12 }?.let { KeyEvent.VK_F1 + it - 1 }
    }
}

/** The desktop clipboard. AWT gives no change events, so it is polled twice a second. */
class AwtClipboard(private val log: (String) -> Unit) : ClipboardAccess {
    private val cb get() = Toolkit.getDefaultToolkit().systemClipboard
    @Volatile private var last: String? = null

    override fun read(): String? = runCatching {
        if (cb.isDataFlavorAvailable(DataFlavor.stringFlavor)) cb.getData(DataFlavor.stringFlavor) as? String else null
    }.getOrNull() // Another app may hold the clipboard for a moment; the next poll retries.

    override fun write(text: String) {
        last = text
        val sel = StringSelection(text)
        cb.setContents(sel, sel)
    }

    /** Calls [onChange] with new clipboard text (not text this class wrote itself). */
    fun watch(onChange: (String) -> Unit) {
        last = read()
        thread(name = "xo-clipboard-watch", isDaemon = true) {
            while (true) {
                Thread.sleep(500)
                val now = read() ?: continue
                if (now != last) {
                    last = now
                    runCatching { onChange(now) }.onFailure { log("Clipboard: $it") }
                }
            }
        }
    }
}
