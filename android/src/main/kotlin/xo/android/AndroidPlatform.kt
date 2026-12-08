package xo.android

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.Display
import xo.core.DeviceDetails
import xo.core.security.DataProtector
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Android Keystore AES-GCM: the key never leaves the phone's secure hardware (where present). */
object KeystoreProtector : DataProtector {
    private const val ALIAS = "xo-secrets"
    override val label = "Android Keystore"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun protect(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return byteArrayOf(c.iv.size.toByte()) + c.iv + c.doFinal(data)
    }

    override fun unprotect(data: ByteArray): ByteArray {
        val n = data[0].toInt()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(1, 1 + n)))
        return c.doFinal(data.copyOfRange(1 + n, data.size))
    }
}

/** What this phone may tell its trusted devices (from Android APIs; nothing invented). */
fun androidDetails(context: Context): DeviceDetails {
    val mem = runCatching {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem / (1024 * 1024)
    }.getOrNull()
    val display = runCatching { context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY) }.getOrNull()
    val mode = display?.mode
    val maxHz = display?.supportedModes?.maxOfOrNull { it.refreshRate }?.toInt()
    return DeviceDetails(
        model = Build.MODEL,
        manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
        osVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        arch = Build.SUPPORTED_ABIS.firstOrNull(),
        cpuCores = Runtime.getRuntime().availableProcessors(),
        memoryMb = mem,
        screen = mode?.let { "${minOf(it.physicalWidth, it.physicalHeight)} × ${maxOf(it.physicalWidth, it.physicalHeight)}" },
        refreshHz = maxHz,
        capabilities = listOf("Send and receive files", "Shared clipboard", "View computer screens", "Second monitor", "Control computers"),
    )
}
