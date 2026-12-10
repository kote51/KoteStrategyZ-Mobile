package com.kotestrategyz.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Per-connection MTProxy obfuscation session.
 *
 * The local Telegram -> KSZ session and this upstream proxy session must remain
 * separate: they use different secrets and independent AES-CTR counters.
 */
class MtProxyCryptoSession private constructor(
    val proxyInit: ByteArray,
    val transport: MtProtoTransport,
    private val encryptor: Cipher,
    private val decryptor: Cipher,
) {
    @Synchronized
    fun encryptToProxy(data: ByteArray): ByteArray = update(encryptor, data)

    @Synchronized
    fun decryptFromProxy(data: ByteArray): ByteArray = update(decryptor, data)

    companion object {
        /**
         * [secret] is the raw MTProxy secret (16 bytes), optionally preceded by
         * 0xdd to force padded-intermediate transport (17 bytes total).
         */
        fun create(
            dc: MtProtoInit,
            secret: ByteArray,
            random: SecureRandom = SecureRandom(),
        ): MtProxyCryptoSession {
            require(secret.size == 16 || secret.size == 17) { "MTProxy secret must be 16 or 17 bytes" }
            if (secret.size == 17) require(secret[0] == 0xdd.toByte()) {
                "Only the 0xdd padded-intermediate MTProxy secret prefix is supported"
            }
            val keySecret = if (secret.size == 17) secret.copyOfRange(1, 17) else secret
            val transport = if (secret.size == 17) {
                MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE
            } else {
                dc.transport
            }
            val init = generateInit(dc, transport, random)
            val reversed = init.reversedArray()

            val encryptKey = sha256(init.copyOfRange(8, 40) + keySecret)
            val encryptIv = init.copyOfRange(40, 56)
            val decryptKey = sha256(reversed.copyOfRange(8, 40) + keySecret)
            val decryptIv = reversed.copyOfRange(40, 56)

            val encryptor = aesCtr(encryptKey, encryptIv, Cipher.ENCRYPT_MODE)
            val encryptedInit = update(encryptor, init)
            val wireInit = init.copyOf().also {
                encryptedInit.copyOfRange(56, 64).copyInto(it, 56)
            }
            val decryptor = aesCtr(decryptKey, decryptIv, Cipher.DECRYPT_MODE)
            return MtProxyCryptoSession(wireInit, transport, encryptor, decryptor)
        }

        private fun generateInit(
            dc: MtProtoInit,
            transport: MtProtoTransport,
            random: SecureRandom,
        ): ByteArray {
            val packet = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
            val signedDc = if (dc.isMedia) -dc.dcId else dc.dcId
            require(signedDc in Short.MIN_VALUE..Short.MAX_VALUE)
            do {
                random.nextBytes(packet)
            } while (
                packet[0] == 0xef.toByte() ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x48, 0x45, 0x41, 0x44)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x50, 0x4f, 0x53, 0x54)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x47, 0x45, 0x54, 0x20)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x4f, 0x50, 0x54, 0x49)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x16, 0x03, 0x01, 0x02)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte())) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte())) ||
                packet.copyOfRange(4, 8).all { it == 0.toByte() }
            )
            transport.tag.copyInto(packet, 56)
            ByteBuffer.wrap(packet, 60, 2).order(ByteOrder.LITTLE_ENDIAN).putShort(signedDc.toShort())
            val tail = ByteArray(2).also(random::nextBytes)
            tail.copyInto(packet, 62)
            return packet
        }

        private fun sha256(data: ByteArray): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(data)

        private fun aesCtr(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
            Cipher.getInstance("AES/CTR/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            }

        private fun update(cipher: Cipher, data: ByteArray): ByteArray =
            if (data.isEmpty()) ByteArray(0) else cipher.update(data) ?: ByteArray(0)
    }
}
