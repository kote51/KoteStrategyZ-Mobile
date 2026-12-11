package com.kotestrategyz.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Creates an ephemeral obfuscated2 client init for an active MTProto transport
 * probe. The supplied secret is probe-local; it is not the Telegram account key.
 */
object MtProtoProbeHandshake {
    fun create(
        secret: ByteArray,
        dcId: Int,
        transport: MtProtoTransport = MtProtoTransport.INTERMEDIATE,
        isMedia: Boolean = false,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        require(secret.size == MtProtoHandshakeInspector.SECRET_SIZE) { "MTProto probe secret must be 16 bytes" }
        require(dcId in 1..5 || dcId == 203) { "Unsupported Telegram DC: $dcId" }

        val seed = ByteArray(48).also(random::nextBytes)
        val key = MessageDigest.getInstance("SHA-256")
            .digest(seed.copyOfRange(0, 32) + secret)
        val iv = seed.copyOfRange(32, 48)
        val stream = aesCtr(key, iv, Cipher.ENCRYPT_MODE).doFinal(ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE))
        val plain = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE).also(random::nextBytes)

        for (index in seed.indices) {
            plain[index + 8] = (seed[index].toInt() xor stream[index + 8].toInt()).toByte()
        }
        transport.tag.copyInto(plain, 56)
        val signedDcId = if (isMedia) -dcId else dcId
        plain[60] = signedDcId.toByte()
        plain[61] = (signedDcId shr 8).toByte()

        return aesCtr(key, iv, Cipher.ENCRYPT_MODE).doFinal(plain)
    }

    /** Decrypts the 64-byte obfuscated2 server reply for a probe client. */
    fun decryptServerHandshake(
        clientInit: ByteArray,
        secret: ByteArray,
        encryptedResponse: ByteArray,
    ): ByteArray {
        require(clientInit.size == MtProtoHandshakeInspector.HANDSHAKE_SIZE)
        require(secret.size == MtProtoHandshakeInspector.SECRET_SIZE)
        require(encryptedResponse.size == MtProtoHandshakeInspector.HANDSHAKE_SIZE)
        val seed = clientInit.copyOfRange(8, 56).reversedArray()
        val key = MessageDigest.getInstance("SHA-256")
            .digest(seed.copyOfRange(0, 32) + secret)
        val iv = seed.copyOfRange(32, 48)
        return aesCtr(key, iv, Cipher.DECRYPT_MODE).doFinal(encryptedResponse)
    }

    private fun aesCtr(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
}

/** Stateful client-side obfuscated2 cipher continuation for protocol probes. */
class MtProtoProbeClient(clientInit: ByteArray, secret: ByteArray) {
    private val encryptor: Cipher
    private val decryptor: Cipher

    init {
        require(clientInit.size == MtProtoHandshakeInspector.HANDSHAKE_SIZE)
        require(secret.size == MtProtoHandshakeInspector.SECRET_SIZE)
        val seed = clientInit.copyOfRange(8, 56)
        encryptor = probeCipher(seed, secret, Cipher.ENCRYPT_MODE)
        // The init consumed the first 64 bytes of the client-to-proxy stream.
        encryptor.update(ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE))
        decryptor = probeCipher(seed.reversedArray(), secret, Cipher.DECRYPT_MODE)
    }

    fun encrypt(data: ByteArray): ByteArray = encryptor.update(data) ?: ByteArray(0)
    fun decrypt(data: ByteArray): ByteArray = decryptor.update(data) ?: ByteArray(0)

    private fun probeCipher(seed: ByteArray, secret: ByteArray, mode: Int): Cipher {
        val key = MessageDigest.getInstance("SHA-256").digest(seed.copyOfRange(0, 32) + secret)
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(seed.copyOfRange(32, 48)))
        }
    }
}
