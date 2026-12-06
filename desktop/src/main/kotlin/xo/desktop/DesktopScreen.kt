package xo.desktop

import com.sun.jna.Callback
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.ScreenSource
import xo.core.screen.Tile
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import java.io.IOException
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.ImageWriter
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun createScreenSource(log: (String) -> Unit): ScreenSource? = when {
    GraphicsEnvironment.isHeadless() -> null
    System.getProperty("os.name").startsWith("Windows") -> runCatching { WindowsScreen() }.onFailure { log("Screen sharing unavailable: $it") }.getOrNull()
    else -> runCatching { RobotScreen() }.onFailure { log("Screen sharing unavailable: $it") }.getOrNull()
}

// ---------------------------------------------------------------------------------------- Win32

@Suppress("FunctionName", "unused")
internal interface User32Ex : StdCallLibrary {
    fun GetDC(hwnd: Pointer?): Pointer?
    fun ReleaseDC(hwnd: Pointer?, hdc: Pointer): Int
    fun SetThreadDpiAwarenessContext(ctx: Pointer?): Pointer?
    fun GetCursorInfo(info: CursorInfo): Boolean
    fun GetIconInfo(icon: Pointer, info: IconInfo): Boolean
    fun DrawIconEx(hdc: Pointer, x: Int, y: Int, icon: Pointer, cx: Int, cy: Int, step: Int, brush: Pointer?, flags: Int): Boolean
    fun GetSystemMetrics(index: Int): Int
    fun SetPhysicalCursorPos(x: Int, y: Int): Boolean
    fun EnumDisplayMonitors(hdc: Pointer?, clip: Pointer?, proc: MonitorEnumProc, data: Pointer?): Boolean
    fun GetMonitorInfoW(monitor: Pointer, info: MonitorInfoEx): Boolean
    fun EnumDisplayDevicesW(device: WString?, index: Int, dd: DisplayDevice, flags: Int): Boolean

    interface MonitorEnumProc : Callback {
        fun callback(monitor: Pointer, hdc: Pointer?, rect: Pointer?, data: Pointer?): Boolean
    }

    companion object {
        val I: User32Ex = Native.load("user32", User32Ex::class.java)
    }
}

@Suppress("FunctionName", "unused")
internal interface Gdi32Ex : StdCallLibrary {
    fun CreateCompatibleDC(hdc: Pointer?): Pointer?
    fun CreateCompatibleBitmap(hdc: Pointer, w: Int, h: Int): Pointer?
    fun SelectObject(hdc: Pointer, obj: Pointer): Pointer?
    fun DeleteObject(obj: Pointer): Boolean
    fun DeleteDC(hdc: Pointer): Boolean
    fun BitBlt(dst: Pointer, x: Int, y: Int, w: Int, h: Int, src: Pointer, sx: Int, sy: Int, rop: Int): Boolean
    fun StretchBlt(dst: Pointer, x: Int, y: Int, w: Int, h: Int, src: Pointer, sx: Int, sy: Int, sw: Int, sh: Int, rop: Int): Boolean
    fun SetStretchBltMode(hdc: Pointer, mode: Int): Int
    fun SetBrushOrgEx(hdc: Pointer, x: Int, y: Int, old: Pointer?): Boolean
    fun GetDIBits(hdc: Pointer, bmp: Pointer, start: Int, lines: Int, bits: Pointer, info: BitmapInfoHeader, usage: Int): Int

    companion object {
        val I: Gdi32Ex = Native.load("gdi32", Gdi32Ex::class.java)
    }
}

@Structure.FieldOrder("cbSize", "flags", "hCursor", "x", "y")
internal class CursorInfo : Structure() {
    @JvmField var cbSize = 0
    @JvmField var flags = 0
    @JvmField var hCursor: Pointer? = null
    @JvmField var x = 0
    @JvmField var y = 0
    init { cbSize = size() }
}

@Structure.FieldOrder("fIcon", "xHotspot", "yHotspot", "hbmMask", "hbmColor")
internal class IconInfo : Structure() {
    @JvmField var fIcon = 0
    @JvmField var xHotspot = 0
    @JvmField var yHotspot = 0
    @JvmField var hbmMask: Pointer? = null
    @JvmField var hbmColor: Pointer? = null
}

@Structure.FieldOrder("cbSize", "left", "top", "right", "bottom", "wLeft", "wTop", "wRight", "wBottom", "dwFlags", "szDevice")
internal class MonitorInfoEx : Structure() {
    @JvmField var cbSize = 0
    @JvmField var left = 0
    @JvmField var top = 0
    @JvmField var right = 0
    @JvmField var bottom = 0
    @JvmField var wLeft = 0
    @JvmField var wTop = 0
    @JvmField var wRight = 0
    @JvmField var wBottom = 0
    @JvmField var dwFlags = 0
    @JvmField var szDevice = CharArray(32)
    init { cbSize = size() }
}

