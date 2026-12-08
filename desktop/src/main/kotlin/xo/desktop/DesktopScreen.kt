package xo.desktop

import com.sun.jna.Callback
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.win32.StdCallLibrary
import xo.core.screen.CaptureRequest
import xo.core.screen.CapturedFrame
import xo.core.screen.DisplayInfo
import xo.core.screen.PointerShape
import xo.core.screen.PointerState
import xo.core.screen.ScreenSource
import xo.core.screen.Tile
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Robot
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.awt.image.DirectColorModel
import java.awt.image.Raster
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.stream.IntStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.ImageWriter
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

fun createScreenSource(settings: DesktopSettings, log: (String) -> Unit): ScreenSource? = when {
    GraphicsEnvironment.isHeadless() -> null
    System.getProperty("os.name").startsWith("Windows") ->
        runCatching { WindowsScreen({ settings.gpuCapture }, log) }.onFailure { log("Screen sharing unavailable: $it") }.getOrNull()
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
    fun EnumDisplaySettingsW(device: WString, mode: Int, devMode: Pointer): Boolean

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
    fun PatBlt(hdc: Pointer, x: Int, y: Int, w: Int, h: Int, rop: Int): Boolean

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
internal data class WinMonitor(
    val id: String, val x: Int, val y: Int, val w: Int, val h: Int, val primary: Boolean,
    val adapter: String, val adapterId: String, val hz: Int,
)

internal object WinDisplays {
    private val PER_MONITOR_AWARE_V2: Pointer = Pointer(-4)
    @Volatile private var cached: Pair<Long, List<WinMonitor>>? = null

    /** Runs [block] with this thread seeing physical pixels, whatever the display scaling is. */
    fun <T> physical(block: () -> T): T {
        val old = runCatching { User32Ex.I.SetThreadDpiAwarenessContext(PER_MONITOR_AWARE_V2) }.getOrNull()
        try {
            return block()
        } finally {
            if (old != null) runCatching { User32Ex.I.SetThreadDpiAwarenessContext(old) }
        }
    }

    /** [monitors], re-read at most every second: the pointer is checked 125 times a second. */
    fun recent(): List<WinMonitor> {
        val c = cached
        if (c != null && System.currentTimeMillis() - c.first < 1_000) return c.second
        return monitors()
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
                    out += WinMonitor(id, mi.left, mi.top, mi.right - mi.left, mi.bottom - mi.top, mi.dwFlags and 1 != 0, adapter, adapterId, refreshRate(id))
                }
                return true
            }
        }, null)
        out.sortedWith(compareByDescending<WinMonitor> { it.primary }.thenBy { it.x }.thenBy { it.y })
            .also { cached = System.currentTimeMillis() to it }
    }

    /** The monitor's current refresh rate (DEVMODEW.dmDisplayFrequency). */
    private fun refreshRate(id: String): Int {
        val dm = Memory(220).apply { clear(); setShort(68, 220) }
        if (!User32Ex.I.EnumDisplaySettingsW(WString(id), -1, dm)) return 60
        return dm.getInt(184).takeIf { it in 24..500 } ?: 60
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
            DisplayInfo(m.id, name, m.w, m.h, m.primary, virtual, m.hz)
        }
    }
}

/**
 * Captures Windows monitors. The GPU path (DXGI Desktop Duplication) is used whenever it
 * works: Windows hands over each composed desktop image with the rectangles that changed, so
 * a capture costs a few milliseconds and happens the moment the screen changes. GDI is the
 * fallback (older drivers, rotated or HDR displays, or turned off in Settings). The pointer is
 * never baked into the picture: the viewer draws it from [pointer], so it moves at its own rate.
 * Protected content (DRM video) shows black, as Windows intends.
 */
class WindowsScreen(private val gpuAllowed: () -> Boolean = { true }, private val log: (String) -> Unit = {}) : ScreenSource {
    override val unavailableReason: String? = null
    private val u = User32Ex.I
    private val g = Gdi32Ex.I
    private val tiles = TileEncoder()

