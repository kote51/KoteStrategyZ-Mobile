package com.kotestrategyz.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.kotestrategyz.core.GeoCatalogSnapshotStore
import com.kotestrategyz.core.StoredGeoCatalog
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM encrypted, app-private last-known-good GeoIP/GeoSite catalog store.
 *
 * The exact signed payload and detached signature are retained byte-for-byte.
 * AtomicFile prevents a partially written candidate from replacing the previous
 * snapshot. Authentication/decryption failures are surfaced to the repository;
 * they are never treated as an empty store.
 */
class AndroidGeoCatalogSnapshotStore(context: Context) : GeoCatalogSnapshotStore {
    private val appContext = context.applicationContext

    override fun load(): StoredGeoCatalog? = synchronized(lock) {
        val atomic = atomicFile()
        val packed = try {
            atomic.openRead().use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(output.size() + count <= MAX_PACKED_BYTES) { "GEO_STORE_SIZE_INVALID" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } catch (_: FileNotFoundException) {
            return@synchronized null
        }
        require(packed.size in (IV_BYTES + TAG_BYTES)..MAX_PACKED_BYTES) { "GEO_STORE_SIZE_INVALID" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES),
        )
        cipher.updateAAD(AAD)
        val plaintext = cipher.doFinal(packed, IV_BYTES, packed.size - IV_BYTES)
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "GEO_STORE_SIZE_INVALID" }
        decode(plaintext)
    }

    override fun writeAtomically(snapshot: StoredGeoCatalog) = synchronized(lock) {
        val plaintext = encode(snapshot)
        require(plaintext.size <= MAX_PLAINTEXT_BYTES) { "GEO_STORE_SIZE_INVALID" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(AAD)
        val encrypted = cipher.doFinal(plaintext)
        val packed = ByteArray(cipher.iv.size + encrypted.size)
        System.arraycopy(cipher.iv, 0, packed, 0, cipher.iv.size)
        System.arraycopy(encrypted, 0, packed, cipher.iv.size, encrypted.size)
        require(packed.size <= MAX_PACKED_BYTES) { "GEO_STORE_SIZE_INVALID" }

        val atomic = atomicFile()
        val output = atomic.startWrite()
        try {
            output.write(packed)
            atomic.finishWrite(output)
        } catch (error: Throwable) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun encode(snapshot: StoredGeoCatalog): ByteArray {
        require(snapshot.revision > 0L) { "GEO_STORE_REVISION_INVALID" }
        require(SHA256_PATTERN.matches(snapshot.payloadSha256)) { "GEO_STORE_DIGEST_INVALID" }
        require(snapshot.payloadBytes.isNotEmpty() &&
            snapshot.payloadBytes.size <= MAX_PAYLOAD_BYTES) { "GEO_STORE_PAYLOAD_SIZE_INVALID" }
        require(snapshot.detachedSignature.isNotEmpty() &&
            snapshot.detachedSignature.size <= MAX_SIGNATURE_BYTES) { "GEO_STORE_SIGNATURE_SIZE_INVALID" }

        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(MAGIC)
            output.writeInt(FORMAT_VERSION)
            output.writeLong(snapshot.revision)
            output.writeUTF(snapshot.payloadSha256.lowercase())
            output.writeInt(snapshot.payloadBytes.size)
            output.writeInt(snapshot.detachedSignature.size)
            output.write(snapshot.payloadBytes)
            output.write(snapshot.detachedSignature)
        }
        return bytes.toByteArray()
    }

    private fun decode(plaintext: ByteArray): StoredGeoCatalog {
        DataInputStream(ByteArrayInputStream(plaintext)).use { input ->
            require(input.readInt() == MAGIC) { "GEO_STORE_FORMAT_INVALID" }
            require(input.readInt() == FORMAT_VERSION) { "GEO_STORE_VERSION_UNSUPPORTED" }
            val revision = input.readLong()
            require(revision > 0L) { "GEO_STORE_REVISION_INVALID" }
            val digest = input.readUTF()
            require(SHA256_PATTERN.matches(digest)) { "GEO_STORE_DIGEST_INVALID" }
            val payloadLength = input.readInt()
            val signatureLength = input.readInt()
            require(payloadLength in 1..MAX_PAYLOAD_BYTES) { "GEO_STORE_PAYLOAD_SIZE_INVALID" }
            require(signatureLength in 1..MAX_SIGNATURE_BYTES) { "GEO_STORE_SIGNATURE_SIZE_INVALID" }
            require(payloadLength.toLong() + signatureLength <= input.available().toLong()) {
                "GEO_STORE_TRUNCATED"
            }
            val payload = ByteArray(payloadLength)
            val signature = ByteArray(signatureLength)
            input.readFully(payload)
            input.readFully(signature)
            require(input.available() == 0) { "GEO_STORE_TRAILING_DATA" }
            return StoredGeoCatalog(revision, payload, signature, digest)
        }
    }

    private fun atomicFile() = AtomicFile(File(appContext.noBackupFilesDir, FILE_NAME))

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

    companion object {
        private const val FILE_NAME = "ksz-geo-catalog-v1.enc"
        private const val KEY_ALIAS = "com.kotestrategyz.mobile.geo.catalog.v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val MAGIC = 0x4B534743 // KSGC
        private const val FORMAT_VERSION = 1
        private const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
        private const val MAX_SIGNATURE_BYTES = 16 * 1024
        private const val MAX_PLAINTEXT_BYTES = MAX_PAYLOAD_BYTES + MAX_SIGNATURE_BYTES + 128
        private const val MAX_PACKED_BYTES = MAX_PLAINTEXT_BYTES + IV_BYTES + TAG_BYTES
        private val AAD = "KSZ-GEO-CATALOG-STORE-V1".toByteArray(Charsets.UTF_8)
        private val SHA256_PATTERN = Regex("^[a-fA-F0-9]{64}$")
        private val lock = Any()
    }
}
