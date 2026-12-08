package com.kotestrategyz.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Stateful MTProto obfuscation ciphers for one client <-> relay session.
 * A session is single-flow and must not be shared between Telegram clients.
 */
class MtProtoCryptoSession private constructor(
    val clientInit: MtProtoInit,
    val relayInit: ByteArray,
    private val clientDecryptor: Cipher,
    private val clientEncryptor: Cipher,
    private val relayEncryptor: Cipher,
    private val relayDecryptor: Cipher,
) {
    @Synchronized
    fun decryptFromClient(data: ByteArray): ByteArray = update(clientDecryptor, data)

    @Synchronized
    fun encryptToClient(data: ByteArray): ByteArray = update(clientEncryptor, data)

    @Synchronized
    fun encryptToTelegram(data: ByteArray): ByteArray = update(relayEncryptor, data)

    @Synchronized
    fun decryptFromTelegram(data: ByteArray): ByteArray = update(relayDecryptor, data)

    companion object {
        fun create(
            clientHandshake: ByteArray,
            secret: ByteArray,
            random: SecureRandom = SecureRandom(),
        ): MtProtoCryptoSession? {
            val parsed = MtProtoHandshakeInspector.inspect(clientHandshake, secret) ?: return null
            return runCatching { create(parsed, secret, random) }.getOrNull()
        }

        private fun create(
            parsed: MtProtoInit,
            secret: ByteArray,
            random: SecureRandom,
        ): MtProtoCryptoSession {
            require(secret.size == MtProtoHandshakeInspector.SECRET_SIZE)
            val clientSeed = parsed.encryptedKeyIvSeed
            val clientDecryptor = aesCtr(
                sha256(clientSeed.copyOfRange(0, 32) + secret),
                clientSeed.copyOfRange(32, 48),
                Cipher.DECRYPT_MODE,
            ).also { update(it, ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)) }

            val reverseClientSeed = clientSeed.reversedArray()
            val clientEncryptor = aesCtr(
                sha256(reverseClientSeed.copyOfRange(0, 32) + secret),
                reverseClientSeed.copyOfRange(32, 48),
                Cipher.ENCRYPT_MODE,
            )

            val relayInit = generateRelayInit(parsed, random)
            val relaySeed = relayInit.copyOfRange(8, 56)
            val relayEncryptor = aesCtr(
                relaySeed.copyOfRange(0, 32),
                relaySeed.copyOfRange(32, 48),
                Cipher.ENCRYPT_MODE,
            ).also { update(it, ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)) }

            val reverseRelaySeed = relaySeed.reversedArray()
            val relayDecryptor = aesCtr(
                reverseRelaySeed.copyOfRange(0, 32),
                reverseRelaySeed.copyOfRange(32, 48),
                Cipher.DECRYPT_MODE,
            )

            return MtProtoCryptoSession(
                parsed, relayInit, clientDecryptor, clientEncryptor,
                relayEncryptor, relayDecryptor,
            )
        }

        private fun generateRelayInit(parsed: MtProtoInit, random: SecureRandom): ByteArray {
            val packet = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
            do {
                random.nextBytes(packet)
            } while (
                packet[0] == 0xef.toByte() ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x48, 0x45, 0x41, 0x44)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x50, 0x4f, 0x53, 0x54)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x47, 0x45, 0x54, 0x20)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte())) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte())) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x16, 0x03, 0x01, 0x02)) ||
                packet.copyOfRange(0, 4).contentEquals(byteArrayOf(0x4f, 0x50, 0x54, 0x49)) ||
                packet.copyOfRange(4, 8).all { it == 0.toByte() }
            )

            val seed = packet.copyOfRange(8, 56)
            val encryptor = aesCtr(
                seed.copyOfRange(0, 32),
                seed.copyOfRange(32, 48),
                Cipher.ENCRYPT_MODE,
            )
            val encryptedRandom = update(encryptor, packet.copyOf())
            val tail = ByteArray(8)
            parsed.transport.tag.copyInto(tail, 0)
            val signedDc = if (parsed.isMedia) -parsed.dcId else parsed.dcId
            tail[4] = signedDc.toByte()
            tail[5] = (signedDc shr 8).toByte()
            random.nextBytes(tail, 6, 2)
            for (index in 0 until 8) {
                val keyStreamByte = (encryptedRandom[56 + index].toInt() xor packet[56 + index].toInt()).toByte()
                packet[56 + index] = (tail[index].toInt() xor keyStreamByte.toInt()).toByte()
            }
            return packet
        }

        private fun random.nextBytes(target: ByteArray, offset: Int, length: Int) {
            val bytes = ByteArray(length)
            nextBytes(bytes)
            bytes.copyInto(target, offset)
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