    private val dups = HashMap<String, DxgiDuplicator>()
    private val gpuFailed = HashSet<String>()
    @Volatile private var lastGpu = false
    /** Whether desktop duplication works on this computer at all (checked once, on the main display). */
    val gpuAvailable: Boolean by lazy {
        val main = WinDisplays.monitors().firstOrNull { it.primary } ?: return@lazy false
        runCatching { DxgiDuplicator.open(main.id).close(); true }
            .onFailure { log("[screen] GPU capture unavailable, using GDI: ${it.message}") }.getOrDefault(false)
    }

    override val method: String get() = if (lastGpu || (gpuAllowed() && gpuAvailable)) GPU_METHOD else GDI_METHOD
    override val maxFps: Int get() = if (gpuAllowed() && gpuAvailable) 120 else 30
    override val waitsForChanges: Boolean get() = lastGpu

    // GDI state
    private var memDc: Pointer? = null
    private var bitmap: Pointer? = null
    private var gdiImage: BufferedImage? = null
    private val bits = HashMap<Long, Memory>()

    // Scaled pictures per display (GPU path), and the last picture for sharpening.
    private val scaled = HashMap<String, BufferedImage>()
    private val last = HashMap<String, BufferedImage>()

    init {
        check(WinDisplays.monitors().isNotEmpty()) { "Windows reported no displays" }
    }

    override fun displays(): List<DisplayInfo> = WinDisplays.infos()

    @Synchronized
    override fun capture(request: CaptureRequest): CapturedFrame? {
        val m = WinDisplays.recent().firstOrNull { it.id == request.displayId }
            ?: WinDisplays.monitors().firstOrNull { it.id == request.displayId }
            ?: throw IOException("display ${request.displayId} was removed")
        if (gpuAllowed() && m.id !in gpuFailed) {
            try {
                return captureGpu(m, request).also { lastGpu = true }
            } catch (e: DxgiLost) {
                dups.remove(m.id)?.close()
                // Lost access is normal (resolution change, UAC prompt, full-screen app): retry next time.
                // Anything else means this display can't be duplicated: use GDI for it from now on.
                if (e.message?.contains("0x887A0026") != true) {
                    gpuFailed += m.id
                    log("[screen] GPU capture of ${m.id} unavailable, using GDI: ${e.message}")
                } else {
                    return null
                }
            }
        } else if (!gpuAllowed()) {
            dups.values.forEach { it.close() }
            dups.clear()
        }
        lastGpu = false
        return captureGdi(m, request)
    }

    private fun scaleFor(m: WinMonitor, r: CaptureRequest): Double {
        // The phone scales on its GPU for free, so the picture keeps its full size unless the
        // display is far bigger than the phone's screen, or the user / adaptation asks for less.
        val fit = min(1.0, min(r.maxW.toDouble() / m.w, r.maxH.toDouble() / m.h))
        return (if (fit >= MIN_SCALE) 1.0 else fit) * r.scale.coerceIn(0.1f, 1f)
    }

