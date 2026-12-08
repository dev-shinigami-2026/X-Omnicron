package xo.desktop

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.io.IOException

/** Minimal COM calling through vtables (no COM library needed: every call is index + arguments). */
internal object Com {
    fun call(obj: Pointer, index: Int, vararg args: Any?): Int {
        val vtable = obj.getPointer(0)
        val fn = Function.getFunction(vtable.getPointer(index.toLong() * Native.POINTER_SIZE))
        return fn.invokeInt(arrayOf<Any?>(obj, *args))
    }

    fun release(obj: Pointer?) {
        if (obj != null) runCatching { call(obj, 2) }
    }

    fun query(obj: Pointer, iid: Memory): Pointer? {
        val out = Memory(Native.POINTER_SIZE.toLong()).apply { setPointer(0, null) }
        return if (call(obj, 0, iid, out) == 0) out.getPointer(0) else null
    }

    /** A GUID in memory, from its usual text form. */
    fun guid(s: String): Memory {
        val p = s.split("-")
        val m = Memory(16)
        m.setInt(0, p[0].toLong(16).toInt())
        m.setShort(4, p[1].toInt(16).toShort())
        m.setShort(6, p[2].toInt(16).toShort())
        val rest = p[3] + p[4]
        for (i in 0 until 8) m.setByte(8L + i, rest.substring(i * 2, i * 2 + 2).toInt(16).toByte())
        return m
    }

    fun hex(hr: Int) = "0x%08X".format(hr)
}

@Suppress("FunctionName")
internal interface DxgiLib : StdCallLibrary {
    fun CreateDXGIFactory1(riid: Pointer, factory: Pointer): Int

    companion object {
        val I: DxgiLib by lazy { Native.load("dxgi", DxgiLib::class.java) }
    }
}

@Suppress("FunctionName")
internal interface D3d11Lib : StdCallLibrary {
    fun D3D11CreateDevice(
        adapter: Pointer?, driverType: Int, software: Pointer?, flags: Int, levels: Pointer?, levelCount: Int,
        sdkVersion: Int, device: Pointer, level: Pointer?, context: Pointer,
    ): Int

    companion object {
        val I: D3d11Lib by lazy { Native.load("d3d11", D3d11Lib::class.java) }
    }
}

/** The duplication can't be used (any more): reopen it, or fall back to GDI. */
internal class DxgiLost(message: String) : IOException(message)

/**
 * Desktop Duplication of one monitor: Windows hands over each new desktop image on the GPU,
 * with the rectangles that changed, as soon as it is composed. Only those rectangles are read
 * back into [pixels], so a blinking caret costs a few kilobytes, not a whole screen.
 * Not thread-safe: use from one thread.
 */
