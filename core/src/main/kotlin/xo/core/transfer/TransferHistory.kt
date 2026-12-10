package xo.core.transfer

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Local record of finished transfers. Never leaves the device. */
interface TransferHistory {
    fun add(entry: HistoryEntry)
    fun recent(limit: Int = 200): List<HistoryEntry>
    fun clear()
}

/** Simple JSON-file history (used by tests and as a fallback when SQLite is unavailable). */
class JsonTransferHistory(private val file: File) : TransferHistory {
    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(HistoryEntry.serializer())

    @Synchronized
    override fun add(entry: HistoryEntry) {
        val all = (listOf(entry) + load().filter { it.id != entry.id }).take(1_000)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(ser, all))
        java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    @Synchronized
    override fun recent(limit: Int): List<HistoryEntry> = load().take(limit)

    @Synchronized
    override fun clear() {
        file.delete()
    }

    private fun load(): List<HistoryEntry> = try {
        if (file.exists()) json.decodeFromString(ser, file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}

/** For storage: who, what and where encrypted with [store]. Times, sizes and outcome stay readable for sorting. */
fun HistoryEntry.sealedWith(store: xo.core.security.SecureStore?): HistoryEntry = if (store == null) this else copy(
    peerId = store.seal(peerId), peerName = store.seal(peerName), title = store.seal(title),
    savedTo = savedTo?.let { store.seal(it) }, error = error?.let { store.seal(it) },
)

/** The reverse of [sealedWith]. Entries from earlier versions (plain) come back unchanged. */
fun HistoryEntry.openedWith(store: xo.core.security.SecureStore?): HistoryEntry = if (store == null) this else copy(
    peerId = store.open(peerId) ?: "", peerName = store.open(peerName) ?: "Unknown device", title = store.open(title) ?: "(can't be decrypted)",
    savedTo = savedTo?.let { store.open(it) }, error = error?.let { store.open(it) },
)
