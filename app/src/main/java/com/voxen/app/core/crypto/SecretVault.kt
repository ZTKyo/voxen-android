package com.voxen.app.core.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于系统 AndroidKeyStore（硬件级 AES-256-GCM）的轻量密钥保险箱。
 * 不依赖已归档的 androidx.security:security-crypto，在 Android 16 / HyperOS 3 上完全稳定，
 * 且所有密钥密文仅保存在应用私有存储中（配合 allowBackup=false）。
 */
class SecretVault(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun getSecret(key: String): String = synchronized(lock) {
        val encoded = prefs.getString(key, null) ?: return ""
        decrypt(encoded) ?: ""
    }

    fun putSecret(key: String, value: String) {
        synchronized(lock) {
            if (value.isEmpty()) {
                prefs.edit().remove(key).commit()
                return
            }
            val encrypted = encrypt(value)
            prefs.edit().putString(key, encrypted).commit()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            prefs.edit().remove(key).commit()
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val packet = ByteBuffer.allocate(4 + iv.size + cipherBytes.size)
            .putInt(iv.size)
            .put(iv)
            .put(cipherBytes)
            .array()
        return Base64.encodeToString(packet, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String? = runCatching {
        val packet = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(packet)
        val ivLength = buffer.int
        if (ivLength !in 12..32 || ivLength > buffer.remaining()) return null
        val iv = ByteArray(ivLength)
        buffer.get(iv)
        val cipherBytes = ByteArray(buffer.remaining())
        buffer.get(cipherBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
    }.getOrNull()

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "voxen_secret_vault_aes256_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFS_NAME = "voxen_encrypted_secrets"

        const val KEY_ASR_API_KEY = "asr_api_key"
        const val KEY_ASR_APP_ID = "asr_app_id"
        const val KEY_LLM_API_KEY = "llm_api_key"
    }
}