    private fun captureGpu(m: WinMonitor, r: CaptureRequest): CapturedFrame? {
        var d = dups[m.id]
        if (d != null && (d.width != m.w || d.height != m.h)) { d.close(); dups.remove(m.id); d = null }
        if (d == null) {
            d = WinDisplays.physical { DxgiDuplicator.open(m.id) }
            dups[m.id] = d
        }
        var changed = d.next(r.waitMs)
        // A new duplication delivers the whole desktop first; until then there is no picture to send.
        var tries = 0
        while (!d.ready && tries++ < 5) changed = d.next(100)
        if (!d.ready) return captureGdi(m, r)
        if (changed == null && !r.force) return null
        val copyMs = if (changed != null) d.lastCopyMs else 0.0 // The wait for a change is not capture time.
        val t0 = System.nanoTime()
        val scale = scaleFor(m, r)
        val tw = max(1, (m.w * scale).roundToInt())
        val th = max(1, (m.h * scale).roundToInt())
        val img: BufferedImage
        var dirty: List<IntArray>? = if (r.force) null else changed
        if (tw == m.w && th == m.h) {
            img = wrap(d.pixels, m.w, m.h)
        } else {
            var target = scaled[m.id]
            if (target == null || target.width != tw || target.height != th) {
                target = BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB)
                scaled[m.id] = target
                dirty = null
            }
            val sx = tw.toDouble() / m.w
            val sy = th.toDouble() / m.h
            val areas = dirty?.map { (x, y, w, h) ->
                val x0 = max(0, floor(x * sx).toInt() - 1)
                val y0 = max(0, floor(y * sy).toInt() - 1)
                intArrayOf(x0, y0, min(tw, ceil((x + w) * sx).toInt() + 1) - x0, min(th, ceil((y + h) * sy).toInt() + 1) - y0)
            } ?: listOf(intArrayOf(0, 0, tw, th))
            val dst = (target.raster.dataBuffer as DataBufferInt).data
            for (a in areas) Scaler.bilinear(d.pixels, m.w, m.h, dst, tw, th, a)
            img = target
            dirty = if (dirty == null) null else areas
        }
        last[m.id] = img
        val prepared = copyMs + (System.nanoTime() - t0) / 1e6
        val frame = tiles.changed(m.id, img, r.quality, r.force, dirty) ?: return null
        return CapturedFrame(frame.width, frame.height, frame.tiles, captureMs = prepared + frame.captureMs, encodeMs = frame.encodeMs)
    }

    private fun wrap(px: IntArray, w: Int, h: Int): BufferedImage {
        val masks = intArrayOf(0xFF0000, 0x00FF00, 0x0000FF)
        val raster = Raster.createPackedRaster(DataBufferInt(px, px.size), w, h, w, masks, null)
        return BufferedImage(DirectColorModel(24, masks[0], masks[1], masks[2]), raster, false, null)
    }

    private fun captureGdi(m: WinMonitor, r: CaptureRequest): CapturedFrame? = WinDisplays.physical {
        val t0 = System.nanoTime()
        val scale = scaleFor(m, r)
        val tw = max(1, (m.w * scale).roundToInt())
        val th = max(1, (m.h * scale).roundToInt())
        val screen = u.GetDC(null) ?: throw IOException("no screen device context")
        try {
            ensureGdiBuffers(screen, tw, th)
            val dc = memDc!!
            if (tw == m.w && th == m.h) {
                g.BitBlt(dc, 0, 0, tw, th, screen, m.x, m.y, SRCCOPY)
            } else {
                g.SetStretchBltMode(dc, HALFTONE)
                g.SetBrushOrgEx(dc, 0, 0, null)
                g.StretchBlt(dc, 0, 0, tw, th, screen, m.x, m.y, m.w, m.h, SRCCOPY)
            }
        } finally {
            u.ReleaseDC(null, screen)
        }
        val img = gdiImage!!
        val pixels = (img.raster.dataBuffer as DataBufferInt).data
        val mem = bits.getOrPut(tw.toLong() * th) { Memory(tw.toLong() * th * 4) }
        val header = BitmapInfoHeader().apply { biWidth = tw; biHeight = -th } // Negative: top-down rows.
        val dc = memDc!!
        val old = g.SelectObject(dc, STOCK_BITMAP) // GetDIBits wants the bitmap outside any device context.
        val lines = g.GetDIBits(dc, bitmap!!, 0, th, mem, header, 0)
        if (old != null) g.SelectObject(dc, old)
        if (lines != th) throw IOException("screen read failed ($lines of $th lines)")
        mem.read(0, pixels, 0, tw * th)
        last[m.id] = img
        val prepared = (System.nanoTime() - t0) / 1e6
        val frame = tiles.changed(m.id, img, r.quality, r.force, null) ?: return@physical null
        CapturedFrame(frame.width, frame.height, frame.tiles, captureMs = prepared + frame.captureMs, encodeMs = frame.encodeMs)
    }

    private fun ensureGdiBuffers(screen: Pointer, w: Int, h: Int) {
        val img = gdiImage
        if (img != null && img.width == w && img.height == h) return
        bitmap?.let { b -> memDc?.let { g.SelectObject(it, STOCK_BITMAP) }; g.DeleteObject(b) }
        memDc?.let { g.DeleteDC(it) }
        bits.clear()
        val dc = g.CreateCompatibleDC(screen) ?: throw IOException("CreateCompatibleDC failed")
        val bmp = g.CreateCompatibleBitmap(screen, w, h) ?: throw IOException("CreateCompatibleBitmap failed")
        g.SelectObject(dc, bmp)
        memDc = dc
        bitmap = bmp
        gdiImage = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    }

    @Synchronized
    override fun refine(displayId: String, quality: Float, maxTiles: Int): CapturedFrame? {
        val img = last[displayId] ?: return null
        return tiles.refine(displayId, img, quality, maxTiles)
    }

    @Synchronized
    override fun release(displayId: String) {
        dups.remove(displayId)?.close()
        scaled.remove(displayId)
        last.remove(displayId)
        tiles.forget(displayId)
    }

    // ------------------------------------------------------------------ pointer

    @Volatile private var pointerDisplayWidth = 1920

    override fun pointer(displayId: String): PointerState? = WinDisplays.physical {
        val m = WinDisplays.recent().firstOrNull { it.id == displayId } ?: return@physical null
        val ci = CursorInfo()
        if (!u.GetCursorInfo(ci)) return@physical null
        val inside = ci.x >= m.x && ci.y >= m.y && ci.x < m.x + m.w && ci.y < m.y + m.h
        pointerDisplayWidth = m.w
        PointerState(
            x = (ci.x - m.x + 0.5) / m.w, y = (ci.y - m.y + 0.5) / m.h,
            visible = inside && ci.flags and CURSOR_SHOWING != 0 && ci.hCursor != null,
            shape = ci.hCursor?.let { Pointer.nativeValue(it) } ?: 0L,
        )
    }

    private val shapeCache = HashMap<Long, PointerShape?>()

    @Synchronized
    override fun pointerShape(shape: Long): PointerShape? = shapeCache.getOrPut(shape) {
        runCatching { WinDisplays.physical { renderPointer(Pointer(shape)) } }.getOrNull()
    }

    /**
     * Draws the pointer on black and on white and derives its transparency from the difference,
     * which also handles pointers that invert what is under them (the text beam): those become
     * black with a thin white outline, visible on any background.
     */
    private fun renderPointer(cursor: Pointer): PointerShape? {
        val ii = IconInfo()
        if (!u.GetIconInfo(cursor, ii)) return null
        ii.hbmMask?.let { g.DeleteObject(it) }
        ii.hbmColor?.let { g.DeleteObject(it) }
        val s = SHAPE_CANVAS
        val screen = u.GetDC(null) ?: return null
        val dc = g.CreateCompatibleDC(screen)
        val bmp = g.CreateCompatibleBitmap(screen, s, s)
        u.ReleaseDC(null, screen)
        if (dc == null || bmp == null) return null
        try {
            fun draw(rop: Int): IntArray {
                val old = g.SelectObject(dc, bmp)
                g.PatBlt(dc, 0, 0, s, s, rop)
                u.DrawIconEx(dc, 0, 0, cursor, 0, 0, 0, null, DI_NORMAL)
                g.SelectObject(dc, old ?: STOCK_BITMAP)
                val mem = Memory(s * s * 4L)
                val header = BitmapInfoHeader().apply { biWidth = s; biHeight = -s }
                g.GetDIBits(dc, bmp, 0, s, mem, header, 0)
                return IntArray(s * s).also { mem.read(0, it, 0, it.size) }
            }
            val black = draw(BLACKNESS)
            val white = draw(WHITENESS)
            val out = IntArray(s * s)
            val inverting = BooleanArray(s * s)
            var maxX = -1
            var maxY = -1
            for (i in 0 until s * s) {
                val b = black[i]
                val w = white[i]
                val bg = (b shr 8) and 0xFF
                val wg = (w shr 8) and 0xFF
                if (wg < bg) { inverting[i] = true; out[i] = 0xFF000000.toInt() }
                else {
                    val a = (255 - (wg - bg)).coerceIn(0, 255)
                    if (a > 0) {
                        val r = (((b shr 16) and 0xFF) * 255 / a).coerceAtMost(255)
                        val gg = (bg * 255 / a).coerceAtMost(255)
                        val bb = ((b and 0xFF) * 255 / a).coerceAtMost(255)
                        out[i] = (a shl 24) or (r shl 16) or (gg shl 8) or bb
                    }
                }
                if (out[i] ushr 24 != 0) { maxX = max(maxX, i % s); maxY = max(maxY, i / s) }
            }
            for (y in 0 until s) for (x in 0 until s) {
                val i = y * s + x
                if (out[i] ushr 24 != 0) continue
                val near = (x > 0 && inverting[i - 1]) || (x < s - 1 && inverting[i + 1]) || (y > 0 && inverting[i - s]) || (y < s - 1 && inverting[i + s])
                if (near) { out[i] = 0xFFFFFFFF.toInt(); maxX = max(maxX, x); maxY = max(maxY, y) }
            }
            if (maxX < 0) return null
            val w = min(s, maxX + 2)
            val h = min(s, maxY + 2)
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until h) img.setRGB(0, y, w, 1, out, y * s, s)
            val png = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
            return PointerShape(png, w, h, ii.xHotspot, ii.yHotspot, pointerDisplayWidth)
        } finally {
            g.DeleteObject(bmp)
            g.DeleteDC(dc)
        }
    }

    companion object {
        const val GPU_METHOD = "GPU · DXGI desktop duplication"
        const val GDI_METHOD = "GDI · software"
        private const val SRCCOPY = 0x00CC0020
        private const val BLACKNESS = 0x00000042
        private const val WHITENESS = 0x00FF0062
        private const val MIN_SCALE = 0.7
        private const val HALFTONE = 4
        private const val CURSOR_SHOWING = 1
        private const val DI_NORMAL = 3
        private const val SHAPE_CANVAS = 256
        // A 1x1 bitmap to park in a DC while its own bitmap is read (a null select is invalid).
        val STOCK_BITMAP: Pointer by lazy {
            val screen = User32Ex.I.GetDC(null)!!
            try { Gdi32Ex.I.CreateCompatibleBitmap(screen, 1, 1)!! } finally { User32Ex.I.ReleaseDC(null, screen) }
        }
    }
}

