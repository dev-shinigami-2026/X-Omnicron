package xo.core.identity

import xo.core.crypto.Crypto
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec

/**
 * The long-term identity of this device. The private key never leaves the
 * implementation: Android keeps it inside the Android Keystore, desktop keeps it
 * in an owner-only file in the user's profile.
 */
interface DeviceIdentity {
    /** X.509 SubjectPublicKeyInfo encoding of the P-256 identity key. */
    val publicKey: ByteArray

    /** SHA256withECDSA signature over [data]. */
    fun sign(data: ByteArray): ByteArray
}

val DeviceIdentity.deviceId: String get() = Crypto.deviceId(publicKey)

/**
 * File-backed identity used on desktop platforms. With a [store], the private key is kept
 * encrypted (and a plain key from an earlier version is encrypted on first start).
 */
class FileIdentity(dir: File, private val store: xo.core.security.SecureStore? = null) : DeviceIdentity {
    private val privateKey: PrivateKey
    override val publicKey: ByteArray

    init {
        dir.mkdirs()
        val keyFile = File(dir, "identity.key")
        val pubFile = File(dir, "identity.pub")
        val existing = if (keyFile.exists() && pubFile.exists()) (store?.readBytes(keyFile) ?: keyFile.takeIf { store == null }?.readBytes()) else null
        if (existing != null) {
            privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(existing))
            publicKey = pubFile.readBytes()
        } else {
            val kp = Crypto.generateEcKeyPair()
            if (store != null) store.writeBytes(keyFile, kp.private.encoded) else writeOwnerOnly(keyFile.toPath(), kp.private.encoded)
            pubFile.writeBytes(kp.public.encoded)
            privateKey = kp.private
            publicKey = kp.public.encoded
        }
    }

    override fun sign(data: ByteArray): ByteArray = Crypto.sign(privateKey, data)

    companion object {
        /** Creates the file, restricts it to the current user, then writes the secret into it. */
        fun writeOwnerOnly(path: Path, bytes: ByteArray) {
            Files.deleteIfExists(path)
            Files.createFile(path)
            try {
                val acl = Files.getFileAttributeView(path, AclFileAttributeView::class.java)
                if (acl != null) {
                    val entry = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(acl.owner)
                        .setPermissions(AclEntryPermission.values().toSet())
                        .build()
                    acl.acl = listOf(entry)
                } else {
                    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
                }
            } catch (_: Exception) {
                // Best effort: the file still lives inside the user's private profile directory.
            }
            Files.write(path, bytes)
        }
    }
}
