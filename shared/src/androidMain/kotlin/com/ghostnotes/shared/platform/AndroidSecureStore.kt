package com.ghostnotes.shared.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ghostnotes.shared.core.AppError
import com.ghostnotes.shared.core.AppResult
import com.ghostnotes.shared.core.appCatching
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Values are encrypted with an AES-256-GCM key that lives in the Android Keystore and cannot be
 * exported. Only the ciphertext and IV are written to SharedPreferences.
 */
class AndroidSecureStore(context: Context) : SecureStore {
    private val prefs = context.getSharedPreferences("ghostnotes_secure_store", Context.MODE_PRIVATE)
    override val backendDescription: String = "Android Keystore (AES-256-GCM)"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun putString(key: String, value: String): AppResult<Unit> = appCatching(
        mapError = { AppError.Storage("Secure storage write failed", it) },
    ) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = cipher.doFinal(value.encodeToByteArray())
        val blob = cipher.iv + encrypted
        prefs.edit().putString(key, Base64.encodeToString(blob, Base64.NO_WRAP)).apply()
    }

    override fun getString(key: String): AppResult<String?> = appCatching(
        mapError = { AppError.Storage("Secure storage read failed", it) },
    ) {
        val stored = prefs.getString(key, null) ?: return@appCatching null
        val blob = Base64.decode(stored, Base64.NO_WRAP)
        val iv = blob.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        cipher.doFinal(blob.copyOfRange(IV_BYTES, blob.size)).decodeToString()
    }

    override fun remove(key: String): AppResult<Unit> = appCatching { prefs.edit().remove(key).apply() }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "ghostnotes.securestore.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
