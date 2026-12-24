package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted multi-profile storage for imported AmneziaWG client configurations.
 * Raw configs and private keys never leave app-private storage or Android Keystore.
 */
object SavedAmneziaProfilesStore {
    private const val PREFS = "ksz_awg_profiles_v1"
    private const val PAYLOAD = "encrypted_profiles"
    private const val KEY_ALIAS = "com.kotestrategyz.mobile.awg.profiles.v1"
    private const val FILE_NAME = "ksz-awg-profiles-v1.enc"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128
    private const val MAX_CONFIG_CHARS = 256 * 1024
    private const val MAX_TOTAL_CHARS = 1024 * 1024
    private const val MAX_PROFILES = 20
    private val lock = Any()

    data class Profile(
        val id: String,
        val displayName: String,
        val config: String,
        val importedAtMs: Long,
        val lastSuccessfulAtMs: Long,
    )

    fun list(context: Context): List<Profile> = synchronized(lock) {
        readAll(context).sortedByDescending { it.importedAtMs }
    }

    fun load(context: Context, id: String): Profile? = synchronized(lock) {
        readAll(context).firstOrNull { it.id == id }
    }

    /** Save an already parsed AmneziaWG profile; repeated identical imports update the same entry. */
    fun upsert(context: Context, config: String, displayName: String): Profile = synchronized(lock) {
        require(config.isNotBlank() && config.length <= MAX_CONFIG_CHARS) { "AWG_CONFIG_SIZE_INVALID" }
        val safeName = displayName.trim().take(120).ifBlank { "AmneziaWG.conf" }
        val profiles = readAll(context).toMutableList()
        val existingIndex = profiles.indexOfFirst { it.config == config }
        val now = System.currentTimeMillis()
        val profile = if (existingIndex >= 0) {
            profiles[existingIndex].copy(displayName = safeName, importedAtMs = now)
        } else {
            check(profiles.size < MAX_PROFILES) { "AWG_PROFILE_LIMIT_REACHED" }
            Profile(UUID.randomUUID().toString(), safeName, config, now, 0L)
        }
        if (existingIndex >= 0) profiles[existingIndex] = profile else profiles.add(profile)
        persist(context, profiles)
        profile
    }

    fun markSuccessful(context: Context, config: String, displayName: String): Profile = synchronized(lock) {
        val saved = upsert(context, config, displayName)
        val profiles = readAll(context).map {
            if (it.id == saved.id) it.copy(lastSuccessfulAtMs = System.currentTimeMillis()) else it
        }
        persist(context, profiles)
        profiles.first { it.id == saved.id }
    }

    fun rename(context: Context, id: String, displayName: String): Boolean = synchronized(lock) {
        val safeName = displayName.trim().take(120)
        require(safeName.isNotBlank()) { "AWG_PROFILE_NAME_EMPTY" }
        val profiles = readAll(context).toMutableList()
        val index = profiles.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized false
        profiles[index] = profiles[index].copy(displayName = safeName)
        persist(context, profiles)
        true
    }

    fun delete(context: Context, id: String): Boolean = synchronized(lock) {
        val profiles = readAll(context).toMutableList()
        val removed = profiles.removeAll { it.id == id }
        if (removed) persist(context, profiles)
        removed
    }

    private fun readAll(context: Context): List<Profile> {
        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val decoded = try {
            file.openRead().use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            // Migrate the previous single last-known-good profile without exposing
            // its plaintext or discarding it. The legacy store remains readable.
            val legacy = runCatching { SavedAmneziaConfigStore.load(context) }.getOrNull()
                ?: return emptyList()
            val now = System.currentTimeMillis()
            val migrated = Profile(
                id = UUID.randomUUID().toString(),
                displayName = legacy.displayName,
                config = legacy.text,
                importedAtMs = now,
                lastSuccessfulAtMs = now,
            )
            persist(context, listOf(migrated))
            return listOf(migrated)
        }
        require(decoded.size > IV_LENGTH + TAG_BITS / 8) { "AWG_PROFILE_STORE_TRUNCATED" }
        val iv = decoded.copyOfRange(0, IV_LENGTH)
        val ciphertext = decoded.copyOfRange(IV_LENGTH, decoded.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        val json = JSONArray(String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8))
        val profiles = ArrayList<Profile>(json.length())
        var totalChars = 0
        for (index in 0 until json.length()) {
            val item = json.getJSONObject(index)
            val config = item.getString("config")
            totalChars += config.length
            require(config.isNotBlank() && config.length <= MAX_CONFIG_CHARS) { "AWG_PROFILE_CONFIG_INVALID" }
            profiles += Profile(
                id = item.getString("id"),
                displayName = item.optString("name", "AmneziaWG.conf").take(120),
                config = config,
                importedAtMs = item.optLong("imported_at", 0L),
                lastSuccessfulAtMs = item.optLong("last_successful_at", 0L),
            )
        }
        require(profiles.size <= MAX_PROFILES && totalChars <= MAX_TOTAL_CHARS) { "AWG_PROFILE_STORE_LIMIT_EXCEEDED" }
        require(profiles.map { it.id }.distinct().size == profiles.size) { "AWG_PROFILE_ID_DUPLICATE" }
        return profiles
    }

    private fun persist(context: Context, profiles: List<Profile>) {
        require(profiles.size <= MAX_PROFILES) { "AWG_PROFILE_LIMIT_REACHED" }
        require(profiles.sumOf { it.config.length } <= MAX_TOTAL_CHARS) { "AWG_PROFILE_STORE_SIZE_LIMIT" }
        val json = JSONArray()
        profiles.forEach { profile ->
            json.put(JSONObject()
                .put("id", profile.id)
                .put("name", profile.displayName.take(120))
                .put("config", profile.config)
                .put("imported_at", profile.importedAtMs)
                .put("last_successful_at", profile.lastSuccessfulAtMs))
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(json.toString().toByteArray(StandardCharsets.UTF_8))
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