@Structure.FieldOrder("cb", "DeviceName", "DeviceString", "StateFlags", "DeviceID", "DeviceKey")
internal class DisplayDevice : Structure() {
    @JvmField var cb = 0
    @JvmField var DeviceName = CharArray(32)
    @JvmField var DeviceString = CharArray(128)
    @JvmField var StateFlags = 0
    @JvmField var DeviceID = CharArray(128)
    @JvmField var DeviceKey = CharArray(128)
    init { cb = size() }
}

@Structure.FieldOrder("biSize", "biWidth", "biHeight", "biPlanes", "biBitCount", "biCompression", "biSizeImage", "biXPelsPerMeter", "biYPelsPerMeter", "biClrUsed", "biClrImportant", "colors")
internal class BitmapInfoHeader : Structure() {
    @JvmField var biSize = 40
    @JvmField var biWidth = 0
    @JvmField var biHeight = 0
    @JvmField var biPlanes: Short = 1
    @JvmField var biBitCount: Short = 32
    @JvmField var biCompression = 0
    @JvmField var biSizeImage = 0
    @JvmField var biXPelsPerMeter = 0
    @JvmField var biYPelsPerMeter = 0
    @JvmField var biClrUsed = 0
    @JvmField var biClrImportant = 0
    @JvmField var colors = IntArray(4) // Room for a palette GetDIBits might write; unused at 32 bits.
}

/** A monitor in physical pixels, as Windows reports it to a per-monitor-DPI-aware thread. */
internal data class WinMonitor(val id: String, val x: Int, val y: Int, val w: Int, val h: Int, val primary: Boolean, val adapter: String, val adapterId: String)

internal object WinDisplays {
    private val PER_MONITOR_AWARE_V2: Pointer = Pointer(-4)

    /** Runs [block] with this thread seeing physical pixels, whatever the display scaling is. */
    fun <T> physical(block: () -> T): T {
        val old = runCatching { User32Ex.I.SetThreadDpiAwarenessContext(PER_MONITOR_AWARE_V2) }.getOrNull()
        try {
            return block()
        } finally {
            if (old != null) runCatching { User32Ex.I.SetThreadDpiAwarenessContext(old) }
        }
    }

    fun monitors(): List<WinMonitor> = physical {
        val adapters = buildMap {
            val dd = DisplayDevice()
            var i = 0
            while (User32Ex.I.EnumDisplayDevicesW(null, i++, dd, 0)) {
                put(Native.toString(dd.DeviceName), Native.toString(dd.DeviceString) to Native.toString(dd.DeviceID))
                dd.cb = dd.size()
            }
        }
        val out = mutableListOf<WinMonitor>()
        User32Ex.I.EnumDisplayMonitors(null, null, object : User32Ex.MonitorEnumProc {
            override fun callback(monitor: Pointer, hdc: Pointer?, rect: Pointer?, data: Pointer?): Boolean {
                val mi = MonitorInfoEx()
                if (User32Ex.I.GetMonitorInfoW(monitor, mi)) {
                    val id = Native.toString(mi.szDevice)
                    val (adapter, adapterId) = adapters[id] ?: ("" to "")
                    out += WinMonitor(id, mi.left, mi.top, mi.right - mi.left, mi.bottom - mi.top, mi.dwFlags and 1 != 0, adapter, adapterId)
                }
                return true
            }
        }, null)
        out.sortedWith(compareByDescending<WinMonitor> { it.primary }.thenBy { it.x }.thenBy { it.y })
    }

    /** Virtual monitors come from indirect display drivers (root-enumerated, "virtual" / "IddCx" in the name). */
    fun isVirtual(m: WinMonitor): Boolean {
        val s = (m.adapter + " " + m.adapterId).lowercase()
        return "virtual" in s || "idd" in s || m.adapterId.startsWith("ROOT\\", ignoreCase = true)
    }

    fun infos(): List<DisplayInfo> {
        var n = 0
        return monitors().map { m ->
            n++
            val virtual = isVirtual(m)
            val name = when {
                virtual -> "Extended display"
                m.primary -> "Main display"
                else -> "Display $n"
            }
            DisplayInfo(m.id, name, m.w, m.h, m.primary, virtual)
        }
    }
}

/**
 * Captures Windows monitors with GDI: StretchBlt straight from the screen into a picture the
 * size the viewer needs, the mouse pointer drawn on top, then JPEG. Works on any GPU and
 * Windows 10/11; protected content (DRM video) shows black, as Windows intends.
 */
class WindowsScreen : ScreenSource {
    override val unavailableReason: String? = null
    private val u = User32Ex.I
    private val g = Gdi32Ex.I

