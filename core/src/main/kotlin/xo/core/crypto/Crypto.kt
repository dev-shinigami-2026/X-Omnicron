package xo.core.crypto

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic primitives used by X Omnicron. Everything here is provided by the
 * platform JCA (available on desktop JVMs and Android) so no network or native
 * dependency is required.
 *
 * - Identity keys: ECDSA P-256 (SHA256withECDSA)
 * - Key agreement: ephemeral ECDH P-256 (forward secrecy per connection)
 * - Key derivation: HKDF-SHA256
 * - Transport encryption: AES-256-GCM (see SecureChannel)
 */
object Crypto {
    private val rng = SecureRandom()

    fun random(size: Int): ByteArray = ByteArray(size).also { rng.nextBytes(it) }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray = hmacSha256(salt, ikm)

    fun hkdfExpand(prk: ByteArray, info: String, length: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var t = ByteArray(0)
        var i = 1
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        while (out.size() < length) {
            t = hmacSha256(prk, t + infoBytes + byteArrayOf(i.toByte()))
            out.write(t)
            i++
        }
        return out.toByteArray().copyOf(length)
    }

    fun generateEcKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"), rng)
            generateKeyPair()
        }

    /** Decodes an X.509 SubjectPublicKeyInfo and insists on a 256-bit EC key. */
    fun decodePublicKey(x509: ByteArray): PublicKey {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(x509))
        require(key is ECPublicKey && key.params.curve.field.fieldSize == 256) { "Unsupported key type" }
        return key
    }

    fun ecdh(privateKey: PrivateKey, publicKey: PublicKey): ByteArray =
        KeyAgreement.getInstance("ECDH").run {
            init(privateKey)
            doPhase(publicKey, true)
            generateSecret()
        }

    fun sign(privateKey: PrivateKey, data: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(data)
            sign()
        }

    fun verify(publicKeyX509: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(decodePublicKey(publicKeyX509))
            update(data)
            verify(signature)
        }
    } catch (e: Exception) {
        false
    }

    /**
     * A device's ID is derived from its identity public key, so it cannot be claimed
     * by another device without that device's private key.
     */
    fun deviceId(publicKeyX509: ByteArray): String =
        sha256(publicKeyX509).copyOf(8)
            .joinToString("") { "%02X".format(it) }
            .chunked(4)
            .joinToString("-")

    fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)
}
