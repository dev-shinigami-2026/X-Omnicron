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
    /** The user's choice per feature (an [Access] name). Features missing here: see [accessOf]. */
    val access: Map<String, String> = emptyMap(),
    /** Details the device shared about itself (model, screen...), when it chose to share them. */
    val details: DeviceDetails? = null,
    /** When the user last changed a permission. */
    val permissionsChangedAt: Long? = null,
    /** A web browser using the web viewer (it connects here; this device never connects to it). */
    val browser: Boolean = false,
) {
    /** The effective choice for [feature], with older lists ([permissions]) and defaults filled in. */
    fun accessOf(feature: String): xo.core.service.Access {
        xo.core.service.Access.of(access[feature])?.let { return it }
        if (feature in permissions) return xo.core.service.Access.ALLOWED
        // The keyboard used to be part of remote control: keep what the user chose then.
        if (feature == xo.core.service.Feature.KEYBOARD) return accessOf(xo.core.service.Feature.REMOTE_CONTROL)
        return xo.core.service.Feature.default(feature)
    }
}

/** Persistent list of paired devices. All writes are atomic (temp file + rename). */
class TrustStore(private val file: File, private val store: xo.core.security.SecureStore? = null) {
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
            val text = if (store != null) store.readText(file) ?: return else file.readText()
            json.decodeFromString<List<TrustedDevice>>(text).forEach { d ->
                // Never trust an entry whose ID doesn't match its pinned key.
                if (runCatching { Crypto.deviceId(Crypto.unb64(d.publicKey)) == d.id }.getOrDefault(false)) map[d.id] = d
            }
        } catch (e: Exception) {
            file.renameTo(File(file.path + ".corrupt-" + System.currentTimeMillis()))
        }
    }

    private fun save() {
        if (store != null) return store.writeText(file, json.encodeToString(map.values.toList()))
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