internal class DxgiDuplicator private constructor(
    val monitorId: String,
    private val device: Pointer,
    private val context: Pointer,
    private val output: Pointer,
    private val dupl: Pointer,
    val width: Int,
    val height: Int,
) : AutoCloseable {
    /** The whole desktop image of the monitor, 0xAARRGGBB rows (alpha ignored). */
    val pixels = IntArray(width * height)
    /** Time spent copying the last update off the GPU. */
    var lastCopyMs = 0.0
        private set

    private var staging: Pointer? = null
    private val info = Memory(48)
    private val resource = Memory(Native.POINTER_SIZE.toLong())
    private val required = Memory(4)
    private val rects = Memory(RECT_BUFFER.toLong())
    private val mapped = Memory(16)
    private val box = Memory(24) // D3D11_BOX: left, top, front, right, bottom, back
    private var first = true
    private var closed = false
    /** [pixels] holds a complete desktop image. */
    val ready get() = !first

    /**
     * Waits up to [timeoutMs] for the desktop to change. Returns the changed rectangles
     * (x, y, w, h), already copied into [pixels], or null if nothing on screen changed
     * (the pointer moving alone is not a change: it is sent separately).
     */
    fun next(timeoutMs: Int): List<IntArray>? {
        check(!closed)
        val hr = Com.call(dupl, 8, timeoutMs, info, resource) // AcquireNextFrame
        if (hr == WAIT_TIMEOUT) return null
        if (hr != 0) throw DxgiLost("AcquireNextFrame failed ${Com.hex(hr)}")
        val res = resource.getPointer(0)
        try {
            // LastPresentTime 0: only the pointer changed, and the desktop texture may still be blank.
            // That holds for the very first frame too, so the first image is taken from a presented frame only.
            val presented = info.getLong(0) != 0L
            if (!presented) return null
            val changed = if (first) listOf(intArrayOf(0, 0, width, height)) else changedRects()
            if (changed.isEmpty()) return null
            val t0 = System.nanoTime()
            val tex = Com.query(res, IID_TEXTURE2D) ?: throw DxgiLost("the desktop image is not a texture")
            try {
                val fresh = staging == null
                val stage = ensureStaging(tex)
                // The staging texture keeps the previous picture, so only what changed has to come
                // off the GPU: a moving window costs its own area, not the whole monitor.
                val area = changed.sumOf { it[2].toLong() * it[3] }
                if (fresh || first || changed.size > MAX_REGION_COPIES || area * 2 > width.toLong() * height) {
                    Com.call(context, CTX_COPY_RESOURCE, stage, tex)
                } else {
                    for ((x, y, w, h) in changed) {
                        box.setInt(0, x); box.setInt(4, y); box.setInt(8, 0)
                        box.setInt(12, x + w); box.setInt(16, y + h); box.setInt(20, 1)
                        Com.call(context, CTX_COPY_SUBRESOURCE_REGION, stage, 0, x, y, 0, tex, 0, box)
                    }
                }
            } finally {
                Com.release(tex)
            }
            val stage = staging!!
            val mr = Com.call(context, CTX_MAP, stage, 0, D3D11_MAP_READ, 0, mapped)
            if (mr != 0) throw DxgiLost("Map failed ${Com.hex(mr)}")
            try {
                val data = mapped.getPointer(0)
                val pitch = mapped.getInt(Native.POINTER_SIZE.toLong()).toLong()
                for (r in changed) {
                    val (x, y, w, h) = r
                    if (w.toLong() * h < PARALLEL_READ_PX) {
                        for (row in y until y + h) data.read(row * pitch + x * 4L, pixels, row * width + x, w)
                    } else {
                        // Large updates (scrolling, video, a whole window): read bands of rows at once.
                        val bands = READ_BANDS.coerceAtMost(h)
                        java.util.stream.IntStream.range(0, bands).parallel().forEach { b ->
                            for (row in y + h * b / bands until y + h * (b + 1) / bands) data.read(row * pitch + x * 4L, pixels, row * width + x, w)
                        }
                    }
                }
            } finally {
                Com.call(context, CTX_UNMAP, stage, 0)
            }
            lastCopyMs = (System.nanoTime() - t0) / 1e6
            first = false
            return changed
        } finally {
            Com.release(res)
            Com.call(dupl, DUPL_RELEASE_FRAME)
        }
    }

    /** Dirty rectangles plus where moved content landed, clipped to the screen. */
    private fun changedRects(): List<IntArray> {
        if (info.getInt(40) == 0) return emptyList() // TotalMetadataBufferSize: nothing changed.
        val out = ArrayList<IntArray>()
        var hr = Com.call(dupl, DUPL_MOVE_RECTS, RECT_BUFFER, rects, required)
        if (hr == MORE_DATA) return listOf(intArrayOf(0, 0, width, height))
        if (hr == 0) {
            val n = required.getInt(0) / 24
            for (i in 0 until n) addRect(out, rects.getInt(i * 24L + 8), rects.getInt(i * 24L + 12), rects.getInt(i * 24L + 16), rects.getInt(i * 24L + 20))
        }
        hr = Com.call(dupl, DUPL_DIRTY_RECTS, RECT_BUFFER, rects, required)
        if (hr == MORE_DATA) return listOf(intArrayOf(0, 0, width, height))
        if (hr == 0) {
            val n = required.getInt(0) / 16
            for (i in 0 until n) addRect(out, rects.getInt(i * 16L), rects.getInt(i * 16L + 4), rects.getInt(i * 16L + 8), rects.getInt(i * 16L + 12))
        }
        return out
    }

    private fun addRect(out: MutableList<IntArray>, l: Int, t: Int, r: Int, b: Int) {
        val x0 = l.coerceIn(0, width)
        val y0 = t.coerceIn(0, height)
        val x1 = r.coerceIn(0, width)
        val y1 = b.coerceIn(0, height)
        if (x1 > x0 && y1 > y0) out += intArrayOf(x0, y0, x1 - x0, y1 - y0)
    }

    private fun ensureStaging(tex: Pointer): Pointer {
        staging?.let { return it }
        val desc = Memory(44)
        Com.call(tex, TEX_GET_DESC, desc)
        val format = desc.getInt(16)
        if (format != DXGI_FORMAT_B8G8R8A8_UNORM) throw DxgiLost("unsupported desktop format $format (HDR?)")
        desc.setInt(8, 1)        // MipLevels
        desc.setInt(12, 1)       // ArraySize
        desc.setInt(20, 1)       // SampleDesc.Count
        desc.setInt(24, 0)       // SampleDesc.Quality
        desc.setInt(28, D3D11_USAGE_STAGING)
        desc.setInt(32, 0)       // BindFlags
        desc.setInt(36, D3D11_CPU_ACCESS_READ)
        desc.setInt(40, 0)       // MiscFlags
        val out = Memory(Native.POINTER_SIZE.toLong())
        val hr = Com.call(device, DEV_CREATE_TEXTURE2D, desc, null, out)
        if (hr != 0) throw DxgiLost("CreateTexture2D failed ${Com.hex(hr)}")
        return out.getPointer(0).also { staging = it }
    }

    override fun close() {
        if (closed) return
        closed = true
        Com.release(staging)
        Com.release(dupl)
        Com.release(output)
        Com.release(context)
        Com.release(device)
    }

    companion object {
        private const val WAIT_TIMEOUT = 0x887A0027.toInt()
        private const val MORE_DATA = 0x887A0003.toInt()
        private const val RECT_BUFFER = 64 * 1024
        /** Beyond this many changed rectangles one whole copy is cheaper than many small ones. */
        private const val MAX_REGION_COPIES = 48
        private const val PARALLEL_READ_PX = 256L * 1024
        private val READ_BANDS = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        private const val DXGI_FORMAT_B8G8R8A8_UNORM = 87
        private const val D3D11_USAGE_STAGING = 3
        private const val D3D11_CPU_ACCESS_READ = 0x20000
        private const val D3D11_MAP_READ = 1
        private const val D3D_DRIVER_TYPE_UNKNOWN = 0
        private const val D3D11_SDK_VERSION = 7

        // vtable slots
        private const val FACTORY_ENUM_ADAPTERS1 = 12
        private const val ADAPTER_ENUM_OUTPUTS = 7
        private const val OUTPUT_GET_DESC = 7
        private const val OUTPUT1_DUPLICATE = 22
        private const val DUPL_DIRTY_RECTS = 9
        private const val DUPL_MOVE_RECTS = 10
        private const val DUPL_RELEASE_FRAME = 14
        private const val DEV_CREATE_TEXTURE2D = 5
        private const val CTX_MAP = 14
        private const val CTX_UNMAP = 15
        private const val CTX_COPY_RESOURCE = 47
        private const val CTX_COPY_SUBRESOURCE_REGION = 46
        private const val TEX_GET_DESC = 10

        private val IID_FACTORY1 = Com.guid("770aae78-f26f-4dba-a829-253c83d1b387")
        private val IID_OUTPUT1 = Com.guid("00cddea8-939b-4b83-a340-a685226666cc")
        private val IID_TEXTURE2D = Com.guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c")

        /** Duplicates the monitor Windows calls [monitorId] (e.g. \\.\DISPLAY5). */
        fun open(monitorId: String): DxgiDuplicator {
            val pf = Memory(Native.POINTER_SIZE.toLong())
            val fhr = DxgiLib.I.CreateDXGIFactory1(IID_FACTORY1, pf)
            if (fhr != 0) throw DxgiLost("CreateDXGIFactory1 failed ${Com.hex(fhr)}")
            val factory = pf.getPointer(0)
            try {
                var ai = 0
                while (true) {
                    val pa = Memory(Native.POINTER_SIZE.toLong())
                    if (Com.call(factory, FACTORY_ENUM_ADAPTERS1, ai++, pa) != 0) break
                    val adapter = pa.getPointer(0)
                    try {
                        var oi = 0
                        while (true) {
                            val po = Memory(Native.POINTER_SIZE.toLong())
                            if (Com.call(adapter, ADAPTER_ENUM_OUTPUTS, oi++, po) != 0) break
                            val output = po.getPointer(0)
                            try {
                                val desc = Memory(96)
                                if (Com.call(output, OUTPUT_GET_DESC, desc) != 0) continue
                                if (!desc.getWideString(0).equals(monitorId, ignoreCase = true)) continue
                                val w = desc.getInt(72) - desc.getInt(64)
                                val h = desc.getInt(76) - desc.getInt(68)
                                if (desc.getInt(84) > 1) throw DxgiLost("rotated displays are captured with GDI")
                                return create(monitorId, adapter, output, w, h)
                            } finally {
                                Com.release(output)
                            }
                        }
                    } finally {
                        Com.release(adapter)
                    }
                }
            } finally {
                Com.release(factory)
            }
            throw DxgiLost("no GPU output for $monitorId")
        }

        private fun create(monitorId: String, adapter: Pointer, output: Pointer, w: Int, h: Int): DxgiDuplicator {
            val pd = Memory(Native.POINTER_SIZE.toLong())
            val pc = Memory(Native.POINTER_SIZE.toLong())
            val hr = D3d11Lib.I.D3D11CreateDevice(adapter, D3D_DRIVER_TYPE_UNKNOWN, null, 0, null, 0, D3D11_SDK_VERSION, pd, null, pc)
            if (hr != 0) throw DxgiLost("D3D11CreateDevice failed ${Com.hex(hr)}")
            val device = pd.getPointer(0)
            val context = pc.getPointer(0)
            val output1 = Com.query(output, IID_OUTPUT1)
            if (output1 == null) {
                Com.release(context); Com.release(device)
                throw DxgiLost("desktop duplication needs Windows 8 or later")
            }
            val pdup = Memory(Native.POINTER_SIZE.toLong())
            val dhr = Com.call(output1, OUTPUT1_DUPLICATE, device, pdup)
            if (dhr != 0) {
                Com.release(output1); Com.release(context); Com.release(device)
                throw DxgiLost("DuplicateOutput failed ${Com.hex(dhr)}")
            }
            return DxgiDuplicator(monitorId, device, context, output1, pdup.getPointer(0), w, h)
        }
    }
}
