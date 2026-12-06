package xo.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import xo.core.identity.DeviceIdentity
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Device identity held in the Android Keystore. The private key is generated inside the
 * Keystore (hardware-backed where the device supports it) and can never be exported.
 */
class KeystoreIdentity : DeviceIdentity {
    private val alias = "xomnicron_identity_v1"
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    init {
        if (!keyStore.containsAlias(alias)) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            kpg.initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            kpg.generateKeyPair()
        }
    }

    override val publicKey: ByteArray = keyStore.getCertificate(alias).publicKey.encoded

    override fun sign(data: ByteArray): ByteArray {
        val key = keyStore.getKey(alias, null) as PrivateKey
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }
    }
}
