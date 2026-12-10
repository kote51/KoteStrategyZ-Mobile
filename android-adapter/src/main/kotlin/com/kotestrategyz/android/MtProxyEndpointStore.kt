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

/** AES-GCM encrypted storage for an explicitly user-configured MTProxy endpoint. */
class MtProxyEndpointStore(private val preferences: SharedPreferences) {
    companion object {
        private const val TAG = "KSZ-MtProxyConfig"
        private const val KEY_ALIAS = "com.kotestrategyz.mobile.mtproxy.endpoint.v1"
        private const val PREF_KEY = "ksz_mtproxy_endpoint_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
    }

    fun load(): MtProxyEndpoint? {
        val encoded = preferences.getString(PREF_KEY, null) ?: return null
        return runCatching {
            val plain = decrypt(encoded).split('\n')
            require(plain.size == 3)
            MtProxyEndpoint(plain[0], plain[1].toInt(), plain[2])
        }.onFailure {
            Log.w(TAG, "Stored MTProxy configuration is unavailable (\${it.javaClass.simpleName})")
        }.getOrNull()
    }

    fun save(endpoint: MtProxyEndpoint) {
        val plain = listOf(endpoint.normalizedHost, endpoint.port.toString(), endpoint.normalizedSecret)
            .joinToString("\n")
        val encrypted = encrypt(plain)
        check(preferences.edit().putString(PREF_KEY, encrypted).commit()) {
            "Could not persist encrypted MTProxy configuration"
        }
    }

    fun clear() {
        check(preferences.edit().remove(PREF_KEY).commit()) { "Could not remove MTProxy configuration" }
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        val packed = cipher.iv + encrypted
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > IV_LENGTH + TAG_BITS / 8) { "Encrypted MTProxy configuration is truncated" }
        val iv = packed.copyOfRange(0, IV_LENGTH)
        val ciphertext = packed.copyOfRange(IV_LENGTH, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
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
