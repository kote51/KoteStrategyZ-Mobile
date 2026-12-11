package com.kotestrategyz.core

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MtProtoCryptoSessionTest {
    private val secret = ByteArray(16) { (it * 11 + 5).toByte() }

    @Test
    fun createsRelayInitAndMaintainsIndependentDirectionalCipherStreams() {
        val clientInit = fixture()
        val session = assertNotNull(
            MtProtoCryptoSession.create(clientInit, secret, SecureRandom(byteArrayOf(1, 2, 3, 4)))
        )

        val clientSeed = clientInit.copyOfRange(8, 56)
        val clientToProxyCipher = aesCtr(
            MessageDigest.getInstance("SHA-256").digest(clientSeed.copyOfRange(0, 32) + secret),
            clientSeed.copyOfRange(32, 48),
            Cipher.ENCRYPT_MODE,
        )
        clientToProxyCipher.update(ByteArray(64))
        val clientPlain = "mtproto-client-to-proxy".toByteArray()
        assertContentEquals(clientPlain, session.decryptFromClient(clientToProxyCipher.update(clientPlain)))

        val proxyToClientPlain = "mtproto-proxy-to-client".toByteArray()
        val reverseClientSeed = clientSeed.reversedArray()
        val expectedClientCipher = aesCtr(
            MessageDigest.getInstance("SHA-256").digest(reverseClientSeed.copyOfRange(0, 32) + secret),
            reverseClientSeed.copyOfRange(32, 48),
            Cipher.ENCRYPT_MODE,
        ).update(proxyToClientPlain)
        assertContentEquals(expectedClientCipher, session.encryptToClient(proxyToClientPlain))

        val relaySeed = session.relayInit.copyOfRange(8, 56)
        val relayPlain = decryptRelayInit(session.relayInit)
        assertContentEquals(MtProtoTransport.INTERMEDIATE.tag, relayPlain.copyOfRange(56, 60))
        assertContentEquals(byteArrayOf(0x03, 0x00), relayPlain.copyOfRange(60, 62))

        val toTelegramPlain = "proxy-to-telegram".toByteArray()
        val expectedTelegramCipher = aesCtr(
            relaySeed.copyOfRange(0, 32), relaySeed.copyOfRange(32, 48), Cipher.ENCRYPT_MODE,
        ).apply { update(ByteArray(64)) }.update(toTelegramPlain)
        assertContentEquals(expectedTelegramCipher, session.encryptToTelegram(toTelegramPlain))

        val reverseRelaySeed = relaySeed.reversedArray()
        val serverEncryptor = aesCtr(
            reverseRelaySeed.copyOfRange(0, 32),
            reverseRelaySeed.copyOfRange(32, 48),
            Cipher.ENCRYPT_MODE,
        )
        // The server's first 64 encrypted bytes are the Obfuscated2 handshake.
        // Decrypting them must advance the same inbound stream used for MTProto.
        val serverHandshakePlain = ByteArray(64) { (it * 3 + 1).toByte() }
        val encryptedServerHandshake = serverEncryptor.update(serverHandshakePlain)
        assertContentEquals(serverHandshakePlain, session.decryptFromTelegram(encryptedServerHandshake))

        val fromTelegramPlain = "telegram-to-proxy".toByteArray()
        val telegramCipher = serverEncryptor.update(fromTelegramPlain)
        assertContentEquals(fromTelegramPlain, session.decryptFromTelegram(telegramCipher))
    }

    @Test
    fun refusesInvalidClientHandshake() {
        assertNull(MtProtoCryptoSession.create(ByteArray(64), secret))
    }

    private fun fixture(): ByteArray {
        val random = Random(7654)
        val seed = ByteArray(48).also { random.nextBytes(it) }
        val key = MessageDigest.getInstance("SHA-256").digest(seed.copyOfRange(0, 32) + secret)
        val iv = seed.copyOfRange(32, 48)
        val stream = aesCtr(key, iv, Cipher.ENCRYPT_MODE).doFinal(ByteArray(64))
        val plain = ByteArray(64).also { random.nextBytes(it) }
        for (i in 0 until 48) plain[i + 8] = (seed[i].toInt() xor stream[i + 8].toInt()).toByte()
        MtProtoTransport.INTERMEDIATE.tag.copyInto(plain, 56)
        plain[60] = 3
        plain[61] = 0
        return aesCtr(key, iv, Cipher.ENCRYPT_MODE).doFinal(plain)
    }

    private fun decryptRelayInit(packet: ByteArray): ByteArray {
        val seed = packet.copyOfRange(8, 56)
        return aesCtr(seed.copyOfRange(0, 32), seed.copyOfRange(32, 48), Cipher.DECRYPT_MODE)
            .doFinal(packet)
    }

    private fun aesCtr(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
}
