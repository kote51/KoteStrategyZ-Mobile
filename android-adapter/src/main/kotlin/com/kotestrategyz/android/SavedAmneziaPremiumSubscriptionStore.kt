package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted storage for Amnezia Premium Gateway subscription credentials.
 * The API key is never written to preferences, logs, backups, or plaintext files.
 */
object SavedAmneziaPremiumSubscriptionStore {
    private const val FILE_NAME = "ksz-awg-premium-subscription-v1.enc"
    private const val KEY_ALIAS = "com.kotestrategyz.mobile.awg.premium.subscription.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128
    private const val MAX_PAYLOAD_BYTES = 16 * 1024
    private const val MAX_API_KEY_CHARS = 1024
    private val lock = Any()

    class Subscription internal constructor(
        val serviceType: String,
        val serviceProtocol: String,
        val userCountryCode: String,
        private val gatewayApiKey: String,
        val savedAtMs: Long,
    ) {
        fun apiKeyForGatewayRequest(): String = gatewayApiKey

        override fun toString(): String =
            "PremiumSubscription(serviceType=$serviceType, serviceProtocol=$serviceProtocol, " +
                "userCountryCode=$userCountryCode, gatewayApiKey=[REDACTED], savedAtMs=$savedAtMs)"
    }

    fun hasSaved(context: Context): Boolean = synchronized(lock) {
        read(context) != null
    }

    fun load(context: Context): Subscription? = synchronized(lock) { read(context) }

    fun save(
        context: Context,
        serviceType: String,
        serviceProtocol: String,
        userCountryCode: String,
        gatewayApiKey: String,
    ) = synchronized(lock) {
        require(serviceType == "amnezia-premium") { "AMNEZIA_PREMIUM_SERVICE_INVALID" }
        require(serviceProtocol == "awg") { "AMNEZIA_PREMIUM_PROTOCOL_INVALID" }
        require(userCountryCode.matches(Regex("(?i)^[a-z]{2}$"))) { "AMNEZIA_PREMIUM_COUNTRY_INVALID" }
        require(gatewayApiKey.isNotBlank() && gatewayApiKey.length <= MAX_API_KEY_CHARS) {
            "AMNEZIA_PREMIUM_API_KEY_INVALID"
        }
        val payload = JSONObject()
            .put("service_type", serviceType)
            .put("service_protocol", serviceProtocol)
            .put("user_country_code", userCountryCode.lowercase())
            .put("api_key", gatewayApiKey)
            .put("saved_at_ms", System.currentTimeMillis())
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
        require(payload.size <= MAX_PAYLOAD_BYTES) { "AMNEZIA_PREMIUM_STORE_SIZE_INVALID" }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(payload)
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)

        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val output = file.startWrite()
        try {
            output.write(packed)
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
    }

    fun delete(context: Context): Boolean = synchronized(lock) {
        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        return@synchronized try {
            file.openRead().close()
            file.delete()
            true
        } catch (_: FileNotFoundException) {
            false
        }
    }

    private fun read(context: Context): Subscription? {
        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val packed = try {
            file.openRead().use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            return null
        }
        require(packed.size in (IV_LENGTH + TAG_BITS / 8 + 1)..(MAX_PAYLOAD_BYTES + IV_LENGTH + TAG_BITS / 8)) {
            "AMNEZIA_PREMIUM_STORE_SIZE_INVALID"
        }
        val iv = packed.copyOfRange(0, IV_LENGTH)
        val ciphertext = packed.copyOfRange(IV_LENGTH, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        val json = JSONObject(String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8))
        val serviceType = json.getString("service_type")
        val serviceProtocol = json.getString("service_protocol")
        val country = json.getString("user_country_code")
        val apiKey = json.getString("api_key")
        require(serviceType == "amnezia-premium" && serviceProtocol == "awg") {
            "AMNEZIA_PREMIUM_STORE_CONTENT_INVALID"
        }
        require(country.matches(Regex("(?i)^[a-z]{2}$")) &&
            apiKey.isNotBlank() && apiKey.length <= MAX_API_KEY_CHARS) {
            "AMNEZIA_PREMIUM_STORE_CONTENT_INVALID"
        }
        return Subscription(serviceType, serviceProtocol, country.lowercase(), apiKey, json.optLong("saved_at_ms"))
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