/** Downscaling of only the parts of a picture that changed. */
internal object Scaler {
    /** Bilinear resample of [area] (x, y, w, h in the target) from [src] into [dst], rows in parallel. */
    fun bilinear(src: IntArray, sw: Int, sh: Int, dst: IntArray, dw: Int, dh: Int, area: IntArray) {
        val (ax, ay, aw, ah) = area
        val fx = sw.toDouble() / dw
        val fy = sh.toDouble() / dh
        IntStream.range(ay, ay + ah).parallel().forEach { ty ->
            val syf = ((ty + 0.5) * fy - 0.5).coerceIn(0.0, sh - 1.0)
            val y0 = syf.toInt()
            val y1 = min(sh - 1, y0 + 1)
            val wy = ((syf - y0) * 256).toInt()
            val r0 = y0 * sw
            val r1 = y1 * sw
            val out = ty * dw
            for (tx in ax until ax + aw) {
                val sxf = ((tx + 0.5) * fx - 0.5).coerceIn(0.0, sw - 1.0)
                val x0 = sxf.toInt()
                val x1 = min(sw - 1, x0 + 1)
                val wx = ((sxf - x0) * 256).toInt()
                dst[out + tx] = mix(mix(src[r0 + x0], src[r0 + x1], wx), mix(src[r1 + x0], src[r1 + x1], wx), wy)
            }
        }
    }