    private var memDc: Pointer? = null
    private var bitmap: Pointer? = null
    private var image: BufferedImage? = null
    private val bits = HashMap<Long, Memory>()
    private val hotspots = HashMap<Long, Pair<Int, Int>>()
    private val tiles = TileEncoder()

    init {
        check(WinDisplays.monitors().isNotEmpty()) { "Windows reported no displays" }
    }

    override fun displays(): List<DisplayInfo> = WinDisplays.infos()

    @Synchronized
    override fun capture(displayId: String, maxW: Int, maxH: Int, quality: Float, force: Boolean): CapturedFrame? = WinDisplays.physical {
        val m = WinDisplays.monitors().firstOrNull { it.id == displayId } ?: throw IOException("display $displayId was removed")
        // Scaling in GDI costs more than the copy itself, and the phone scales on its GPU for free,
        // so the picture keeps its full size unless the display is far bigger than the viewer.
        val fit = min(1.0, min(maxW.toDouble() / m.w, maxH.toDouble() / m.h))
        val scale = if (fit >= MIN_SCALE) 1.0 else fit
        val tw = max(1, (m.w * scale).roundToInt())
        val th = max(1, (m.h * scale).roundToInt())
        val screen = u.GetDC(null) ?: throw IOException("no screen device context")
        try {
            ensureBuffers(screen, tw, th)
            val dc = memDc!!
            if (tw == m.w && th == m.h) {
                g.BitBlt(dc, 0, 0, tw, th, screen, m.x, m.y, SRCCOPY)
            } else {
                g.SetStretchBltMode(dc, HALFTONE)
                g.SetBrushOrgEx(dc, 0, 0, null)
                g.StretchBlt(dc, 0, 0, tw, th, screen, m.x, m.y, m.w, m.h, SRCCOPY)
            }
            drawCursor(dc, m, scale)
        } finally {
            u.ReleaseDC(null, screen)
        }
        val img = image!!
        val pixels = (img.raster.dataBuffer as DataBufferInt).data
        val mem = bits.getOrPut(tw.toLong() * th) { Memory(tw.toLong() * th * 4) }
        val header = BitmapInfoHeader().apply { biWidth = tw; biHeight = -th } // Negative: top-down rows.
        // GetDIBits wants the bitmap outside any device context.
        val dc = memDc!!
        val old = g.SelectObject(dc, STOCK_BITMAP)
        val lines = g.GetDIBits(dc, bitmap!!, 0, th, mem, header, 0)
        if (old != null) g.SelectObject(dc, old)
        if (lines != th) throw IOException("screen read failed ($lines of $th lines)")
        mem.read(0, pixels, 0, tw * th)
        tiles.changed(displayId, img, quality, force)
    }

    private fun ensureBuffers(screen: Pointer, w: Int, h: Int) {
        val img = image
        if (img != null && img.width == w && img.height == h) return
        bitmap?.let { b -> memDc?.let { g.SelectObject(it, STOCK_BITMAP) }; g.DeleteObject(b) }
        memDc?.let { g.DeleteDC(it) }
        bits.clear()
        val dc = g.CreateCompatibleDC(screen) ?: throw IOException("CreateCompatibleDC failed")
        val bmp = g.CreateCompatibleBitmap(screen, w, h) ?: throw IOException("CreateCompatibleBitmap failed")
        g.SelectObject(dc, bmp)
        memDc = dc
        bitmap = bmp
        image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    }

    private fun drawCursor(dc: Pointer, m: WinMonitor, scale: Double) {
        val ci = CursorInfo()
        if (!u.GetCursorInfo(ci) || ci.flags and CURSOR_SHOWING == 0) return
        val cursor = ci.hCursor ?: return
        val key = Pointer.nativeValue(cursor)
        val (hx, hy) = hotspots.getOrPut(key) {
            val ii = IconInfo()
            if (u.GetIconInfo(cursor, ii)) {
                ii.hbmMask?.let { g.DeleteObject(it) }
                ii.hbmColor?.let { g.DeleteObject(it) }
                ii.xHotspot to ii.yHotspot
            } else 0 to 0
        }
        if (ci.x < m.x || ci.y < m.y || ci.x >= m.x + m.w || ci.y >= m.y + m.h) return
        val size = u.GetSystemMetrics(SM_CXCURSOR)
        val s = max(12, (size * scale).roundToInt())
        u.DrawIconEx(
            dc, ((ci.x - m.x - hx) * scale).roundToInt(), ((ci.y - m.y - hy) * scale).roundToInt(),
            cursor, s, s, 0, null, DI_NORMAL,
        )
    }

