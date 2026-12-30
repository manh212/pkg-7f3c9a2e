package vn.nghetruyen.app.audio.localtts

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object VoiceVault {
    private const val ALIAS = "meridian.ai.voices.v1"
    private val header = byteArrayOf(77, 86, 80, 1)
    private val key: SecretKey by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    fun isSealed(bytes: ByteArray): Boolean =
        bytes.size >= 32 && header.indices.all { bytes[it] == header[it] }

    fun encrypt(scope: String, bytes: ByteArray, secret: SecretKey = key): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secret)
        require(cipher.iv.size == 12)
        cipher.updateAAD(header + scope.toByteArray())
        return header + cipher.iv + cipher.doFinal(bytes)
    }

    fun decrypt(scope: String, bytes: ByteArray, secret: SecretKey = key): ByteArray {
        require(isSealed(bytes))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, bytes, 4, 12))
        cipher.updateAAD(header + scope.toByteArray())
        return cipher.doFinal(bytes, 16, bytes.size - 16)
    }
}
