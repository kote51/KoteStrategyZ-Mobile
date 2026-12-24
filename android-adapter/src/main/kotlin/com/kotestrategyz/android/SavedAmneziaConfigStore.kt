package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keeps only the last AmneziaWG profile whose peer handshake was confirmed.
 * Profile contents are encrypted with an AES-GCM key held by Android Keystore.
 */
object SavedAmneziaConfigStore {
    private const val PREFS = "ksz_saved_awg_config_v1"
    private const val CONFIG = "encrypted_config"
    private const val DISPLAY_NAME = "display_name"
    private const val KEY_ALIAS = "com.kotestrategyz.mobile.awg.config.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128
    private val lock = Any()

    data class SavedConfig(val text: String, val displayName: String)

    fun load(context: Context): SavedConfig? = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val packed = prefs.getString(CONFIG, null) ?: return@synchronized null
        try {
            val decoded = Base64.decode(packed, Base64.NO_WRAP)
            require(decoded.size > IV_LENGTH + TAG_BITS / 8) { "Saved AmneziaWG profile is truncated" }
            val iv = decoded.copyOfRange(0, IV_LENGTH)
            val ciphertext = decoded.copyOfRange(IV_LENGTH, decoded.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
            val plain = String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
            require(plain.isNotBlank() && plain.length <= 256 * 1024) { "Saved AmneziaWG profile is invalid" }
            SavedConfig(plain, prefs.getString(DISPLAY_NAME, "Последний успешный конфиг") ?: "Последний успешный конфиг")
        } catch (error: Exception) {
            prefs.edit().remove(CONFIG).remove(DISPLAY_NAME).commit()
            throw IllegalStateException("Не удалось расшифровать сохранённый конфиг. Импортируй его заново.", error)
        }
    }

    fun save(context: Context, config: String, displayName: String) = synchronized(lock) {
        require(config.isNotBlank() && config.length <= 256 * 1024) { "AWG_CONFIG_SIZE_INVALID" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(config.toByteArray(StandardCharsets.UTF_8))
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        check(prefs.edit()
            .putString(CONFIG, Base64.encodeToString(packed, Base64.NO_WRAP))
            .putString(DISPLAY_NAME, displayName.take(120))
            .commit()) { "Не удалось сохранить конфиг AmneziaWG" }
    }

    fun hasSaved(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(CONFIG)

    fun clear(context: Context) = synchronized(lock) {
        check(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(CONFIG).remove(DISPLAY_NAME).commit()) { "Не удалось удалить последний успешный конфиг AmneziaWG" }
    }

    /** Remove the legacy last-known-good entry only when it is the exact profile being deleted. */
    fun clearIfMatches(context: Context, config: String): Boolean = synchronized(lock) {
        val saved = load(context) ?: return@synchronized false
        if (saved.text != config) return@synchronized false
        clear(context)
        true
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
