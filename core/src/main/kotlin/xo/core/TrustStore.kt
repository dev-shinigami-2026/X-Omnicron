package xo.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xo.core.crypto.Crypto
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class TrustedDevice(
    val id: String,
    /** Base64 X.509 identity public key, pinned at pairing time. */
    val publicKey: String,
    val name: String,
    val os: String,
    val alias: String? = null,
    val pairedAt: Long,
    val lastSeen: Long = 0,
    val lastHost: String? = null,
    val lastPort: Int = 0,
    /** Features this device may use here (see [xo.core.service.Feature]). Empty after pairing. */
    val permissions: Set<String> = emptySet(),
)

/** Persistent list of paired devices. All writes are atomic (temp file + rename). */
class TrustStore(private val file: File) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
    private val map = LinkedHashMap<String, TrustedDevice>()

    init {
        load()
    }

    @Synchronized fun all(): List<TrustedDevice> = map.values.toList()
    @Synchronized fun get(id: String): TrustedDevice? = map[id]

    /** True only if [id] is paired AND its pinned key matches [publicKeyB64]. */
    @Synchronized fun isTrusted(id: String, publicKeyB64: String): Boolean = map[id]?.publicKey == publicKeyB64

    @Synchronized fun put(device: TrustedDevice) {
        map[device.id] = device
        save()
    }

    @Synchronized fun update(id: String, change: (TrustedDevice) -> TrustedDevice) {
        val current = map[id] ?: return
        map[id] = change(current)
        save()
    }

    @Synchronized fun remove(id: String): Boolean {
        val removed = map.remove(id) != null
        if (removed) save()
        return removed
    }

    private fun load() {
        if (!file.exists()) return
        try {
            json.decodeFromString<List<TrustedDevice>>(file.readText()).forEach { d ->
                // Never trust an entry whose ID doesn't match its pinned key.
                if (runCatching { Crypto.deviceId(Crypto.unb64(d.publicKey)) == d.id }.getOrDefault(false)) map[d.id] = d
            }
        } catch (e: Exception) {
            file.renameTo(File(file.path + ".corrupt-" + System.currentTimeMillis()))
        }
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(map.values.toList()))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
