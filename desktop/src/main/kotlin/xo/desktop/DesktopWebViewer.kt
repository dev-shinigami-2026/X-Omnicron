package xo.desktop

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import xo.core.OmnicronNode
import xo.core.net.LocalCa
import xo.core.web.WebViewerServer
import java.io.File
import kotlin.concurrent.thread

/**
 * The web viewer on this computer: created (with its certificate authority) the first time it is
 * turned on, started and stopped with the setting.
 */
class DesktopWebViewer(
    private val node: OmnicronNode,
    private val dataDir: File,
    private val settings: DesktopSettings,
    /** --web-dev-port=N: also serve on http://localhost:N for testing the page on this computer. */
    private val devPort: Int?,
    private val logger: (String) -> Unit,
) {
    @Volatile private var created: WebViewerServer? = null

    /** The server, once the viewer has been turned on at least once in this run. */
    val server: WebViewerServer?
        get() = created

    @Synchronized
    private fun server(): WebViewerServer = created ?: WebViewerServer(
        node,
        LocalCa(File(dataDir, "web"), node.store, node.local.value.name),
        ::resource,
        devLoopbackPort = devPort,
        logger = logger,
    ).also { created = it }

    /** Applies the saved setting (at start). */
    fun applySetting() = setEnabled(settings.webViewer, save = false)

    fun setEnabled(on: Boolean, save: Boolean = true) {
        if (save) settings.changeWebViewer(on)
        thread(name = "xo-web-switch", isDaemon = true) {
            runCatching { if (on) server().start() else created?.stop() }.onFailure { logger("[web] ${it.message}") }
        }
    }

    fun stop() { created?.stop() }

    private fun resource(name: String): ByteArray? {
        val path = if (name == "icon.png") "xo-icon.png" else "web/$name"
        return javaClass.classLoader.getResourceAsStream(path)?.use { it.readBytes() }
    }

    companion object {
        /** A QR code for [text]: true = dark module. */
        fun qr(text: String): BitMatrix = QRCodeWriter().encode(
            text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M),
        )
    }
}