    private fun mix(a: Int, b: Int, w: Int): Int {
        val iw = 256 - w
        val r = (((a shr 16) and 0xFF) * iw + ((b shr 16) and 0xFF) * w) shr 8
        val g = (((a shr 8) and 0xFF) * iw + ((b shr 8) and 0xFF) * w) shr 8
        val bl = ((a and 0xFF) * iw + (b and 0xFF) * w) shr 8
        return (r shl 16) or (g shl 8) or bl
    }
}

/** Other desktops: java.awt.Robot (slower; the pointer position comes from AWT). */
class RobotScreen : ScreenSource {
    override val unavailableReason: String? = null
    private val robot = Robot()
    private val tiles = TileEncoder()

    private fun devices() = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.toList()

    override fun displays(): List<DisplayInfo> {
        val primary = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
        return devices().mapIndexed { i, d ->
            val b = d.defaultConfiguration.bounds
            val hz = d.displayMode.refreshRate.takeIf { it > 0 } ?: 60
            DisplayInfo(d.iDstring, if (d == primary) "Main display" else "Display ${i + 1}", b.width, b.height, d == primary, false, hz)
        }
    }

    @Synchronized
    override fun capture(request: CaptureRequest): CapturedFrame? {
        val t0 = System.nanoTime()
        val d = devices().firstOrNull { it.iDstring == request.displayId } ?: throw IOException("display ${request.displayId} was removed")
        val b: Rectangle = d.defaultConfiguration.bounds
        val shot = robot.createScreenCapture(b)
        val scale = min(1.0, min(request.maxW.toDouble() / shot.width, request.maxH.toDouble() / shot.height)) * request.scale
        val tw = max(1, (shot.width * scale).roundToInt())
        val th = max(1, (shot.height * scale).roundToInt())
        val img = BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB)
        val g2 = img.createGraphics()
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g2.drawImage(shot, 0, 0, tw, th, null)
        g2.dispose()
        val prepared = (System.nanoTime() - t0) / 1e6
        val f = tiles.changed(request.displayId, img, request.quality, request.force, null) ?: return null
        return CapturedFrame(f.width, f.height, f.tiles, captureMs = prepared + f.captureMs, encodeMs = f.encodeMs)
    }

    override fun pointer(displayId: String): PointerState? {
        val d = devices().firstOrNull { it.iDstring == displayId } ?: return null
        val b = d.defaultConfiguration.bounds
        val p = java.awt.MouseInfo.getPointerInfo()?.location ?: return null
        return PointerState((p.x - b.x + 0.5) / b.width, (p.y - b.y + 0.5) / b.height, b.contains(p), 0L)
    }
}

