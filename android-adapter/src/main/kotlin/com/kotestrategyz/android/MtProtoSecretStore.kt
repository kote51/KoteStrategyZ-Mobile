package com.kotestrategyz.android

import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the local MTProto shared secret encrypted with an AES-GCM key held by
 * Android Keystore. The secret itself is never written to logs or plaintext prefs.
 */
class MtProtoSecretStore(
    private val preferences: SharedPreferences,
) {
    companion object {
        private const val TAG = "KSZ-MtProtoSecret"
        private const val KEY_ALIAS = "com.kotestrategyz.mobile.mtproto.secret.v1"
        private const val ENCRYPTED_PREF = "ksz_mtproto_secret_v1"
        private const val LEGACY_PREF = "ksz_mtproto_secret"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
        private val LOCK = Any()\n        @Volatile private var ephemeralResult: LoadResult? = null
    }

    data class LoadResult(val secret: String, val regenerated: Boolean, val storeErrorClass: String? = null, val stage: String? = null)

    fun loadOrCreate(): String = loadOrCreateResult().secret

    fun loadOrCreateResult(): LoadResult = synchronized(LOCK) {
        ephemeralResult?.let { return@synchronized it }
        val encoded = try {
            preferences.getString(ENCRYPTED_PREF, null)
        } catch (error: Exception) {
            return@synchronized regenerateAfterReadFailure(error, "open")
        }
        if (encoded != null) {
            try {
                return@synchronized LoadResult(decrypt(encoded), false)
            } catch (error: Exception) {
                // A stale Keystore key can make a restored encrypted value unreadable.
                return@synchronized regenerateAfterReadFailure(error, "decrypt")
            }
        }
        val legacy = try {
            preferences.getString(LEGACY_PREF, null)
        } catch (error: Exception) {
            return@synchronized regenerateAfterReadFailure(error, "open")
        }
        val secret = legacy ?: MtProtoProxySettings.generate().secretHex
        require(secret.matches(Regex("(?i)[0-9a-f]{32}"))) { "Legacy MTProto secret has invalid format" }
        val encrypted = try { encrypt(secret) }
            catch (error: Exception) { return@synchronized useEphemeral(error, "encrypt") }
        try {
            check(preferences.edit().putString(ENCRYPTED_PREF, encrypted).remove(LEGACY_PREF).commit())
        } catch (error: Exception) { return@synchronized useEphemeral(error, "write") }
        LoadResult(secret, false)
    }

    private fun regenerateAfterReadFailure(error: Exception, stage: String): LoadResult {
        // A preferences/Keystore read failure does not prove that the relay
        // cannot recover: commit one replacement before returning it to callers.
        val replacement = MtProtoProxySettings.generate().secretHex
        val encryptedReplacement = try { encrypt(replacement) }
            catch (failure: Exception) { return useEphemeral(failure, "encrypt_after_$stage") }
        try {
            check(preferences.edit().putString(ENCRYPTED_PREF, encryptedReplacement).remove(LEGACY_PREF).commit())
        } catch (failure: Exception) { return useEphemeral(failure, "write_after_$stage") }
        Log.w(TAG, "Stored MTProto secret regenerated after " + error.javaClass.simpleName)
        return LoadResult(replacement, true, error.javaClass.simpleName, stage)
    }

    /**
     * If Android Keystore or preferences are temporarily unavailable, keep a
     * generated secret only in process memory. Never downgrade to plaintext
     * SharedPreferences; the URI must be built from this returned secret.
     */
    private fun useEphemeral(error: Exception, stage: String): LoadResult {
        ephemeralResult?.let { return it }
        val result = LoadResult(
            MtProtoProxySettings.generate().secretHex,
            regenerated = true,
            storeErrorClass = error.javaClass.simpleName,
            stage = "memory_only:$stage",
        )
        ephemeralResult = result
        Log.w(TAG, "MTProto secret is process-memory-only after " + error.javaClass.simpleName)
        return result
    }

    class StoreFailure(val stage: String, cause: Throwable) :
        IllegalStateException("MTPROTO_SECRET_STORE_UNAVAILABLE", cause)
    /**
     * Explicit user-requested rotation. The new encrypted value is committed
     * before it is returned; failures leave the previous secret untouched.
     */
    fun rotate(): String = synchronized(LOCK) {
        val secret = MtProtoProxySettings.generate().secretHex
        val encrypted = encrypt(secret)
        check(preferences.edit().putString(ENCRYPTED_PREF, encrypted).commit()) {
            "Could not persist rotated MTProto secret"
        }
        ephemeralResult = null
        secret
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > IV_LENGTH + TAG_BITS / 8) { "Encrypted MTProto secret is truncated" }
        val iv = packed.copyOfRange(0, IV_LENGTH)
        val ciphertext = packed.copyOfRange(IV_LENGTH, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8).also {
            require(it.matches(Regex("^[0-9a-fA-F]{32}$"))) { "Stored MTProto secret has invalid format" }
        }
    }

    private fun getExistingKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            ?: throw IllegalStateException("MTPROTO_SECRET_KEY_MISSING")
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
