package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.kotestrategyz.core.UpdateAttemptJournal
import com.kotestrategyz.core.UpdateAttemptRecord
import com.kotestrategyz.core.ReleaseChannel
import com.kotestrategyz.core.UpdateAttemptState
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted, bounded, crash-safe APK update journal.
 *
 * Uses app-private no-backup storage and an Android Keystore AES-256-GCM key.
 * It deliberately stores only stable reason codes and asset names; never URLs,
 * credentials, raw exceptions, or proxy/VPN configuration.
 *
 * Lifecycle and privacy boundaries follow ADR-0005 and ADR-0006.
 */
object KszUpdateAttemptStore {
    private const val FILE_NAME = "ksz-update-attempts-v1.enc"
    private const val KEY_ALIAS = "com.kotestrategyz.mobile.update.attempts.v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_PLAINTEXT_BYTES = 256 * 1024
    private const val MAX_PACKED_BYTES = MAX_PLAINTEXT_BYTES + IV_BYTES + TAG_BITS / 8
    private const val MAX_RECORDS = UpdateAttemptJournal.DEFAULT_CAPACITY
    private val AAD = "KSZ-UPDATE-ATTEMPTS-V1".toByteArray(Charsets.UTF_8)
    private val lock = Any()

    fun list(context: Context): List<UpdateAttemptRecord> = synchronized(lock) {
        readAll(context)
    }

    fun get(context: Context, attemptId: String): UpdateAttemptRecord? = synchronized(lock) {
        require(attemptId.isNotBlank()) { "UPDATE_ATTEMPT_ID_INVALID" }
        readAll(context).firstOrNull { it.id == attemptId }
    }

    /** Insert or replace by ID, retain the newest 100 records, and atomically persist. */
    fun upsert(context: Context, record: UpdateAttemptRecord): Boolean = synchronized(lock) {
        validate(record)
        val current = readAll(context)
        val next = UpdateAttemptJournal.append(current, record, MAX_RECORDS)
        if (next == current) return@synchronized false
        persist(context, next)
        true
    }

    fun delete(context: Context, attemptId: String): Boolean = synchronized(lock) {
        require(attemptId.isNotBlank()) { "UPDATE_ATTEMPT_ID_INVALID" }
        val current = readAll(context)
        val next = current.filterNot { it.id == attemptId }
        if (next.size == current.size) return@synchronized false
        persist(context, next)
        true
    }

    fun clear(context: Context) = synchronized(lock) {
        persist(context, emptyList())
    }

