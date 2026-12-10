package com.kotestrategyz.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MtProxyCryptoSessionTest {
    @Test
    fun createsObfuscatedInitAndKeepsBidirectionalCipherState() {
        val secret = ByteArray(16) { (it + 1).toByte() }
        val dc = MtProtoInit(
            dcId = 4,
            isMedia = true,
            transport = MtProtoTransport.INTERMEDIATE,
            encryptedKeyIvSeed = ByteArray(48),
        )
        val session = MtProxyCryptoSession.create(dc, secret)
        val init = session.proxyInit

        assertEquals(64, init.size)
        assertTrue(init[0] != 0xef.toByte())
        val decodedTail = decryptInitTail(init, secret)
        assertEquals(0xeeeeeeee.toInt(), ByteBuffer.wrap(decodedTail, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(-4, ByteBuffer.wrap(decodedTail, 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt())

        val outboundPlain = "mtproxy-outbound-check".toByteArray()
        val outboundCipher = session.encryptToProxy(outboundPlain)
        assertContentEquals(outboundPlain, peerDecrypt(init, secret, outboundCipher))

        val inboundPlain = "mtproxy-inbound-check".toByteArray()
        val inboundCipher = peerEncrypt(init, secret, inboundPlain)
        assertContentEquals(inboundPlain, session.decryptFromProxy(inboundCipher))
    }

    @Test
    fun ddPrefixedSecretForcesPaddedIntermediate() {
        val secret = byteArrayOf(0xdd.toByte()) + ByteArray(16) { it.toByte() }
        val dc = MtProtoInit(2, false, MtProtoTransport.ABRIDGED, ByteArray(48))
        val session = MtProxyCryptoSession.create(dc, secret)
        val decodedTail = decryptInitTail(session.proxyInit, secret.copyOfRange(1, secret.size))
        assertEquals(
            0xdddddddd.toInt(),
            ByteBuffer.wrap(decodedTail, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int,
        )
    }

    @Test
    fun rejectsUnsupportedSecretLengthsAndPrefixes() {
        val dc = MtProtoInit(2, false, MtProtoTransport.ABRIDGED, ByteArray(48))
        assertFailsWith<IllegalArgumentException> { MtProxyCryptoSession.create(dc, ByteArray(15)) }
        assertFailsWith<IllegalArgumentException> {
            MtProxyCryptoSession.create(dc, byteArrayOf(0xee.toByte()) + ByteArray(16))
        }
    }

    private fun decryptInitTail(init: ByteArray, secret: ByteArray): ByteArray {
        val key = sha256(init.copyOfRange(8, 40) + secret)
        val iv = init.copyOfRange(40, 56)
        return cipher(key, iv, Cipher.DECRYPT_MODE).run {
            update(ByteArray(56))
            doFinal(init.copyOfRange(56, 64))
        }
    }

    private fun peerDecrypt(init: ByteArray, secret: ByteArray, data: ByteArray): ByteArray {
        val key = sha256(init.copyOfRange(8, 40) + secret)
        val iv = init.copyOfRange(40, 56)
        return cipher(key, iv, Cipher.DECRYPT_MODE).run {
            update(ByteArray(64))
            doFinal(data)
        }
    }

    private fun peerEncrypt(init: ByteArray, secret: ByteArray, data: ByteArray): ByteArray {
        val reversed = init.reversedArray()
        val key = sha256(reversed.copyOfRange(8, 40) + secret)
        val iv = reversed.copyOfRange(40, 56)
        return cipher(key, iv, Cipher.ENCRYPT_MODE).doFinal(data)
    }

    private fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    private fun cipher(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
}
