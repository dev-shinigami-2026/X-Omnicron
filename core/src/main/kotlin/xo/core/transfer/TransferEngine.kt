package xo.core.transfer

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import xo.core.crypto.Crypto
import xo.core.service.PeerLink
import xo.core.service.PeerService
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * File and folder transfer between trusted devices, both directions.
 *
 * Protocol (control messages over the encrypted session; data frames on channel 1):
 *  - Sender -> xf_offer {id, title, folder, items[{p,s}]}. The receiving user accepts or
 *    declines (xf_decline). Not enough free space declines automatically.
 *  - Receiver -> xf_accept {id, run, offsets[]}: where each file continues (-1 = already done).
 *    Every accept starts a new "run"; data from an older run is ignored, so pause/resume and
 *    reconnects can never mix stale bytes into a file.
 *  - Data frame: [16-byte id][run][item][offset][bytes], streamed in 256 KB chunks.
 *  - Sender -> xf_done {id, run, i, sha256} after each file. The receiver hashes what it wrote;
 *    a match is moved to its destination (never overwriting) and answered with xf_ok, a
 *    mismatch with xf_bad (the file is sent again from the start, at most twice).
 *  - Receiver -> xf_complete when every file is verified and saved.
 *  - Either side: xf_pause, xf_resume, xf_cancel {reason}.
 *  - A dropped connection leaves the transfer INTERRUPTED; on reconnect the sender offers it
 *    again with the same id and the receiver, having accepted it before, resumes it at once.
 */
