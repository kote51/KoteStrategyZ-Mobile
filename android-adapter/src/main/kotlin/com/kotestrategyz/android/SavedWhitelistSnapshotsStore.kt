package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.kotestrategyz.core.WhitelistRule
import com.kotestrategyz.core.WhitelistRuleType
import com.kotestrategyz.core.WhitelistSnapshot
import com.kotestrategyz.core.WhitelistManifestEntry
import com.kotestrategyz.core.WhitelistNormalizer
import com.kotestrategyz.core.WhitelistSourceTier
import com.kotestrategyz.core.WhitelistPurpose
import org.json.JSONArray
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
 * Encrypted app-private persistence for last-known-good whitelist snapshots.
 * Remote feed contents are never stored as plaintext and never enter Android backup.
 */
object SavedWhitelistSnapshotsStore {
    private const val FILE_NAME = "ksz-whitelist-snapshots-v1.enc"
    private const val KEY_ALIAS = "com.kotestrategyz.mobile.whitelist.snapshots.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_BITS = 128
    private const val MAX_FILE_BYTES = 4 * 1024 * 1024
    private const val MAX_SNAPSHOTS = 100
    private const val MAX_RULES_PER_SNAPSHOT = 50_000
    private const val MAX_TOTAL_RULES = 100_000
    private const val MAX_REVISION_CHARS = 128
    private const val MAX_REASON_CHARS = 240
    private val sourceIdPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val contentSha256Pattern = Regex("^[a-fA-F0-9]{64}$")
    private val lock = Any()

    fun list(context: Context): List<WhitelistSnapshot> = synchronized(lock) {
        readAll(context).sortedByDescending { it.loadedAtEpochMs }
    }

    fun get(context: Context, sourceId: String): WhitelistSnapshot? = synchronized(lock) {
        readAll(context).firstOrNull { it.sourceId == sourceId }
    }

    fun upsert(context: Context, snapshot: WhitelistSnapshot): Boolean = synchronized(lock) {
        validate(snapshot)
        val snapshots = readAll(context).toMutableList()
        val index = snapshots.indexOfFirst { it.sourceId == snapshot.sourceId }
        if (index >= 0) {
            val previous = snapshots[index]
            require(previous.sourceTier == snapshot.sourceTier) { "WHITELIST_TIER_CHANGE_REQUIRES_REVIEW" }
            require(previous.purpose == snapshot.purpose) { "WHITELIST_PURPOSE_CHANGE_REQUIRES_REVIEW" }
            if (snapshot.loadedAtEpochMs < previous.loadedAtEpochMs) return@synchronized false
            if (snapshot.revision == previous.revision && snapshot.contentSha256 == previous.contentSha256) {
                return@synchronized false
            }
            snapshots[index] = snapshot.copy(rules = snapshot.rules.toList())
        } else {
            check(snapshots.size < MAX_SNAPSHOTS) { "WHITELIST_SOURCE_LIMIT_REACHED" }
            snapshots += snapshot.copy(rules = snapshot.rules.toList())
        }
        persist(context, snapshots)
        true
    }

    fun delete(context: Context, sourceId: String): Boolean = synchronized(lock) {
        val snapshots = readAll(context).toMutableList()
        val removed = snapshots.removeAll { it.sourceId == sourceId }
        if (removed) persist(context, snapshots)
        removed
    }

    fun clear(context: Context) = synchronized(lock) {
        persist(context, emptyList())
    }

