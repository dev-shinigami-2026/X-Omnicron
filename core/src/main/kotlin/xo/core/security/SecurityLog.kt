package xo.core.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xo.core.crypto.Crypto
import java.io.File

/** Kinds of records in the local security log. */
enum class EventKind(val label: String, val alert: Boolean = false) {
    SESSION_START("Connected"),
    SESSION_END("Disconnected"),
    PAIRING_REQUEST("Pairing requested"),
    PAIRED("Paired"),
    PAIRING_DECLINED("Pairing declined"),
    PAIRING_BLOCKED("Pairing blocked", alert = true),
    PASSWORD_OK("Password accepted"),
    PASSWORD_FAILED("Wrong connection password", alert = true),
    LOCKED_OUT("Pairing locked after repeated wrong passwords", alert = true),
    REVOKED("Trust removed"),
    REVOKED_RETURNED("Removed device tried to connect again", alert = true),
    PERMISSION_CHANGED("Permission changed"),
    ACCESS_REQUESTED("Asked for permission"),
    SESSION_SUSPENDED("Session paused"),
    SESSION_RESUMED("Session resumed"),
    DISCONNECT_ALL("Disconnected all devices"),
    PASSWORD_SET("Connection password turned on"),
    PASSWORD_CHANGED("Connection password changed"),
    PASSWORD_REMOVED("Connection password turned off"),
    HISTORY_PRUNED("Old history removed"),
    RENAMED("Device renamed");

    companion object {
        fun of(name: String) = entries.firstOrNull { it.name == name }
    }
}

/**
 * One record. Only facts needed for security and history are kept: never passwords, keys,
 * file contents or clipboard text.
 */
@Serializable
data class SecurityEvent(
    val seq: Long,
    val ts: Long,
    val kind: String,
    val deviceId: String? = null,
    val deviceName: String? = null,
    val os: String? = null,
    val model: String? = null,
    val method: String? = null,
    val sessionId: String? = null,
    val trusted: Boolean? = null,
    val incoming: Boolean? = null,
    val permissions: List<String> = emptyList(),
    val features: List<String> = emptyList(),
    val detail: String? = null,
    /** SHA-256 of the previous record (hex). */
    val prev: String = "",
    /** SHA-256 over prev and this record's content (hex). */
    val hash: String = "",
) {
    val eventKind: EventKind? get() = EventKind.of(kind)
}

/** A connection session put together from its start and end records. */
data class SessionRecord(
    val sessionId: String,
    val deviceId: String,
    val deviceName: String,
    val os: String?,
    val model: String?,
    val method: String?,
    val incoming: Boolean,
    val trusted: Boolean,
    val start: Long,
    /** Null while the session is still open (or if the app stopped without recording its end). */
    val end: Long?,
    val endReason: String?,
    val permissions: List<String>,
    val features: List<String>,
) {
    val durationMs: Long? get() = end?.let { it - start }
}

/**
 * The local, append-only security log: connection sessions, pairing and password results,
 * permission changes and other security events.
 *
 * Tamper evidence: every record carries the hash of the previous one, so editing or removing a
 * record in the middle breaks the chain and [verify] reports where. This is evidence, not
 * protection: someone with this user's file access could rewrite the whole file and every hash,
 * or cut records off the end. Removing old history (retention) starts a new chain whose first
 * record names the hash it continues from.
 */