class TransferEngine(
    storageDir: File,
    private val files: FileAccess,
    private val history: TransferHistory,
    private val logger: (String) -> Unit = {},
    /** Encrypts the saved state of unfinished transfers (file names, sizes, where they come from). */
    private val store: xo.core.security.SecureStore? = null,
) : PeerService {
    override val channel = 1
    override val controlPrefix = "xf_"

    private val dir = File(storageDir, "transfers").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lives = ConcurrentHashMap<String, Live>()
    private val links = ConcurrentHashMap<String, PeerLink>()
    private val senders = ConcurrentHashMap<String, ExecutorService>()
    private val actions: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-transfer").apply { isDaemon = true } }
    private val verifier: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "xo-verify").apply { isDaemon = true } }

    private val _transfers = MutableStateFlow<List<TransferView>>(emptyList())
    val transfers: StateFlow<List<TransferView>> = _transfers.asStateFlow()
    private val _events = MutableSharedFlow<TransferEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<TransferEvent> = _events.asSharedFlow()
    @Volatile private var lastPublish = 0L

    init {
        loadSaved()
        publish(force = true)
    }

    // ------------------------------------------------------------------ public API

    val destinationLabel: String get() = files.destinationLabel()

    /** Offers [items] to a device. Folder transfers keep the relative paths in [items]. */
    // Every action below runs on one background thread, in the order it was asked for: they
    // write to the network and the disk, which callers on a UI thread must never wait for
    // (Android kills an app that touches the network from its main thread).

    /** Offers [items] to a device. Folder transfers keep the relative paths in [items]. Returns the transfer id. */
    fun send(peerId: String, peerName: String, title: String, isFolder: Boolean, items: List<OutgoingFile>): String? {
        if (items.isEmpty()) return null
        val id = Crypto.random(16).joinToString("") { "%02x".format(it) }
        action("Send") { sendNow(id, peerId, peerName, title, isFolder, items) }
        return id
    }

    fun accept(id: String) = action("Accept") { acceptNow(id) }
    fun decline(id: String) = action("Decline") { declineNow(id) }
    fun pause(id: String) = action("Pause") { pauseNow(id) }
    fun resume(id: String) = action("Resume") { resumeNow(id) }
    fun cancel(id: String) = action("Cancel") { cancelNow(id) }
    /** Sender: offers a failed or stalled transfer again; already verified files are skipped. */
    fun retry(id: String) = action("Retry") { retryNow(id) }
    /** Removes finished transfers from the list (history keeps them). */
    fun clearFinished() = action("Clear") { clearFinishedNow() }

    private fun action(name: String, block: () -> Unit) {
        actions.execute {
            try {
                block()
            } catch (e: Exception) {
                log("$name failed: ${e.message}")
            }
        }
    }

    private fun sendNow(id: String, peerId: String, peerName: String, title: String, isFolder: Boolean, items: List<OutgoingFile>) {
        val m = TransferManifest(
            id = id, peerId = peerId, peerName = peerName, direction = Direction.SEND,
            title = title, isFolder = isFolder,
            items = items.map { TransferItem(path = it.path, size = it.size, source = it.source) },
            createdAt = now(), state = TransferState.OFFERED,
        )
        val live = Live(m)
        lives[id] = live
        save(live)
        val link = links[peerId]?.takeIf { it.isOpen }
        if (link != null) sendOffer(live, link) else update(live) { it.copy(state = TransferState.INTERRUPTED, error = "Waiting for $peerName to connect") }
        log("Offered \"$title\" (${items.size} files, ${formatBytes(m.totalBytes)}) to $peerName")
        publish(force = true)
    }

    private fun acceptNow(id: String) {
        val live = lives[id]?.takeIf { it.m.direction == Direction.RECEIVE && it.m.state == TransferState.INCOMING } ?: return
        val needed = live.m.items.withIndex().filter { !it.value.done }.sumOf { (i, item) -> item.size - partLength(live, i) }
        val free = files.freeSpace()
        if (free < needed + SPACE_MARGIN) {
            val msg = "Not enough storage: needs ${formatBytes(needed)}, ${formatBytes(free)} free"
            links[live.m.peerId]?.sendControl("xf_decline") { put("id", id); put("reason", "storage") }
            finish(live, TransferState.DECLINED, msg)
            return
        }
        val folder = if (live.m.isFolder && live.m.folderName == null) {
            try {
                files.reserveFolder(live.m.title)
            } catch (e: IOException) {
                finish(live, TransferState.FAILED, "Could not create the folder: ${e.message}")
                return
            }
        } else live.m.folderName
        update(live) { it.copy(accepted = true, folderName = folder, error = null) }
        val link = links[live.m.peerId]?.takeIf { it.isOpen }
        if (link == null) {
            update(live) { it.copy(state = TransferState.INTERRUPTED, error = "Accepted. Starts when ${it.peerName} reconnects") }
        } else {
            sendAccept(live, link)
        }
    }

    private fun declineNow(id: String) {
        val live = lives[id]?.takeIf { it.m.direction == Direction.RECEIVE && it.m.state == TransferState.INCOMING } ?: return
        links[live.m.peerId]?.sendControl("xf_decline") { put("id", id); put("reason", "user") }
        finish(live, TransferState.DECLINED, null)
    }

    private fun pauseNow(id: String) {
        val live = lives[id] ?: return
        if (live.m.state != TransferState.ACTIVE && live.m.state != TransferState.QUEUED) return
        links[live.m.peerId]?.sendControl("xf_pause") { put("id", id) }
        pauseLocally(live, "Paused by you")
    }

    private fun resumeNow(id: String) {
        val live = lives[id]?.takeIf { it.m.state == TransferState.PAUSED } ?: return
        val link = links[live.m.peerId]?.takeIf { it.isOpen }
        if (link == null) {
            update(live) { it.copy(state = TransferState.INTERRUPTED, error = "Continues when ${it.peerName} reconnects") }
            return
        }
        update(live) { it.copy(error = null) }
        if (live.m.direction == Direction.RECEIVE) sendAccept(live, link) else link.sendControl("xf_resume") { put("id", id) }
    }

    private fun cancelNow(id: String) {
        val live = lives[id] ?: return
        if (live.m.state.finished) return
        links[live.m.peerId]?.sendControl("xf_cancel") { put("id", id); put("reason", "user") }
        finish(live, TransferState.CANCELLED, null)
    }

    private fun retryNow(id: String) {
        val live = lives[id]?.takeIf { it.m.direction == Direction.SEND } ?: return
        if (live.m.state != TransferState.FAILED && live.m.state != TransferState.INTERRUPTED) return
        live.retries.clear()
        val link = links[live.m.peerId]?.takeIf { it.isOpen }
        if (link == null) {
            reopen(live, TransferState.INTERRUPTED, "Waiting for ${live.m.peerName} to connect")
        } else {
            reopen(live, TransferState.OFFERED, null)
            sendOffer(live, link)
        }
    }

    private fun clearFinishedNow() {
        lives.values.filter { it.m.state.finished }.forEach {
            lives.remove(it.m.id)
            manifestFile(it.m.id).delete()
            if (it.m.direction == Direction.RECEIVE) deleteParts(it)
        }
        publish(force = true)
    }

    fun history(limit: Int = 200): List<HistoryEntry> = history.recent(limit)

    fun clearHistory() = history.clear()

    // ------------------------------------------------------------------ PeerService

    override fun onConnected(link: PeerLink) {
        links[link.peerId] = link
        for (live in lives.values.filter { it.m.peerId == link.peerId && it.m.direction == Direction.SEND }) {
            if (live.m.state == TransferState.OFFERED || live.m.state == TransferState.INTERRUPTED) {
                update(live) { it.copy(state = TransferState.OFFERED, error = null) }
                sendOffer(live, link)
            }
        }
        publish(force = true)
    }

    override fun onDisconnected(link: PeerLink) {
        if (!links.remove(link.peerId, link)) return // A newer session already replaced it.
        for (live in lives.values.filter { it.m.peerId == link.peerId }) {
            val s = live.m.state
            if (s == TransferState.ACTIVE || s == TransferState.QUEUED || s == TransferState.OFFERED) {
                live.stop = true
                closeWriter(live)
                update(live) { it.copy(state = TransferState.INTERRUPTED, error = "Connection lost. Continues when ${it.peerName} reconnects") }
                log("\"${live.m.title}\" interrupted: connection to ${live.m.peerName} lost")
            }
        }
        publish(force = true)
    }

    override fun onControl(link: PeerLink, type: String, message: JsonObject) {
        val id = message["id"]?.jsonPrimitive?.contentOrNull ?: return
        if (type == "xf_offer") return onOffer(link, id, message)
        val live = lives[id] ?: return
        // A device may only touch its own transfers.
        if (live.m.peerId != link.peerId) return log("Ignored $type for a transfer that belongs to another device")
        when (type) {
            "xf_accept" -> onAccept(link, live, message)
            "xf_decline" -> if (live.m.direction == Direction.SEND && !live.m.state.finished) {
                val reason = message["reason"]?.jsonPrimitive?.contentOrNull
                finish(live, TransferState.DECLINED, when (reason) {
                    "storage" -> "Not enough storage on ${live.m.peerName}"
                    "not_allowed" -> "${live.m.peerName} doesn't accept files from this device. It can be changed there under Permissions."
                    else -> "Declined by ${live.m.peerName}"
                })
            }
            "xf_done" -> onItemDone(link, live, message)
            "xf_ok" -> onItemOk(live, message)
            "xf_bad" -> onItemBad(link, live, message)
            "xf_complete" -> if (live.m.direction == Direction.SEND && !live.m.state.finished) {
                markAllDone(live)
                finish(live, TransferState.COMPLETED, null)
            }
            "xf_pause" -> if (live.m.state == TransferState.ACTIVE || live.m.state == TransferState.QUEUED) {
                pauseLocally(live, "Paused by ${live.m.peerName}")
            }
            "xf_resume" -> if (live.m.direction == Direction.RECEIVE && live.m.accepted &&
                (live.m.state == TransferState.PAUSED || live.m.state == TransferState.INTERRUPTED)
            ) {
                update(live) { it.copy(error = null) }
                sendAccept(live, link)
            }
            "xf_cancel" -> if (!live.m.state.finished) {
                val reason = message["reason"]?.jsonPrimitive?.contentOrNull
                val peer = live.m.peerName
                when (reason) {
                    "user" -> finish(live, TransferState.CANCELLED, "Cancelled by $peer")
                    "storage" -> finish(live, TransferState.FAILED, "$peer ran out of storage")
                    "integrity" -> finish(live, TransferState.FAILED, "A file kept failing its integrity check on $peer")
                    "source" -> finish(live, TransferState.FAILED, message["error"]?.jsonPrimitive?.contentOrNull ?: "$peer could not read a file")
                    else -> finish(live, TransferState.FAILED, message["error"]?.jsonPrimitive?.contentOrNull ?: "Stopped by $peer")
                }
            }
        }
    }

    override fun onData(link: PeerLink, payload: ByteArray) {
        if (payload.size < HEADER) return
        val buf = ByteBuffer.wrap(payload)
        val idBytes = ByteArray(16).also { buf.get(it) }
        val run = buf.int
        val index = buf.int
        val offset = buf.long
        val id = idBytes.joinToString("") { "%02x".format(it) }
        val live = lives[id] ?: return
        if (live.m.direction != Direction.RECEIVE || live.m.peerId != link.peerId) return
        if (live.m.state != TransferState.ACTIVE || run != live.run) return // Stale bytes from an older run.
        val item = live.m.items.getOrNull(index) ?: return
        if (item.done) return
        val len = payload.size - HEADER
        if (offset < 0 || offset + len > item.size) {
            failBoth(live, link, "save", "${live.m.peerName} sent more data than announced for ${item.path}")
            return
        }
        try {
            val raf = writerFor(live, index)
            if (offset != raf.length()) {
                if (offset > raf.length()) return // A gap; the next accept realigns.
                raf.setLength(offset)
            }
            raf.seek(offset)
            receiveHook?.invoke(payload, HEADER, len)
            raf.write(payload, HEADER, len)
            live.currentFile = item.path
            live.progress(index, offset + len)
        } catch (e: IOException) {
            val noSpace = (e.message ?: "").contains("space", ignoreCase = true) || files.freeSpace() < len
            if (noSpace) failBoth(live, link, "storage", "Ran out of storage while receiving ${item.path}")
            else failBoth(live, link, "save", "Could not write ${item.path}: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ receiver

    private fun onOffer(link: PeerLink, id: String, msg: JsonObject) {
        if (!id.matches(Regex("[0-9a-f]{32}"))) return
        val existing = lives[id]
        if (existing != null) {
            if (existing.m.peerId != link.peerId || existing.m.direction != Direction.RECEIVE) return
            when {
                existing.m.state == TransferState.COMPLETED -> link.sendControl("xf_complete") { put("id", id) }
                existing.m.state == TransferState.CANCELLED -> link.sendControl("xf_cancel") { put("id", id); put("reason", "user") }
                existing.m.state == TransferState.DECLINED -> link.sendControl("xf_decline") { put("id", id); put("reason", "user") }
                existing.m.state == TransferState.INCOMING -> Unit // Still waiting for the user here.
                existing.m.state == TransferState.PAUSED -> link.sendControl("xf_pause") { put("id", id) }
                existing.m.state == TransferState.FAILED -> {
                    // The sender retries a failed transfer: continue from the verified files and parts.
                    existing.retries.clear()
                    reopen(existing, TransferState.INTERRUPTED, null)
                    sendAccept(existing, link)
                }
                existing.m.accepted -> {
                    update(existing) { it.copy(error = null) }
                    sendAccept(existing, link) // Resume without asking again.
                }
            }
            return
        }
        val raw = msg["items"]?.jsonArray ?: return
        if (raw.size > MAX_ITEMS) {
            link.sendControl("xf_decline") { put("id", id); put("reason", "too_many") }
            return
        }
        // The user's choice for this device: blocked declines, allowed accepts, ask (the default) waits for them.
        val access = link.access(xo.core.service.Feature.FILES)
        if (access == xo.core.service.Access.BLOCKED || (access == xo.core.service.Access.ALLOWED && !link.request(xo.core.service.Feature.FILES))) {
            log("Declined files from ${link.peerName}: not allowed on this device")
            link.sendControl("xf_decline") { put("id", id); put("reason", "not_allowed") }
            return
        }
        val used = HashSet<String>()
        val items = raw.map { e ->
            val o = e.jsonObject
            var path = FileNames.safeRelativePath(o["p"]?.jsonPrimitive?.contentOrNull ?: "file")
            val size = o["s"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0) ?: 0
            var n = 0
            val base = path
            while (!used.add(path.lowercase())) path = FileNames.numbered(base, ++n)
            TransferItem(path = path, size = size)
        }
        val isFolder = msg["folder"]?.jsonPrimitive?.booleanOrNull ?: false
        val title = FileNames.safeName(msg["title"]?.jsonPrimitive?.contentOrNull ?: items.first().path)
        val m = TransferManifest(
            id = id, peerId = link.peerId, peerName = link.peerName, direction = Direction.RECEIVE,
            title = title, isFolder = isFolder, items = items, createdAt = now(), state = TransferState.INCOMING,
        )
        val live = Live(m)
        lives[id] = live
        save(live)
        log("Incoming \"$title\" from ${link.peerName}: ${items.size} files, ${formatBytes(m.totalBytes)}")
        _events.tryEmit(TransferEvent.Incoming(id, link.peerName, title, items.size, m.totalBytes))
        publish(force = true)
        if (access == xo.core.service.Access.ALLOWED) accept(id) // Files from this device are always welcome.
    }

    private fun sendAccept(live: Live, link: PeerLink) {
        closeWriter(live)
        live.run = Crypto.random(4).let { ByteBuffer.wrap(it).int }
        val offsets = live.m.items.mapIndexed { i, item -> if (item.done) -1L else partLength(live, i) }
        live.resetProgress(offsets)
        update(live) { it.copy(state = TransferState.ACTIVE, error = null) }
        link.sendControl("xf_accept") {
            put("id", live.m.id)
            put("run", live.run)
            putJsonArray("offsets") { offsets.forEach { add(it) } }
        }
        publish(force = true)
    }

    private fun onItemDone(link: PeerLink, live: Live, msg: JsonObject) {
        if (live.m.direction != Direction.RECEIVE || live.m.state != TransferState.ACTIVE) return
        if (msg["run"]?.jsonPrimitive?.intOrNull != live.run) return
        val index = msg["i"]?.jsonPrimitive?.intOrNull ?: return
        val expected = msg["sha"]?.jsonPrimitive?.contentOrNull ?: return
        val item = live.m.items.getOrNull(index)?.takeIf { !it.done } ?: return
        closeWriter(live)
        // Hashing a large file takes a while: never on the connection's reader thread.
        verifier.execute {
            val part = partFile(live, index)
            if (!part.exists() && item.size == 0L) part.parentFile.mkdirs().also { part.createNewFile() }
            val actual = if (part.exists() && part.length() == item.size) sha256(part) else null
            if (actual == null || actual != expected) {
                part.delete()
                val tries = live.retries.merge(index, 1, Int::plus) ?: 1
                log("Integrity check failed for ${item.path} (attempt $tries)")
                if (tries > MAX_RETRIES) failBoth(live, link, "integrity", "${item.path} failed its SHA-256 check $tries times")
                else link.sendControl("xf_bad") { put("id", live.m.id); put("i", index) }
                return@execute
            }
            val savedAs = try {
                files.deliver(part, if (live.m.isFolder) live.m.folderName else null, item.path)
            } catch (e: Exception) {
                failBoth(live, link, "save", "Could not save ${item.path}: ${e.message}")
                return@execute
            }
            update(live) { m -> m.copy(items = m.items.toMutableList().also { it[index] = item.copy(done = true, savedAs = savedAs) }) }
            link.sendControl("xf_ok") { put("id", live.m.id); put("i", index) }
            if (live.m.items.all { it.done }) {
                link.sendControl("xf_complete") { put("id", live.m.id) }
                finish(live, TransferState.COMPLETED, null)
            } else publish(force = true)
        }
    }

    // ------------------------------------------------------------------ sender

    private fun sendOffer(live: Live, link: PeerLink) {
        link.sendControl("xf_offer") {
            put("id", live.m.id)
            put("title", live.m.title)
            put("folder", live.m.isFolder)
            putJsonArray("items") {
                live.m.items.forEach { item -> addJsonObject { put("p", item.path); put("s", item.size) } }
            }
        }
    }

    private fun onAccept(link: PeerLink, live: Live, msg: JsonObject) {
        if (live.m.direction != Direction.SEND || live.m.state.finished) return
        val run = msg["run"]?.jsonPrimitive?.intOrNull ?: return
        val offsets = msg["offsets"]?.jsonArray?.map { it.jsonPrimitive.longOrNull ?: 0L } ?: return
        if (offsets.size != live.m.items.size) return
        live.stop = true // Stop an older run, if one is still going.
        live.pending.clear()
        update(live) { m ->
            m.copy(
                accepted = true, error = null, state = TransferState.QUEUED,
                items = m.items.mapIndexed { i, item -> if (offsets[i] < 0) item.copy(done = true) else item },
            )
        }
        offsets.forEachIndexed { i, off -> if (off >= 0) live.pending.add(i to off.coerceIn(0, live.m.items[i].size)) }
        live.resetProgress(offsets)
        live.run = run
        startSending(live, link)
    }

    private fun startSending(live: Live, link: PeerLink) {
        val run = live.run
        val executor = senders.getOrPut(live.m.peerId) {
            Executors.newSingleThreadExecutor { r -> Thread(r, "xo-send-${live.m.peerId.take(4)}").apply { isDaemon = true } }
        }
        executor.execute { sendLoop(live, link, run) }
        publish(force = true)
    }

    private fun sendLoop(live: Live, link: PeerLink, run: Int) {
        if (live.run != run || live.m.state != TransferState.QUEUED && live.m.state != TransferState.ACTIVE) return
        live.stop = false
        update(live) { it.copy(state = TransferState.ACTIVE) }
        publish(force = true)
        while (true) {
            if (live.stop || live.run != run || !link.isOpen) return
            val (index, offset) = live.pending.poll() ?: break
            if (!sendItem(live, link, run, index, offset)) return
        }
    }

    /** Streams one file from [offset]. False if stopped (the remainder is queued again). */
    private fun sendItem(live: Live, link: PeerLink, run: Int, index: Int, offset: Long): Boolean {
        val item = live.m.items[index]
        val src = item.source ?: return false
        live.currentFile = item.path
        val digest = MessageDigest.getInstance("SHA-256")
        val idBytes = live.m.id.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        try {
            if (offset > 0) {
                // Hash what the receiver already has, so the final check covers the whole file.
                files.openSource(src, 0).use { input ->
                    val buf = ByteArray(CHUNK)
                    var left = offset
                    while (left > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) throw IOException("${item.path} became shorter while sending")
                        digest.update(buf, 0, n)
                        left -= n
                    }
                }
            }
            var pos = offset
            files.openSource(src, offset).use { input ->
                val frame = ByteArray(HEADER + CHUNK)
                while (pos < item.size) {
                    if (live.stop || live.run != run || !link.isOpen) {
                        // Only the current run may queue the remainder; a newer run has its own offsets.
                        if (live.run == run) live.pending.addFirst(index to pos)
                        return false
                    }
                    val want = minOf(CHUNK.toLong(), item.size - pos).toInt()
                    var got = 0
                    while (got < want) {
                        val n = input.read(frame, HEADER + got, want - got)
                        if (n < 0) throw IOException("${item.path} became shorter while sending")
                        got += n
                    }
                    digest.update(frame, HEADER, got)
                    ByteBuffer.wrap(frame, 0, HEADER).put(idBytes).putInt(run).putInt(index).putLong(pos)
                    val payload = if (got == CHUNK) frame else frame.copyOf(HEADER + got)
                    if (!link.sendData(payload)) {
                        if (live.run == run) live.pending.addFirst(index to pos)
                        return false
                    }
                    pos += got
                    live.progress(index, pos)
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            link.sendControl("xf_done") { put("id", live.m.id); put("run", run); put("i", index); put("sha", sha) }
            return true
        } catch (e: IOException) {
            val msg = "Could not read ${item.path}: ${e.message}"
            link.sendControl("xf_cancel") { put("id", live.m.id); put("reason", "source"); put("error", msg) }
            finish(live, TransferState.FAILED, msg)
            return false
        }
    }

    private fun onItemOk(live: Live, msg: JsonObject) {
        if (live.m.direction != Direction.SEND) return
        val index = msg["i"]?.jsonPrimitive?.intOrNull ?: return
        val item = live.m.items.getOrNull(index) ?: return
        update(live) { m -> m.copy(items = m.items.toMutableList().also { it[index] = item.copy(done = true) }) }
        publish()
    }

    private fun onItemBad(link: PeerLink, live: Live, msg: JsonObject) {
        if (live.m.direction != Direction.SEND || live.m.state.finished) return
        val index = msg["i"]?.jsonPrimitive?.intOrNull ?: return
        if (index !in live.m.items.indices) return
        log("${live.m.peerName} reported a corrupted copy of ${live.m.items[index].path}; sending it again")
        live.pending.add(index to 0L)
        live.progress(index, 0)
        if (live.m.state == TransferState.ACTIVE || live.m.state == TransferState.QUEUED) {
            update(live) { it.copy(state = TransferState.QUEUED) }
            startSending(live, link)
        }
    }

    // ------------------------------------------------------------------ shared helpers

    private fun pauseLocally(live: Live, why: String) {
        live.stop = true
        closeWriter(live)
        update(live) { it.copy(state = TransferState.PAUSED, error = why) }
        publish(force = true)
    }

    /** Stops the transfer on both devices because of a problem here. */
    private fun failBoth(live: Live, link: PeerLink, reason: String, message: String) {
        link.sendControl("xf_cancel") { put("id", live.m.id); put("reason", reason); put("error", message) }
        finish(live, TransferState.FAILED, message)
    }

    private fun finish(live: Live, state: TransferState, error: String?) {
        synchronized(live) {
            if (live.m.state.finished) return
            live.stop = true
            closeWriter(live)
            live.m = live.m.copy(state = state, error = error, finishedAt = now())
        }
        val m = live.m
        val savedTo = if (m.direction == Direction.RECEIVE) savedToLabel(m) else null
        runCatching {
            history.add(
                HistoryEntry(
                    id = m.id, peerId = m.peerId, peerName = m.peerName, direction = m.direction, title = m.title,
                    fileCount = m.items.size, totalBytes = m.totalBytes, state = state,
                    startedAt = m.createdAt, finishedAt = m.finishedAt ?: now(), savedTo = savedTo, error = error,
                ),
            )
        }.onFailure { log("Could not record history: ${it.message}") }
        if (state == TransferState.FAILED) save(live) // Kept (with any parts) so a retry continues where it stopped.
        else manifestFile(m.id).delete()
        if (m.direction == Direction.RECEIVE && state != TransferState.FAILED) deleteParts(live)
        log("\"${m.title}\" ${state.name.lowercase()}${error?.let { ": $it" } ?: ""}")
        _events.tryEmit(TransferEvent.Finished(m.id, m.peerName, m.title, m.direction, state, error))
        publish(force = true)
    }

    private fun markAllDone(live: Live) = update(live) { m -> m.copy(items = m.items.map { it.copy(done = true) }) }

    private fun savedToLabel(m: TransferManifest): String {
        val dest = files.destinationLabel()
        return when {
            m.isFolder && m.folderName != null -> "$dest${File.separator}${m.folderName}"
            m.items.size == 1 -> m.items[0].savedAs ?: dest
            else -> dest
        }
    }

    /** Brings a FAILED transfer back to life (retry). [update] refuses to touch finished ones. */
    private fun reopen(live: Live, state: TransferState, error: String?) {
        synchronized(live) {
            live.m = live.m.copy(state = state, error = error, finishedAt = null)
        }
        save(live)
        publish(force = true)
    }

    private fun update(live: Live, change: (TransferManifest) -> TransferManifest) {
        synchronized(live) {
            if (live.m.state.finished) return
            live.m = change(live.m)
        }
        save(live)
        publish(force = true)
    }

    private fun partFile(live: Live, index: Int) = File(files.partsDir, "${live.m.id}-$index.part")

    private fun partLength(live: Live, index: Int): Long = partFile(live, index).let { if (it.exists()) it.length() else 0L }

    private fun writerFor(live: Live, index: Int): RandomAccessFile {
        val cur = live.writer
        if (cur != null && live.writerIndex == index) return cur
        closeWriter(live)
        files.partsDir.mkdirs()
        return RandomAccessFile(partFile(live, index), "rw").also {
            live.writer = it
            live.writerIndex = index
        }
    }

    private fun closeWriter(live: Live) {
        runCatching { live.writer?.close() }
        live.writer = null
        live.writerIndex = -1
    }

    private fun deleteParts(live: Live) {
        live.m.items.indices.forEach { partFile(live, it).delete() }
    }

    private fun manifestFile(id: String) = File(dir, "$id.json")

    private fun save(live: Live) {
        val m = live.m
        if (m.state.finished && m.state != TransferState.FAILED) return
        runCatching {
            val f = manifestFile(m.id)
            val text = json.encodeToString(TransferManifest.serializer(), m)
            if (store != null) {
                store.writeText(f, text)
            } else {
                val tmp = File(dir, "${m.id}.tmp")
                tmp.writeText(text)
                java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure { log("Could not save transfer state: ${it.message}") }
    }

    private fun loadSaved() {
        val known = HashSet<String>()
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            val m = runCatching { json.decodeFromString(TransferManifest.serializer(), (if (store != null) store.readText(f) else f.readText())!!) }.getOrNull()
            if (m == null) {
                f.delete()
                return@forEach
            }
            known += m.id
            val restored = when (m.state) {
                // The app was closed mid-transfer: it continues when the device reconnects.
                TransferState.ACTIVE, TransferState.QUEUED, TransferState.OFFERED ->
                    m.copy(state = TransferState.INTERRUPTED, error = "Continues when ${m.peerName} reconnects")
                else -> m
            }
            lives[m.id] = Live(restored).also { l -> l.resetProgress(restored.items.mapIndexed { i, it -> if (it.done) -1L else partLength(l, i) }) }
        }
        // Part files whose transfer no longer exists are leftovers: remove them.
        files.partsDir.listFiles { f -> f.name.endsWith(".part") }?.forEach { f ->
            if (f.name.substringBefore('-') !in known) f.delete()
        }
    }

    private fun publish(force: Boolean = false) {
        val t = now()
        if (!force && t - lastPublish < 200) return
        lastPublish = t
        _transfers.value = lives.values.map { it.view() }.sortedByDescending { it.createdAt }
    }

    private fun log(msg: String) = logger("[transfer] $msg")

    private fun now() = System.currentTimeMillis()

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(CHUNK)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    /** Runtime state of one transfer next to its persisted manifest. */
    private inner class Live(@Volatile var m: TransferManifest) {
        @Volatile var run = 0
        @Volatile var stop = false
        @Volatile var currentFile: String? = null
        @Volatile var writer: RandomAccessFile? = null
        @Volatile var writerIndex = -1
        val pending = ConcurrentLinkedDeque<Pair<Int, Long>>()
        val retries = ConcurrentHashMap<Int, Int>()
        /** Bytes present per file (sent or written); summed for the progress bar. */
        private val itemBytes = ConcurrentHashMap<Int, Long>()
        private val samples = ConcurrentLinkedDeque<Pair<Long, Long>>()
        private val moved = AtomicLong()

        fun resetProgress(offsets: List<Long>) {
            itemBytes.clear()
            offsets.forEachIndexed { i, off -> itemBytes[i] = if (off < 0) m.items[i].size else off }
        }

        fun progress(index: Int, bytes: Long) {
            val before = itemBytes.put(index, bytes) ?: 0L
            if (bytes > before) {
                val total = moved.addAndGet(bytes - before)
                samples.addLast(now() to total)
            }
            publish()
        }

        fun doneBytes(): Long = m.items.indices.sumOf { i -> if (m.items[i].done) m.items[i].size else (itemBytes[i] ?: 0L) }

        fun speed(): Long? {
            if (m.state != TransferState.ACTIVE) return null
            val t = now()
            while (samples.size > 1 && t - samples.first.first > 3_000) samples.pollFirst()
            val first = samples.peekFirst() ?: return null
            val last = samples.peekLast() ?: return null
            if (t - last.first > 2_000) return 0
            val dt = last.first - first.first
            return if (dt < 250) null else (last.second - first.second) * 1000 / dt
        }

        fun view(): TransferView {
            val mm = m
            return TransferView(
                id = mm.id, peerId = mm.peerId, peerName = mm.peerName, direction = mm.direction,
                title = mm.title, isFolder = mm.isFolder, fileCount = mm.items.size,
                filesDone = mm.items.count { it.done }, totalBytes = mm.totalBytes,
                doneBytes = if (mm.state == TransferState.COMPLETED) mm.totalBytes else doneBytes().coerceAtMost(mm.totalBytes),
                speedBps = speed(), state = mm.state, error = mm.error,
                currentFile = if (mm.state == TransferState.ACTIVE) currentFile else null,
                createdAt = mm.createdAt, finishedAt = mm.finishedAt,
                savedTo = if (mm.direction == Direction.RECEIVE && (mm.accepted || mm.state.finished)) savedToLabel(mm) else null,
            )
        }
    }

    /** Test hook: sees (and may damage) received bytes just before they are written to disk. */
    @Volatile internal var receiveHook: ((buf: ByteArray, off: Int, len: Int) -> Unit)? = null

    companion object {
        const val CHUNK = 256 * 1024
        private const val HEADER = 16 + 4 + 4 + 8
        private const val MAX_RETRIES = 2
        private const val MAX_ITEMS = 100_000
        /** Kept free beyond the transfer itself, so a transfer never fills the device completely. */
        private const val SPACE_MARGIN = 64L * 1024 * 1024
    }
}
