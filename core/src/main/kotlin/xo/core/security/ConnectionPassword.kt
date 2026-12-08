package xo.core.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xo.core.crypto.Crypto
import java.io.File
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Protects stored secrets with the platform's own key store (Windows DPAPI, Android Keystore).
 * Without one, data is stored as is, in the app's private folder.
 */
interface DataProtector {
    val label: String
    fun protect(data: ByteArray): ByteArray
    fun unprotect(data: ByteArray): ByteArray
}

@Serializable
internal data class PasswordRecord(
    val salt: String,
    val iterations: Int,
    /** PBKDF2-HMAC-SHA256(password, salt). The password itself is never stored. */
    val verifier: String,
    val setAt: Long,
    val protectedBy: String? = null,
)

/** What a device that wants to pair needs to prove it knows the password. */
data class PasswordChallenge(val salt: ByteArray, val iterations: Int, val nonce: ByteArray)

/**
 * The optional connection password: a device that wants to pair with this one must prove it
 * knows it. The password never leaves the device that types it:
 *
 *  - here: salt, PBKDF2 iteration count and a fresh nonce are sent (inside the encrypted session);
 *  - there: key = PBKDF2(password, salt); proof = HMAC(key, nonce || connection binding);
 *  - here: the proof is checked against the stored verifier in constant time.
 *
 * The binding is derived from the connection's own key exchange, so a proof can't be replayed
 * on another connection. Repeated failures lock pairing out for a growing time.
 *
 * Limitation: the stored verifier is password-equivalent for this protocol. It is salted,
 * slow to brute-force, kept in the app's private folder and, where the platform offers it,
 * encrypted with the platform key store, but anyone who can read it with the user's rights
 * could pair without knowing the password. A PAKE would avoid that; none is available as a
 * reviewed library on both platforms here.
 */
class ConnectionPassword(private val file: File, private val protector: DataProtector? = null) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    @Volatile private var record: PasswordRecord? = load()

    private var failures = 0
    private var lockedUntil = 0L
    private var lockoutMs = FIRST_LOCKOUT_MS

    val enabled: Boolean get() = record != null
    val setAt: Long? get() = record?.setAt
    /** Where the verifier is kept, e.g. "Windows DPAPI" (null without a platform key store). */
    val protectedBy: String? get() = record?.protectedBy

    /** Turns protection on with a new password (or replaces it). */
    fun set(password: CharArray) {
        require(password.size >= MIN_LENGTH) { "Use at least $MIN_LENGTH characters" }
        val salt = Crypto.random(16)
        val key = derive(password, salt, ITERATIONS)
        val stored = protector?.let { runCatching { it.protect(key) }.getOrNull() }
        val r = PasswordRecord(
            salt = Crypto.b64(salt),
            iterations = ITERATIONS,
            verifier = Crypto.b64(stored ?: key),
            setAt = System.currentTimeMillis(),
            protectedBy = if (stored != null) protector?.label else null,
        )
        save(r)
        record = r
        synchronized(this) { failures = 0; lockedUntil = 0; lockoutMs = FIRST_LOCKOUT_MS }
    }

    /** True if [password] is the current one. Checked here, by the owner; doesn't count as a failure. */
    fun matches(password: CharArray): Boolean {
        val r = record ?: return false
        val key = derive(password, Crypto.unb64(r.salt), r.iterations)
        return MessageDigest.isEqual(key, verifier(r))
    }

    /** Turns protection off. */
    fun remove() {
        record = null
        file.delete()
    }

    fun challenge(): PasswordChallenge? = record?.let { PasswordChallenge(Crypto.unb64(it.salt), it.iterations, Crypto.random(16)) }

    /** Milliseconds until another attempt is allowed (0: allowed now). */
    @Synchronized
    fun lockRemainingMs(now: Long = System.currentTimeMillis()): Long = (lockedUntil - now).coerceAtLeast(0)

    sealed class Result {
        object Ok : Result()
        data class Wrong(val attemptsLeft: Int) : Result()
        data class LockedOut(val ms: Long) : Result()
    }

    /** Checks a proof from another device. Failures count towards a lockout. */
    @Synchronized
    fun check(nonce: ByteArray, binding: ByteArray, proof: ByteArray, now: Long = System.currentTimeMillis()): Result {
        val r = record ?: return Result.Ok
        if (now < lockedUntil) return Result.LockedOut(lockedUntil - now)
        val expected = proof(verifier(r), nonce, binding)
        if (MessageDigest.isEqual(expected, proof)) {
            failures = 0
            lockoutMs = FIRST_LOCKOUT_MS
            return Result.Ok
        }
        failures++
        if (failures >= MAX_FAILURES) {
            lockedUntil = now + lockoutMs
            val ms = lockoutMs
            lockoutMs = (lockoutMs * 2).coerceAtMost(MAX_LOCKOUT_MS)
            failures = 0
            return Result.LockedOut(ms)
        }
        return Result.Wrong(MAX_FAILURES - failures)
    }

    private fun verifier(r: PasswordRecord): ByteArray {
        val raw = Crypto.unb64(r.verifier)
        return if (r.protectedBy != null && protector != null) protector.unprotect(raw) else raw
    }

    private fun load(): PasswordRecord? = runCatching {
        if (file.isFile) json.decodeFromString<PasswordRecord>(file.readText()) else null
    }.getOrNull()

    private fun save(r: PasswordRecord) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(r))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        const val MIN_LENGTH = 6
        /** OWASP's 2023 recommendation for PBKDF2-HMAC-SHA256. */
        const val ITERATIONS = 600_000
        const val MAX_FAILURES = 5
        const val FIRST_LOCKOUT_MS = 30_000L
        const val MAX_LOCKOUT_MS = 15 * 60_000L

        fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(password, salt, iterations.coerceIn(10_000, 5_000_000), 256)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        fun proof(key: ByteArray, nonce: ByteArray, binding: ByteArray): ByteArray =
            Crypto.hmacSha256(key, "xo-pw-v1".toByteArray() + nonce + binding)
    }
}