    private companion object {
        const val SRCCOPY = 0x00CC0020
        const val MIN_SCALE = 0.7
        const val HALFTONE = 4
        const val CURSOR_SHOWING = 1
        const val DI_NORMAL = 3
        const val SM_CXCURSOR = 13
        // A 1x1 stock bitmap to park in the DC (GetStockObject is unnecessary: a null select is invalid,
        // so a tiny bitmap of our own is used instead).
        val STOCK_BITMAP: Pointer by lazy {
            val screen = User32Ex.I.GetDC(null)!!
            try { Gdi32Ex.I.CreateCompatibleBitmap(screen, 1, 1)!! } finally { User32Ex.I.ReleaseDC(null, screen) }
        }
    }
}

/** Other desktops: java.awt.Robot (slower, no pointer drawn by the OS, so it is drawn here). */
class RobotScreen : ScreenSource {
    override val unavailableReason: String? = null
    private val robot = Robot()
    private val tiles = TileEncoder()

    private fun devices() = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.toList()

    override fun displays(): List<DisplayInfo> {
        val primary = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
        return devices().mapIndexed { i, d ->
            val b = d.defaultConfiguration.bounds
            DisplayInfo(d.iDstring, if (d == primary) "Main display" else "Display ${i + 1}", b.width, b.height, d == primary, false)
        }
    }

    @Synchronized
    override fun capture(displayId: String, maxW: Int, maxH: Int, quality: Float, force: Boolean): CapturedFrame? {
        val d = devices().firstOrNull { it.iDstring == displayId } ?: throw IOException("display $displayId was removed")
        val b: Rectangle = d.defaultConfiguration.bounds
        val shot = robot.createScreenCapture(b)
        val scale = min(1.0, min(maxW.toDouble() / shot.width, maxH.toDouble() / shot.height))
        val tw = max(1, (shot.width * scale).roundToInt())
        val th = max(1, (shot.height * scale).roundToInt())
        val img = BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB)
        val g2 = img.createGraphics()
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g2.drawImage(shot, 0, 0, tw, th, null)
        java.awt.MouseInfo.getPointerInfo()?.location?.let { p ->
            if (b.contains(p)) {
                val x = ((p.x - b.x) * tw / b.width)
                val y = ((p.y - b.y) * th / b.height)
                g2.color = java.awt.Color.WHITE
                g2.fillPolygon(intArrayOf(x, x, x + 10), intArrayOf(y, y + 16, y + 11), 3)
                g2.color = java.awt.Color.BLACK
                g2.drawPolygon(intArrayOf(x, x, x + 10), intArrayOf(y, y + 16, y + 11), 3)
            }
        }
        g2.dispose()
        return tiles.changed(displayId, img, quality, force)
    }
}

/**
 * Splits a picture into [TILE] px tiles, finds the ones that changed since the previous picture
 * of the same display, and JPEG-encodes those in parallel. Tiles are multiples of 16 px, so the
 * seams line up with JPEG's own blocks and don't show.
 */
internal class TileEncoder {
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(
        (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 8),
    ) { r -> Thread(r, "xo-jpeg").apply { isDaemon = true } }
    private val encoders = ThreadLocal.withInitial { Jpeg() }
    private var key: String? = null
    private var hashes = IntArray(0)

    fun changed(displayId: String, img: BufferedImage, quality: Float, force: Boolean): CapturedFrame? {
        val w = img.width
        val h = img.height
        val cols = (w + TILE - 1) / TILE
        val rows = (h + TILE - 1) / TILE
        val k = "$displayId@${w}x$h"
        val full = force || k != key
        if (k != key) { key = k; hashes = IntArray(cols * rows) }
        val px = (img.raster.dataBuffer as DataBufferInt).data
        val dirty = mutableListOf<IntArray>()
        for (r in 0 until rows) for (c in 0 until cols) {
            val x = c * TILE
            val y = r * TILE
            val tw = min(TILE, w - x)
            val th = min(TILE, h - y)
            var hash = 1
            for (yy in y until y + th) {
                val row = yy * w
                for (xx in x until x + tw) hash = 31 * hash + px[row + xx]
            }
            val i = r * cols + c
            if (full || hashes[i] != hash) dirty += intArrayOf(x, y, tw, th)
            hashes[i] = hash
        }
        if (dirty.isEmpty()) return null
        val tiles = dirty.map { (x, y, tw, th) ->
            pool.submit<Tile> { Tile(x, y, tw, th, encoders.get().encode(img.getSubimage(x, y, tw, th), quality)) }
        }.map { it.get() }
        return CapturedFrame(w, h, tiles)
    }

    companion object {
        const val TILE = 256
    }
}

/** Reusable JPEG encoder (one per thread). */
private class Jpeg {
    private val writer: ImageWriter = ImageIO.getImageWritersByFormatName("jpeg").next()
    private val out = ByteArrayOutputStream(256 * 1024)

    fun encode(img: BufferedImage, quality: Float): ByteArray {
        out.reset()
        MemoryCacheImageOutputStream(out).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = quality
            }
            writer.write(null, IIOImage(img, null, null), p)
        }
        return out.toByteArray()
    }
}
