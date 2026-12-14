package xo.core

import xo.core.identity.FileIdentity
import xo.core.transfer.Direction
import xo.core.transfer.FileAccess
import xo.core.transfer.JsonTransferHistory
import xo.core.transfer.LocalFileAccess
import xo.core.transfer.OutgoingFile
import xo.core.transfer.TransferEngine
import xo.core.transfer.TransferState
import xo.core.transfer.TransferView
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.DatagramSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * File and folder transfer between two real nodes over real sockets: content and SHA-256
 * integrity, folders, collisions, unsafe names, pause/resume, interruption and restart,
 * cancel, decline, storage checks, corruption recovery and trust enforcement.
 */
class TransferIntegrationTest {
    private val nodes = mutableListOf<OmnicronNode>()
    private val dirs = mutableListOf<File>()

    @AfterTest
    fun cleanup() {
        nodes.forEach { runCatching { it.stop() } }
        dirs.forEach { it.deleteRecursively() }
    }

    private fun newDir(): File = Files.createTempDirectory("xo-xfer").toFile().also { dirs += it }
    private fun freeUdpPort(): Int = DatagramSocket(0).use { it.localPort }

    /** A device: node + transfer engine, with its own identity, storage and Downloads folder. */
    inner class Device(val dir: File, val name: String, val udp: Int, val peerUdp: Int, wrap: (FileAccess) -> FileAccess = { it }) {
        val downloads = File(dir, "Downloads").apply { mkdirs() }
        val files: FileAccess = wrap(LocalFileAccess({ downloads }, File(dir, "parts")))
        val engine = TransferEngine(dir, files, JsonTransferHistory(File(dir, "history.json")), logger = { println("[$name] $it") })
        val node = OmnicronNode(
            FileIdentity(dir), dir, name, "TestOS",
            NodeConfig(
                tcpPort = 0, discoveryPort = udp, beaconPorts = listOf(peerUdp), extraBeaconHosts = listOf("127.0.0.1"),
                useBroadcast = false, beaconIntervalMs = 250, tickMs = 200, beaconExpiryMs = 3_000, pingIntervalMs = 300,
            ),
            logger = { println("[$name] $it") },
        ).also {
            it.register(engine)
            it.start()
            nodes += it
        }
        val id get() = node.id
        fun t(id: String): TransferView? = engine.transfers.value.firstOrNull { it.id == id }
    }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, detail: () -> String = { "" }, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return
            Thread.sleep(25)
        }
        fail("Timed out waiting for: $what ${detail()}".trim())
    }

    private fun pairedPair(wrapA: (FileAccess) -> FileAccess = { it }, wrapB: (FileAccess) -> FileAccess = { it }): Pair<Device, Device> {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val a = Device(newDir(), "PC", pA, pB, wrapA)
        val b = Device(newDir(), "Phone", pB, pA, wrapB)
        a.node.connectToAddress("127.0.0.1:${b.node.local.value.port}")
        waitFor("pairing") {
            a.node.devices.value.any { it.status == DeviceStatus.PAIRING } && b.node.devices.value.any { it.status == DeviceStatus.PAIRING }
        }
        a.node.acceptPairing(b.id)
        b.node.acceptPairing(a.id)
        waitFor("connected") {
            a.node.devices.value.any { it.id == b.id && it.status == DeviceStatus.CONNECTED } &&
                b.node.devices.value.any { it.id == a.id && it.status == DeviceStatus.CONNECTED }
        }
        return a to b
    }

    private fun randomFile(dir: File, rel: String, size: Int, seed: Long = rel.hashCode().toLong()): File {
        val f = File(dir, rel)
        f.parentFile.mkdirs()
        val bytes = ByteArray(size).also { Random(seed).nextBytes(it) }
        f.writeBytes(bytes)
        return f
    }

    private fun sha(f: File): String = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun outgoing(root: File, files: List<File>) = files.map {
        OutgoingFile(path = it.relativeTo(root).invariantSeparatorsPath, size = it.length(), source = it.absolutePath)
    }

    /** Slows reading so a transfer is still running when the test pauses or interrupts it. */
    private fun throttled(delayMs: Long): (FileAccess) -> FileAccess = { inner ->
        object : FileAccess by inner {
            override fun openSource(source: String, offset: Long): InputStream =
                object : FilterInputStream(inner.openSource(source, offset)) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        Thread.sleep(delayMs)
                        return super.read(b, off, minOf(len, 64 * 1024))
                    }
                }
        }
    }

    @Test
    fun folderTransferBothDirectionsWithIntegrityAndCollisions() {
        val (pc, phone) = pairedPair()
        val src = File(newDir(), "Holiday photos")
        val created = listOf(
            randomFile(src, "beach.jpg", 3 * 1024 * 1024 + 17),
            randomFile(src, "day 2/sunset.png", 700_000),
            randomFile(src, "day 2/notes/über ünïcode.txt", 1_234),
            randomFile(src, "empty.txt", 0),
        )
        // PC -> phone: a folder.
        val id = pc.engine.send(phone.id, "Phone", "Holiday photos", true, outgoing(src, created))!!
        waitFor("offer arrives on the phone") { phone.t(id)?.state == TransferState.INCOMING }
        val incoming = phone.t(id)!!
        assertEquals(4, incoming.fileCount)
        assertEquals(created.sumOf { it.length() }, incoming.totalBytes)
        assertEquals(TransferState.OFFERED, pc.t(id)!!.state, "Nothing is sent before the receiver accepts")

        phone.engine.accept(id)
        waitFor("completed on both") { pc.t(id)?.state == TransferState.COMPLETED && phone.t(id)?.state == TransferState.COMPLETED }
        val dest = File(phone.downloads, "Holiday photos")
        for (f in created) {
            val got = File(dest, f.relativeTo(src).path)
            assertTrue(got.isFile, "Missing ${got.path}")
            assertEquals(sha(f), sha(got), "Content differs for ${f.name}")
        }
        assertTrue(File(phone.dir, "parts").listFiles().isNullOrEmpty(), "Part files must be cleaned up")

        // Same folder again: saved next to the first copy, never over it.
        val id2 = pc.engine.send(phone.id, "Phone", "Holiday photos", true, outgoing(src, created))!!
        waitFor("second offer") { phone.t(id2)?.state == TransferState.INCOMING }
        phone.engine.accept(id2)
        waitFor("second completed") { phone.t(id2)?.state == TransferState.COMPLETED }
        assertTrue(File(phone.downloads, "Holiday photos (1)/beach.jpg").isFile, "Collision must get a new folder name")
        assertEquals(sha(created[0]), sha(File(dest, "beach.jpg")), "Original must be untouched")

        // Phone -> PC: single file, twice, to the same folder.
        val doc = randomFile(newDir(), "report.pdf", 150_000)
        repeat(2) {
            val back = phone.engine.send(pc.id, "PC", "report.pdf", false, listOf(OutgoingFile("report.pdf", doc.length(), doc.absolutePath)))!!
            waitFor("offer on PC") { pc.t(back)?.state == TransferState.INCOMING }
            pc.engine.accept(back)
            waitFor("phone->PC done") { pc.t(back)?.state == TransferState.COMPLETED && phone.t(back)?.state == TransferState.COMPLETED }
        }
        assertEquals(sha(doc), sha(File(pc.downloads, "report.pdf")))
        assertEquals(sha(doc), sha(File(pc.downloads, "report (1).pdf")), "Second copy must not overwrite the first")

        // History on both sides.
        assertEquals(4, pc.engine.history().size)
        assertTrue(pc.engine.history().any { it.direction == Direction.RECEIVE && it.state == TransferState.COMPLETED })
    }

    @Test
    fun unsafeNamesFromTheSenderStayInsideTheDestination() {
        val (pc, phone) = pairedPair()
        val f = randomFile(newDir(), "x.bin", 1000)
        val evil = listOf(
            OutgoingFile("../../escape.txt", f.length(), f.absolutePath),
            OutgoingFile("C:\\Windows\\win.ini", f.length(), f.absolutePath),
            OutgoingFile("CON", f.length(), f.absolutePath),
            OutgoingFile("a<b>c|d?.txt", f.length(), f.absolutePath),
        )
        val id = pc.engine.send(phone.id, "Phone", "../..", false, evil)!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("done") { phone.t(id)?.state == TransferState.COMPLETED }
        val root = phone.downloads.canonicalPath
        val all = phone.downloads.walkTopDown().filter { it.isFile }.toList()
        assertEquals(4, all.size, "All four files saved: ${all.map { it.path }}")
        assertTrue(all.all { it.canonicalPath.startsWith(root) }, "A file escaped the destination: ${all.map { it.canonicalPath }}")
        assertFalse(File(phone.dir, "escape.txt").exists())
        assertTrue(all.none { it.name.equals("CON", ignoreCase = true) })
    }

    @Test
    fun pauseAndResumeFromEitherSide() {
        val (pc, phone) = pairedPair(wrapA = throttled(20))
        val big = randomFile(newDir(), "video.mp4", 12 * 1024 * 1024)
        val id = pc.engine.send(phone.id, "Phone", "video.mp4", false, listOf(OutgoingFile("video.mp4", big.length(), big.absolutePath)))!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("some bytes moved") { (phone.t(id)?.doneBytes ?: 0) > 1_000_000 }

        // Receiver pauses: both sides stop.
        phone.engine.pause(id)
        waitFor("paused on both") { pc.t(id)?.state == TransferState.PAUSED && phone.t(id)?.state == TransferState.PAUSED }
        Thread.sleep(400)
        val frozen = phone.t(id)!!.doneBytes
        Thread.sleep(800)
        assertEquals(frozen, phone.t(id)!!.doneBytes, "No data may move while paused")
        assertTrue(frozen < big.length())

        // Sender resumes: continues from where it stopped (not from zero).
        pc.engine.resume(id)
        waitFor("active again") { phone.t(id)?.state == TransferState.ACTIVE }
        assertTrue(phone.t(id)!!.doneBytes >= frozen - 512 * 1024, "Resume must not start over")
        waitFor("completed", 60_000) { phone.t(id)?.state == TransferState.COMPLETED }
        assertEquals(sha(big), sha(File(phone.downloads, "video.mp4")))
    }

    @Test
    fun resumesAfterTheReceiverRestartsMidTransfer() {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val pc = Device(newDir(), "PC", pA, pB, throttled(15))
        val phoneDir = newDir()
        var phone = Device(phoneDir, "Phone", pB, pA)
        pc.node.connectToAddress("127.0.0.1:${phone.node.local.value.port}")
        waitFor("pairing") { phone.node.devices.value.any { it.status == DeviceStatus.PAIRING } && pc.node.devices.value.any { it.status == DeviceStatus.PAIRING } }
        pc.node.acceptPairing(phone.id)
        phone.node.acceptPairing(pc.id)
        waitFor("connected") { pc.node.devices.value.any { it.status == DeviceStatus.CONNECTED } }

        val big = randomFile(newDir(), "backup.zip", 10 * 1024 * 1024)
        val id = pc.engine.send(phone.id, "Phone", "backup.zip", false, listOf(OutgoingFile("backup.zip", big.length(), big.absolutePath)))!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("partly received") { (phone.t(id)?.doneBytes ?: 0) > 2_000_000 }

        // The phone app is killed mid-transfer.
        phone.node.stop()
        nodes.remove(phone.node)
        waitFor("sender sees the interruption") { pc.t(id)?.state == TransferState.INTERRUPTED }
        val part = File(phoneDir, "parts").listFiles()!!.single { it.name.startsWith(id) }
        val kept = part.length()
        assertTrue(kept > 0, "The partial file must survive the restart")

        // It comes back with the same storage: reconnects and continues without asking again.
        phone = Device(phoneDir, "Phone", pB, pA)
        assertEquals(TransferState.INTERRUPTED, phone.t(id)?.state, "Transfer restored from disk")
        waitFor("completed after restart", 60_000) { phone.t(id)?.state == TransferState.COMPLETED && pc.t(id)?.state == TransferState.COMPLETED }
        assertEquals(sha(big), sha(File(phone.downloads, "backup.zip")))
    }

    @Test
    fun cancelDeclineAndStorageChecks() {
        val tinyDisk: (FileAccess) -> FileAccess = { inner -> object : FileAccess by inner { override fun freeSpace() = 10L * 1024 * 1024 } }
        val (pc, phone) = pairedPair(wrapA = throttled(20), wrapB = tinyDisk)
        val f = randomFile(newDir(), "movie.mkv", 6 * 1024 * 1024)
        val one = listOf(OutgoingFile("movie.mkv", f.length(), f.absolutePath))

        // Decline.
        val d = pc.engine.send(phone.id, "Phone", "movie.mkv", false, one)!!
        waitFor("offer") { phone.t(d)?.state == TransferState.INCOMING }
        phone.engine.decline(d)
        waitFor("declined on sender") { pc.t(d)?.state == TransferState.DECLINED }

        // Not enough space (10 MB free, 6 MB + 64 MB safety margin needed): declined automatically.
        val s = pc.engine.send(phone.id, "Phone", "movie.mkv", false, one)!!
        waitFor("offer 2") { phone.t(s)?.state == TransferState.INCOMING }
        phone.engine.accept(s)
        waitFor("declined for storage") { pc.t(s)?.state == TransferState.DECLINED }
        assertTrue(pc.t(s)!!.error!!.contains("storage"), pc.t(s)!!.error)
        assertTrue(phone.t(s)!!.error!!.contains("Not enough storage"), phone.t(s)!!.error)
        assertTrue(phone.downloads.listFiles().isNullOrEmpty())
    }

    @Test
    fun cancelMidTransferCleansUpOnBothSides() {
        val (pc, phone) = pairedPair(wrapA = throttled(20))
        val f = randomFile(newDir(), "iso.img", 8 * 1024 * 1024)
        val id = pc.engine.send(phone.id, "Phone", "iso.img", false, listOf(OutgoingFile("iso.img", f.length(), f.absolutePath)))!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("moving") { (phone.t(id)?.doneBytes ?: 0) > 500_000 }
        pc.engine.cancel(id)
        waitFor("cancelled on both") { pc.t(id)?.state == TransferState.CANCELLED && phone.t(id)?.state == TransferState.CANCELLED }
        assertTrue(File(phone.dir, "parts").listFiles().isNullOrEmpty(), "Partial data must be deleted")
        assertTrue(phone.downloads.listFiles().isNullOrEmpty(), "Nothing half-written may appear in Downloads")
        assertEquals("Cancelled by PC", phone.t(id)!!.error)
    }

    /**
     * Found on a real phone: Android kills an app that writes to the network from its UI
     * thread. Every transfer action a screen can trigger must hand network work to a worker.
     */
    @Test
    fun transferActionsNeverSendOnTheCallingThread() {
        val (pc, phone) = pairedPair(wrapA = throttled(10))
        val uiThread = Thread.currentThread()
        val violations = java.util.concurrent.CopyOnWriteArrayList<String>()
        xo.core.net.SecureChannel.sendGuard = {
            if (Thread.currentThread() === uiThread) violations += Throwable().stackTrace.take(8).joinToString(" <- ")
        }
        try {
            val f = randomFile(newDir(), "clip.mp4", 4 * 1024 * 1024)
            val one = listOf(OutgoingFile("clip.mp4", f.length(), f.absolutePath))
            val d = pc.engine.send(phone.id, "Phone", "clip.mp4", false, one)!!
            waitFor("offer") { phone.t(d)?.state == TransferState.INCOMING }
            phone.engine.decline(d)
            waitFor("declined") { pc.t(d)?.state == TransferState.DECLINED }

            val id = pc.engine.send(phone.id, "Phone", "clip.mp4", false, one)!!
            waitFor("offer 2") { phone.t(id)?.state == TransferState.INCOMING }
            phone.engine.accept(id)
            waitFor("moving") { (phone.t(id)?.doneBytes ?: 0) > 300_000 }
            phone.engine.pause(id)
            waitFor("paused") { pc.t(id)?.state == TransferState.PAUSED }
            phone.engine.resume(id)
            // On a fast machine the rest of the file can arrive between two checks, so "resumed"
            // means running, waiting its turn, or already done. A timeout names the state it was in.
            val resumed = setOf(TransferState.ACTIVE, TransferState.QUEUED, TransferState.COMPLETED)
            waitFor("resumed", detail = { "(phone: ${phone.t(id)?.state}, PC: ${pc.t(id)?.state})" }) { phone.t(id)?.state in resumed }
            pc.engine.cancel(id)
            waitFor("cancelled or done") { phone.t(id)?.state.let { it == TransferState.CANCELLED || it == TransferState.COMPLETED } }
            pc.engine.retry(id) // Not retryable once cancelled: must simply do nothing.
            pc.engine.clearFinished()
            waitFor("cleared") { pc.engine.transfers.value.isEmpty() }
        } finally {
            xo.core.net.SecureChannel.sendGuard = null
        }
        assertTrue(violations.isEmpty(), "Network sends on the calling thread:\n" + violations.joinToString("\n"))
    }

    /** Bytes damaged on the receiving device (e.g. a storage fault) fail SHA-256 and are sent again. */
    @Test
    fun corruptedDataIsDetectedAndResent() {
        val (pc, phone) = pairedPair()
        var damaged = 0
        phone.engine.receiveHook = { buf, off, len ->
            if (damaged == 0 && len > 1000) {
                buf[off + 500] = (buf[off + 500] + 1).toByte() // Flip one byte of the first chunk, once.
                damaged++
            }
        }
        val f = randomFile(newDir(), "data.bin", 600_000)
        val id = pc.engine.send(phone.id, "Phone", "data.bin", false, listOf(OutgoingFile("data.bin", f.length(), f.absolutePath)))!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("completed despite corruption") { phone.t(id)?.state == TransferState.COMPLETED }
        assertEquals(1, damaged, "The corruption was injected")
        assertEquals(sha(f), sha(File(phone.downloads, "data.bin")), "Saved file must be the verified, correct one")
        assertEquals(1, phone.downloads.listFiles()!!.size, "The corrupted copy must never be saved")
    }

    /** A file that keeps arriving damaged fails the transfer instead of saving bad data. */
    @Test
    fun persistentCorruptionFailsCleanly() {
        val (pc, phone) = pairedPair()
        phone.engine.receiveHook = { buf, off, len -> if (len > 10) buf[off + 5] = (buf[off + 5] + 1).toByte() }
        val f = randomFile(newDir(), "bad.bin", 50_000)
        val id = pc.engine.send(phone.id, "Phone", "bad.bin", false, listOf(OutgoingFile("bad.bin", f.length(), f.absolutePath)))!!
        waitFor("offer") { phone.t(id)?.state == TransferState.INCOMING }
        phone.engine.accept(id)
        waitFor("failed on both") { phone.t(id)?.state == TransferState.FAILED && pc.t(id)?.state == TransferState.FAILED }
        assertTrue(phone.t(id)!!.error!!.contains("SHA-256"), phone.t(id)!!.error)
        assertTrue(phone.downloads.listFiles().isNullOrEmpty(), "Corrupted data must never be saved")
        // The sender can retry once the cause is gone.
        phone.engine.receiveHook = null
        pc.engine.retry(id)
        waitFor("retry completes") { phone.t(id)?.state == TransferState.COMPLETED && pc.t(id)?.state == TransferState.COMPLETED }
        assertEquals(sha(f), sha(File(phone.downloads, "bad.bin")))
    }

    @Test
    fun untrustedDevicesCannotSendFiles() {
        val pA = freeUdpPort()
        val pB = freeUdpPort()
        val stranger = Device(newDir(), "Stranger", pA, pB)
        val phone = Device(newDir(), "Phone", pB, pA)
        stranger.node.connectToAddress("127.0.0.1:${phone.node.local.value.port}")
        waitFor("pairing prompt (not accepted)") { phone.node.devices.value.any { it.status == DeviceStatus.PAIRING } }
        val f = randomFile(newDir(), "payload.exe", 1000)
        val id = stranger.engine.send(phone.id, "Phone", "payload.exe", false, listOf(OutgoingFile("payload.exe", f.length(), f.absolutePath)))
        assertNotNull(id)
        Thread.sleep(1_000)
        assertEquals(TransferState.INTERRUPTED, stranger.t(id)!!.state, "No trusted link, so nothing was sent")
        assertTrue(phone.engine.transfers.value.isEmpty(), "The phone must never see an offer from an unpaired device")
        assertTrue(phone.downloads.listFiles().isNullOrEmpty())
    }
}