/** With a [store], each line is encrypted on its own (so records can still be appended). */
class SecurityLog(private val file: File, private val store: SecureStore? = null) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val records = ArrayList<SecurityEvent>()
    private val _events = MutableStateFlow<List<SecurityEvent>>(emptyList())
    /** All records, oldest first. */
    val events: StateFlow<List<SecurityEvent>> = _events.asStateFlow()

    init {
        load()
    }

    @Synchronized
    fun append(
        kind: EventKind,
        deviceId: String? = null,
        deviceName: String? = null,
        os: String? = null,
        model: String? = null,
        method: String? = null,
        sessionId: String? = null,
        trusted: Boolean? = null,
        incoming: Boolean? = null,
        permissions: Collection<String> = emptyList(),
        features: Collection<String> = emptyList(),
        detail: String? = null,
        ts: Long = System.currentTimeMillis(),
    ): SecurityEvent {
        val last = records.lastOrNull()
        val base = SecurityEvent(
            seq = (last?.seq ?: 0) + 1, ts = ts, kind = kind.name,
            deviceId = deviceId, deviceName = deviceName, os = os, model = model, method = method,
            sessionId = sessionId, trusted = trusted, incoming = incoming,
            permissions = permissions.sorted(), features = features.sorted(), detail = detail?.take(300),
            prev = last?.hash ?: "",
        )
        val e = base.copy(hash = hashOf(base))
        records += e
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(line(e) + "\n")
        }
        _events.value = records.toList()
        return e
    }

    /** Sessions, newest first. [live]: session IDs still open right now. */
    fun sessions(live: Set<String> = emptySet()): List<SessionRecord> {
        val all = events.value
        val ends = all.filter { it.kind == EventKind.SESSION_END.name && it.sessionId != null }.associateBy { it.sessionId }
        return all.filter { it.kind == EventKind.SESSION_START.name && it.sessionId != null && it.deviceId != null }.map { s ->
            val end = ends[s.sessionId]
            SessionRecord(
                sessionId = s.sessionId!!,
                deviceId = s.deviceId!!,
                deviceName = end?.deviceName ?: s.deviceName ?: s.deviceId,
                os = s.os, model = end?.model ?: s.model, method = s.method,
                incoming = s.incoming == true, trusted = s.trusted == true,
                start = s.ts,
                end = end?.ts,
                endReason = end?.detail ?: if (s.sessionId in live) null else "Ended without a record (the app stopped)",
                permissions = end?.permissions?.ifEmpty { null } ?: s.permissions,
                features = end?.features ?: emptyList(),
            )
        }.sortedByDescending { it.start }
    }

    data class Verification(val ok: Boolean, val records: Int, val firstBad: Long?, val message: String)

    /** Re-computes the hash chain. */
    @Synchronized
    fun verify(): Verification {
        var prev: String? = null
        for (r in records) {
            if (prev != null && r.prev != prev) return Verification(false, records.size, r.seq, "Record ${r.seq} doesn't follow the one before it")
            if (hashOf(r.copy(hash = "")) != r.hash) return Verification(false, records.size, r.seq, "Record ${r.seq} was changed after it was written")
            prev = r.hash
        }
        return Verification(true, records.size, null, if (records.isEmpty()) "No records yet" else "All ${records.size} records are intact")
    }

    /** Deletes records older than [keepMs]; recorded as a new chain start. */
    @Synchronized
    fun prune(keepMs: Long, now: Long = System.currentTimeMillis()) {
        val cut = now - keepMs
        val removed = records.count { it.ts < cut }
        if (removed == 0) return
        rewrite(records.filter { it.ts >= cut }, "Removed $removed records older than ${keepMs / 86_400_000L} days")
    }

    /** Deletes every record, leaving one that says so. */
    @Synchronized
    fun clear() = rewrite(emptyList(), "History cleared by the user (${records.size} records)")

    private fun rewrite(keep: List<SecurityEvent>, why: String) {
        val anchor = records.lastOrNull { it !in keep }?.hash ?: ""
        val start = SecurityEvent(seq = (records.lastOrNull()?.seq ?: 0) + 1, ts = System.currentTimeMillis(), kind = EventKind.HISTORY_PRUNED.name, detail = why, prev = anchor)
        val first = start.copy(hash = hashOf(start))
        // The kept records are re-chained after the marker so the chain stays verifiable.
        val out = ArrayList<SecurityEvent>()
        out += first
        for (r in keep) {
            val c = r.copy(prev = out.last().hash, hash = "")
            out += c.copy(hash = hashOf(c))
        }
        records.clear()
        records += out
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(out.joinToString("") { line(it) + "\n" })
            file.delete()
            tmp.renameTo(file)
        }
        _events.value = records.toList()
    }

    private fun line(e: SecurityEvent): String = json.encodeToString(e).let { store?.seal(it, file.name) ?: it }

    private fun load() {
        if (!file.isFile) return
        var plain = 0
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            if (!SecureStore.isSealed(line)) plain++
            val text = if (store != null) store.open(line, file.name) else line
            text?.let { runCatching { json.decodeFromString<SecurityEvent>(it) }.getOrNull() }?.let(records::add)
        }
        _events.value = records.toList()
        // Records written by an earlier version: encrypt them now (same records, same chain).
        if (store != null && plain > 0) runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(records.joinToString("") { line(it) + "\n" })
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun hashOf(e: SecurityEvent): String =
        Crypto.sha256(json.encodeToString(e.copy(hash = "")).toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** Retention choices in days (0: keep everything). */
        val RETENTION_DAYS = listOf(30, 90, 365, 0)
    }
}
