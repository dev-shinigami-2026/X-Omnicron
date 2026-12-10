package xo.core.security

import xo.core.identity.FileIdentity
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encryption for everything X Omnicron keeps on disk: keys, trusted devices, settings, the
 * connection history and transfer records.
 *
 * One random 256-bit data key per data folder encrypts each file with AES-256-GCM (a fresh
 * 96-bit nonce per write; the file's name is authenticated with it, so files can't be swapped
 * or edited unnoticed). The data key itself is sealed by the platform's key store: Windows DPAPI
 * (bound to the user's Windows account) or the Android Keystore (bound to the device). Where
 * there is none (macOS and Linux for now), the data key sits in an owner-only file, which keeps
 * single copied files unreadable but does not protect against someone who can read the whole
 * folder as this user.
 *
 * Files written by earlier versions are plain; they're read as they are and rewritten
 * encrypted at once.
 */
class SecureStore private constructor(private val key: SecretKey, /** What protects the data key, for the UI. */ val protection: String, val platformProtected: Boolean) {
    private val random = SecureRandom()

    /** AES-256-GCM: MAGIC, 12-byte nonce, ciphertext and 16-byte tag. [context] is authenticated. */
    fun encrypt(plain: ByteArray, context: String): ByteArray {
        val nonce = ByteArray(12).also(random::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        c.updateAAD(context.toByteArray())
        return MAGIC + nonce + c.doFinal(plain)
    }

    /** Throws if [data] isn't from [encrypt] with the same key and [context], or was changed. */
    fun decrypt(data: ByteArray, context: String): ByteArray {
        require(isEncrypted(data)) { "Not encrypted" }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, MAGIC.size, 12))
        c.updateAAD(context.toByteArray())
        return c.doFinal(data, MAGIC.size + 12, data.size - MAGIC.size - 12)
    }

    /**
     * A file's contents, decrypted. Null if it doesn't exist or can't be decrypted (then it's
     * moved aside as *.unreadable, never deleted). A plain file from an earlier version is
     * returned as is and rewritten encrypted.
     */
    fun readBytes(file: File): ByteArray? {
        if (!file.isFile) return null
        val raw = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (!isEncrypted(raw)) {
            runCatching { writeBytes(file, raw) }
            return raw
        }
        return try {
            decrypt(raw, file.name)
        } catch (e: Exception) {
            file.renameTo(File(file.path + ".unreadable-" + System.currentTimeMillis()))
            null
        }
    }

    fun readText(file: File): String? = readBytes(file)?.toString(Charsets.UTF_8)

    /** Encrypts and replaces [file] atomically (a crash leaves the old or the new file, never half). */
    fun writeBytes(file: File, plain: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        FileIdentity.writeOwnerOnly(tmp.toPath(), encrypt(plain, file.name))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun writeText(file: File, text: String) = writeBytes(file, text.toByteArray(Charsets.UTF_8))

    /** One encrypted text field (a database column, a log line): "xe1:" + Base64. */
    fun seal(text: String, context: String = FIELD): String = FIELD_PREFIX + Base64.getEncoder().encodeToString(encrypt(text.toByteArray(), context))

    /** The reverse of [seal]. Text from an earlier version (no prefix) is returned as is; null if it can't be decrypted. */
    fun open(text: String, context: String = FIELD): String? {
        if (!isSealed(text)) return text
        return runCatching { decrypt(Base64.getDecoder().decode(text.substring(FIELD_PREFIX.length)), context).toString(Charsets.UTF_8) }.getOrNull()
    }

    companion object {
        private val MAGIC = "XOE1".toByteArray()
        private const val FIELD = "field"
        private const val FIELD_PREFIX = "xe1:"
        private const val KEY_FILE = "storage.key"
        private const val SEALED: Byte = 1
        private const val PLAIN: Byte = 0
        private val open = HashMap<String, SecureStore>()

        fun isEncrypted(data: ByteArray) = data.size >= MAGIC.size + 12 + 16 && MAGIC.indices.all { data[it] == MAGIC[it] }
        fun isSealed(text: String?) = text?.startsWith(FIELD_PREFIX) == true

        /**
         * The store for [dir], creating its data key on first use. The same folder always gets
         * the same store, whichever part of the app opens it first.
         */
        @Synchronized
        fun open(dir: File, protector: DataProtector?, logger: (String) -> Unit = {}): SecureStore {
            val path = dir.canonicalPath
            open[path]?.let { return it }
            dir.mkdirs()
            val f = File(dir, KEY_FILE)
            val key = loadKey(f, protector, logger) ?: newKey(f, protector)
            val store = SecureStore(
                SecretKeySpec(key, "AES"),
                protector?.takeIf { runCatching { isSealedKey(f) }.getOrDefault(false) }?.label ?: "an owner-only key file",
                platformProtected = runCatching { isSealedKey(f) }.getOrDefault(false),
            )
            key.fill(0)
            open[path] = store
            return store
        }

        /** Tests: behave as a fresh start of the app would for [dir]. */
        @Synchronized
        internal fun forget(dir: File) { open.remove(dir.canonicalPath) }

        private fun isSealedKey(f: File) = f.readBytes().firstOrNull() == SEALED

        private fun loadKey(f: File, protector: DataProtector?, logger: (String) -> Unit): ByteArray? {
            if (!f.isFile) return null
            return try {
                val raw = f.readBytes()
                val body = raw.copyOfRange(1, raw.size)
                when (raw[0]) {
                    SEALED -> requireNotNull(protector) { "sealed by a key store that isn't available" }.unprotect(body)
                    else -> body.also {
                        // A key store became available: seal the key with it from now on.
                        if (protector != null) runCatching { writeKey(f, it, protector) }
                    }
                }.also { require(it.size == 32) { "wrong key size" } }
            } catch (e: Exception) {
                // E.g. a Windows profile restored without its DPAPI keys: start over, keep the old key aside.
                logger("[storage] The storage key can't be opened (${e.message}); starting with a new one")
                f.renameTo(File(f.path + ".unreadable-" + System.currentTimeMillis()))
                null
            }
        }

        private fun newKey(f: File, protector: DataProtector?): ByteArray {
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            writeKey(f, key, protector)
            return key
        }

        private fun writeKey(f: File, key: ByteArray, protector: DataProtector?) {
            val sealed = protector?.let { p -> runCatching { p.protect(key) }.getOrNull() }
            val bytes = if (sealed != null) byteArrayOf(SEALED) + sealed else byteArrayOf(PLAIN) + key
            val tmp = File(f.path + ".tmp")
            FileIdentity.writeOwnerOnly(tmp.toPath(), bytes)
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