    /** Export only the bounded, already-redacted journal; no URLs or raw exceptions exist here. */
    fun exportRedacted(context: Context): String = synchronized(lock) {
        val records = JSONArray()
        readAll(context).forEach { record ->
            records.put(JSONObject()
                .put("id", record.id)
                .put("started_at", record.startedAtEpochMs)
                .put("updated_at", record.updatedAtEpochMs)
                .putNullable("previous_version_name", record.previousVersionName)
                .putNullable("previous_version_code", record.previousVersionCode)
                .putNullable("target_version_name", record.targetVersionName)
                .putNullable("target_version_code", record.targetVersionCode)
                .putNullable("release_tag", record.releaseTag)
                .put("channel", record.channel.name)
                .putNullable("source_commit", record.sourceCommit)
                .putNullable("workflow_run_id", record.workflowRunId)
                .putNullable("asset_name", record.assetName)
                .put("downloaded_bytes", record.downloadedBytes)
                .putNullable("expected_sha256", record.expectedSha256)
                .putNullable("observed_sha256", record.observedSha256)
                .putNullable("signing_certificate_sha256", record.signingCertificateSha256)
                .put("state", record.state.name)
                .putNullable("reason_code", record.reasonCode))
        }
        JSONObject()
            .put("format", "ksz-update-attempt-history")
            .put("version", 1)
            .put("exported_at", System.currentTimeMillis())
            .put("records", records)
            .toString(2)
            .also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_PLAINTEXT_BYTES) {
                "UPDATE_EXPORT_SIZE_INVALID"
            } }
    }

    private fun readAll(context: Context): List<UpdateAttemptRecord> {
        val atomic = atomicFile(context)
        val packed = try {
            atomic.openRead().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_PACKED_BYTES) { "UPDATE_STORE_SIZE_INVALID" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        require(packed.size in (IV_BYTES + TAG_BITS / 8 + 1)..MAX_PACKED_BYTES) {
            "UPDATE_STORE_SIZE_INVALID"
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES))
        cipher.updateAAD(AAD)
        val plaintext = cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "UPDATE_STORE_SIZE_INVALID" }

        val root = JSONObject(String(plaintext, Charsets.UTF_8))
        require(root.optInt("format", -1) == 1) { "UPDATE_STORE_FORMAT_UNSUPPORTED" }
        val records = root.optJSONArray("records") ?: error("UPDATE_STORE_RECORDS_MISSING")
        require(records.length() <= MAX_RECORDS) { "UPDATE_STORE_RECORD_LIMIT" }
        val result = ArrayList<UpdateAttemptRecord>(records.length())
        val ids = HashSet<String>(records.length())
        for (index in 0 until records.length()) {
            val item = records.getJSONObject(index)
            val record = UpdateAttemptRecord(
                id = item.getString("id"),
                startedAtEpochMs = item.getLong("started_at"),
                updatedAtEpochMs = item.getLong("updated_at"),
                previousVersionName = item.optionalString("previous_version_name"),
                previousVersionCode = item.optionalLong("previous_version_code"),
                targetVersionName = item.optionalString("target_version_name"),
                targetVersionCode = item.optionalLong("target_version_code"),
                releaseTag = item.optionalString("release_tag"),
                channel = ReleaseChannel.valueOf(item.getString("channel")),
                sourceCommit = item.optionalString("source_commit"),
                workflowRunId = item.optionalLong("workflow_run_id"),
                assetName = item.optionalString("asset_name"),
                downloadedBytes = item.getLong("downloaded_bytes"),
                expectedSha256 = item.optionalString("expected_sha256"),
                observedSha256 = item.optionalString("observed_sha256"),
                signingCertificateSha256 = item.optionalString("signing_certificate_sha256"),
                state = UpdateAttemptState.valueOf(item.getString("state")),
                reasonCode = item.optionalString("reason_code"),
            )
            validate(record)
            require(ids.add(record.id)) { "UPDATE_STORE_DUPLICATE_ID" }
            result += record
        }
        return result.sortedByDescending { it.updatedAtEpochMs }
    }

    private fun persist(context: Context, records: List<UpdateAttemptRecord>) {
        require(records.size <= MAX_RECORDS) { "UPDATE_STORE_RECORD_LIMIT" }
        val jsonRecords = JSONArray()
        records.forEach { record ->
            validate(record)
            jsonRecords.put(JSONObject()
                .put("id", record.id)
                .put("started_at", record.startedAtEpochMs)
                .put("updated_at", record.updatedAtEpochMs)
                .putNullable("previous_version_name", record.previousVersionName)
                .putNullable("previous_version_code", record.previousVersionCode)
                .putNullable("target_version_name", record.targetVersionName)
                .putNullable("target_version_code", record.targetVersionCode)
                .putNullable("release_tag", record.releaseTag)
                .put("channel", record.channel.name)
                .putNullable("source_commit", record.sourceCommit)
                .putNullable("workflow_run_id", record.workflowRunId)
                .putNullable("asset_name", record.assetName)
                .put("downloaded_bytes", record.downloadedBytes)
                .putNullable("expected_sha256", record.expectedSha256)
                .putNullable("observed_sha256", record.observedSha256)
                .putNullable("signing_certificate_sha256", record.signingCertificateSha256)
                .put("state", record.state.name)
                .putNullable("reason_code", record.reasonCode))
        }
        val plaintext = JSONObject().put("format", 1).put("records", jsonRecords)
            .toString().toByteArray(Charsets.UTF_8)
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "UPDATE_STORE_SIZE_INVALID" }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(AAD)
        val encrypted = cipher.doFinal(plaintext)
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)
        require(packed.size <= MAX_PACKED_BYTES) { "UPDATE_STORE_SIZE_INVALID" }

        val atomic = atomicFile(context)
        val output = atomic.startWrite()
        try {
            output.write(packed)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun validate(record: UpdateAttemptRecord) {
        require(record.id.length <= 128 && record.id.matches(Regex("[A-Za-z0-9._-]+"))) {
            "UPDATE_ATTEMPT_ID_INVALID"
        }
        require(record.assetName == null ||
            (record.assetName.length <= 160 && !record.assetName.contains('/') &&
                !record.assetName.contains("\\") && !record.assetName.contains("://"))) {
            "UPDATE_ASSET_NAME_INVALID"
        }
        require(record.releaseTag == null || record.releaseTag.length <= 128) {
            "UPDATE_RELEASE_TAG_INVALID"
        }
        require(record.sourceCommit == null ||
            record.sourceCommit.matches(Regex("(?i)[a-f0-9]{7,64}"))) {
            "UPDATE_SOURCE_COMMIT_INVALID"
        }
        require(record.reasonCode == null || record.reasonCode.matches(Regex("[A-Z0-9_]{1,64}"))) {
            "UPDATE_REASON_CODE_INVALID"
        }
    }

    private fun atomicFile(context: Context) =
        AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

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
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun JSONObject.optionalString(name: String): String? =
        if (!has(name) || isNull(name)) null else getString(name)

    private fun JSONObject.optionalLong(name: String): Long? =
        if (!has(name) || isNull(name)) null else getLong(name)

    private fun JSONObject.putNullable(name: String, value: Any?): JSONObject =
        put(name, value ?: JSONObject.NULL)
}