/**
 * Splits a picture into [TILE] px tiles, finds the ones that changed since the previous picture
 * of the same display, and JPEG-encodes those in parallel. Tiles are multiples of 16 px, so the
 * seams line up with JPEG's own blocks and don't show. Remembers the quality each tile was last
 * sent at, so tiles sent blurry during movement can be sharpened once the picture is still.
 */
internal class TileEncoder {
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(
        (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 8),
    ) { r -> Thread(r, "xo-jpeg").apply { isDaemon = true } }
    private val encoders = ThreadLocal.withInitial { Jpeg() }

    private class State(val key: String, val cols: Int, val rows: Int) {
        val hashes = IntArray(cols * rows)
        val sentQ = FloatArray(cols * rows)
    }

    private val states = HashMap<String, State>()

    /**
     * The changed tiles of [img] (all of them when [force]). With [dirty] rectangles, only tiles
     * touching them are examined: the rest are known to be unchanged.
     */
    fun changed(displayId: String, img: BufferedImage, quality: Float, force: Boolean, dirty: List<IntArray>?): CapturedFrame? {
        val t0 = System.nanoTime()
        val w = img.width
        val h = img.height
        val cols = (w + TILE - 1) / TILE
        val rows = (h + TILE - 1) / TILE
        val key = "${w}x$h"
        var st = states[displayId]
        val full = force || st == null || st.key != key
        if (st == null || st.key != key) { st = State(key, cols, rows); states[displayId] = st }
        val candidates = BooleanArray(cols * rows) { full || dirty == null }
        if (!full && dirty != null) for ((x, y, dw, dh) in dirty) {
            for (r in y / TILE..min(rows - 1, (y + dh - 1) / TILE)) for (c in x / TILE..min(cols - 1, (x + dw - 1) / TILE)) candidates[r * cols + c] = true
        }
        val px = (img.raster.dataBuffer as DataBufferInt).data
        val check = (0 until cols * rows).filter { candidates[it] }
        val hashes = IntArray(cols * rows)
        // Hashing is a pass over every candidate pixel: spread the tiles over the cores when there are many.
        val hashTile = { i: Int ->
            val x = (i % cols) * TILE
            val y = (i / cols) * TILE
            val tw = min(TILE, w - x)
            val th = min(TILE, h - y)
            var hash = 1
            for (yy in y until y + th) {
                val row = yy * w
                for (xx in x until x + tw) hash = 31 * hash + (px[row + xx] and 0xFFFFFF)
            }
            hashes[i] = hash
        }
        if (check.size >= 8) check.parallelStream().forEach { hashTile(it) } else check.forEach(hashTile)
        val todo = ArrayList<IntArray>()
        for (i in check) {
            val x = (i % cols) * TILE
            val y = (i / cols) * TILE
            if (full || st.hashes[i] != hashes[i]) todo += intArrayOf(x, y, min(TILE, w - x), min(TILE, h - y), i)
            st.hashes[i] = hashes[i]
        }
        val hashed = (System.nanoTime() - t0) / 1e6
        if (todo.isEmpty()) return null
        val t1 = System.nanoTime()
        val tiles = encode(img, todo, quality)
        for (t in todo) st.sentQ[t[4]] = quality
        return CapturedFrame(w, h, tiles, captureMs = hashed, encodeMs = (System.nanoTime() - t1) / 1e6)
    }