    private fun readAll(context: Context): List<WhitelistSnapshot> {
        val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val packed = try {
            file.openRead().use { it.readBytes() }
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        require(packed.size in (IV_LENGTH + TAG_BITS / 8 + 1)..(MAX_FILE_BYTES + IV_LENGTH + TAG_BITS / 8)) {
            "WHITELIST_STORE_SIZE_INVALID"
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        // GCMParameterSpec can read the IV slice directly from packed; avoid a 12-byte copy.
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, packed, 0, IV_LENGTH))
        // Decrypt directly from the packed buffer: avoid a second ciphertext-sized allocation.
        val plaintext = cipher.doFinal(packed, IV_LENGTH, packed.size - IV_LENGTH)
        require(plaintext.size <= MAX_FILE_BYTES) { "WHITELIST_STORE_SIZE_INVALID" }
        val json = JSONArray(String(plaintext, StandardCharsets.UTF_8))
        require(json.length() <= MAX_SNAPSHOTS) { "WHITELIST_STORE_SOURCE_LIMIT" }
        val snapshots = ArrayList<WhitelistSnapshot>(json.length())
        val sourceIds = HashSet<String>(json.length())
        var totalRules = 0
        for (index in 0 until json.length()) {
            val item = json.getJSONObject(index)
            val rulesJson = item.getJSONArray("rules")
            require(rulesJson.length() in 1..MAX_RULES_PER_SNAPSHOT) { "WHITELIST_STORE_RULE_LIMIT" }
            totalRules += rulesJson.length()
            require(totalRules <= MAX_TOTAL_RULES) { "WHITELIST_STORE_TOTAL_RULE_LIMIT" }
            val sourceId = item.getString("source_id")
            require(sourceIds.add(sourceId)) { "WHITELIST_STORE_DUPLICATE_SOURCE" }
            val tier = WhitelistSourceTier.valueOf(item.getString("source_tier"))
            // Legacy encrypted snapshots have no purpose; keep them inert by default.
            val purpose = runCatching { WhitelistPurpose.valueOf(item.optString("purpose", "UNCLASSIFIED")) }
                .getOrDefault(WhitelistPurpose.UNCLASSIFIED)
            val rules = ArrayList<WhitelistRule>(rulesJson.length())
            for (ruleIndex in 0 until rulesJson.length()) {
                val rule = rulesJson.getJSONObject(ruleIndex)
                rules += WhitelistRule(
                    type = WhitelistRuleType.valueOf(rule.getString("type")),
                    value = rule.getString("value"),
                    sourceId = rule.getString("source_id"),
                    sourceTier = WhitelistSourceTier.valueOf(rule.getString("source_tier")),
                    reason = rule.optString("reason", "").take(MAX_REASON_CHARS),
                    purpose = runCatching { WhitelistPurpose.valueOf(rule.optString("purpose", purpose.name)) }
                        .getOrDefault(WhitelistPurpose.UNCLASSIFIED),
                )
            }
            val snapshot = WhitelistSnapshot(
                sourceId = sourceId,
                sourceTier = tier,
                revision = item.getString("revision"),
                contentSha256 = item.getString("sha256"),
                loadedAtEpochMs = item.getLong("loaded_at"),
                rules = rules,
                purpose = purpose,
            )
            validate(snapshot)
            snapshots += snapshot
        }
        return snapshots
    }

    private fun persist(context: Context, snapshots: List<WhitelistSnapshot>) {
        require(snapshots.size <= MAX_SNAPSHOTS) { "WHITELIST_STORE_SOURCE_LIMIT" }
        require(snapshots.sumOf { it.rules.size } <= MAX_TOTAL_RULES) { "WHITELIST_STORE_TOTAL_RULE_LIMIT" }
        val json = JSONArray()
        snapshots.forEach { snapshot ->
            validate(snapshot)
            val rules = JSONArray()
            snapshot.rules.forEach { rule ->
                rules.put(JSONObject()
                    .put("type", rule.type.name)
                    .put("value", rule.value)
                    .put("source_id", rule.sourceId)
                    .put("source_tier", rule.sourceTier.name)
                    .put("reason", rule.reason.take(MAX_REASON_CHARS))
                    .put("purpose", rule.purpose.name))
            }
            json.put(JSONObject()
                .put("source_id", snapshot.sourceId)
                .put("source_tier", snapshot.sourceTier.name)
                .put("purpose", snapshot.purpose.name)
                .put("revision", snapshot.revision)
                .put("sha256", snapshot.contentSha256)
                .put("loaded_at", snapshot.loadedAtEpochMs)
                .put("rules", rules))
        }
        val plaintext = json.toString().toByteArray(StandardCharsets.UTF_8)
        require(plaintext.size <= MAX_FILE_BYTES) { "WHITELIST_STORE_SIZE_LIMIT" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plaintext)
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)

        val atomic = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))
        val output = atomic.startWrite()
        try {
            output.write(packed)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun validate(snapshot: WhitelistSnapshot) {
        require(sourceIdPattern.matches(snapshot.sourceId)) {
            "WHITELIST_SOURCE_ID_INVALID"
        }
        require(snapshot.revision.isNotBlank() && snapshot.revision.length <= MAX_REVISION_CHARS) {
            "WHITELIST_REVISION_INVALID"
        }
        require(contentSha256Pattern.matches(snapshot.contentSha256)) {
            "WHITELIST_DIGEST_INVALID"
        }
        require(snapshot.rules.isNotEmpty() && snapshot.rules.size <= MAX_RULES_PER_SNAPSHOT) {
            "WHITELIST_RULE_COUNT_INVALID"
        }
        val ruleKeys = HashSet<Pair<WhitelistRuleType, String>>(snapshot.rules.size)
        for (rule in snapshot.rules) {
            require(
                rule.sourceId == snapshot.sourceId && rule.sourceTier == snapshot.sourceTier &&
                    rule.purpose == snapshot.purpose && rule.reason.length <= MAX_REASON_CHARS &&
                    WhitelistNormalizer.normalize(WhitelistManifestEntry(rule.type, rule.value, rule.reason)) == rule.value
            ) { "WHITELIST_RULE_PROVENANCE_INVALID" }
            require(ruleKeys.add(rule.type to rule.value)) { "WHITELIST_RULE_DUPLICATE" }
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