    /** Up to [maxTiles] tiles last sent below [quality], re-encoded at it; null when all are sharp. */
    fun refine(displayId: String, img: BufferedImage, quality: Float, maxTiles: Int): CapturedFrame? {
        val st = states[displayId] ?: return null
        if (st.key != "${img.width}x${img.height}") return null
        val todo = ArrayList<IntArray>()
        for (i in st.sentQ.indices) {
            if (st.sentQ[i] >= quality - 0.04f) continue
            val x = (i % st.cols) * TILE
            val y = (i / st.cols) * TILE
            todo += intArrayOf(x, y, min(TILE, img.width - x), min(TILE, img.height - y), i)
            if (todo.size >= maxTiles) break
        }
        if (todo.isEmpty()) return null
        val t1 = System.nanoTime()
        val tiles = encode(img, todo, quality)
        for (t in todo) st.sentQ[t[4]] = quality
        return CapturedFrame(img.width, img.height, tiles, encodeMs = (System.nanoTime() - t1) / 1e6)
    }

    fun forget(displayId: String) {
        states.remove(displayId)
    }

    private fun encode(img: BufferedImage, todo: List<IntArray>, quality: Float): List<Tile> =
        todo.map { (x, y, tw, th) -> pool.submit<Tile> { Tile(x, y, tw, th, encoders.get().encode(img.getSubimage(x, y, tw, th), quality)) } }
            .map { it.get() }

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
