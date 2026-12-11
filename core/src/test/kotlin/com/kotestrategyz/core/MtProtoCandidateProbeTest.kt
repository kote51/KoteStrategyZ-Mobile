package com.kotestrategyz.core

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MtProtoCandidateProbeTest {
    private val secret = ByteArray(16) { (it * 7 + 3).toByte() }

    @Test
    fun upstreamInitIsAcceptedByNoSecretServer() {
        val clientInit = MtProtoProbeHandshake.create(
            secret, 2, MtProtoTransport.INTERMEDIATE,
            random = SecureRandom(byteArrayOf(1, 2, 3, 4)),
        )
        val session = assertNotNull(MtProtoCryptoSession.create(clientInit, secret))
        val init = session.relayInit
        assertEquals(64, init.size)

        // Telegram derives the upstream obfuscation key directly from relayInit,
        // without the local proxy secret.
        val dec = aesCtr(
            init.copyOfRange(8, 40),
            init.copyOfRange(40, 56),
            Cipher.DECRYPT_MODE,
        ).doFinal(init)

        assertContentEquals(
            byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte()),
            dec.copyOfRange(56, 60),
        )
        assertEquals(
            2,
            (dec[60].toInt() and 0xff) or ((dec[61].toInt() and 0xff) shl 8),
        )

        val plainReqPq = MtProtoPlainProbe.buildReqPq(
            MtProtoTransport.INTERMEDIATE, MtProtoPlainProbe.newNonce(),
        )
        val encryptedReqPq = session.encryptToTelegram(plainReqPq)
        val serverDecryptor = aesCtr(
            init.copyOfRange(8, 40),
            init.copyOfRange(40, 56),
            Cipher.DECRYPT_MODE,
        ).apply { update(ByteArray(64)) }
        assertContentEquals(plainReqPq, serverDecryptor.doFinal(encryptedReqPq))
    }

    @Test
    fun websocketCandidateWritesRelayInitAndReqPqAsSeparateBinaryMessages() {
        val clientInit = MtProtoProbeHandshake.create(secret, 2, MtProtoTransport.INTERMEDIATE)
        val session = assertNotNull(MtProtoCryptoSession.create(clientInit, secret))
        val plainReqPq = MtProtoPlainProbe.buildReqPq(
            MtProtoTransport.INTERMEDIATE, MtProtoPlainProbe.newNonce(),
        )
        val encryptedReqPq = session.encryptToTelegram(plainReqPq)
        val frames = mutableListOf<ByteArray>()

        MtProtoCandidateProbe.writeUpstream(
            session, MtProtoTransport.INTERMEDIATE, encryptedReqPq, plainReqPq, websocket = true,
        ) { frames += it.copyOf() }

        assertEquals(2, frames.size)
        assertContentEquals(session.relayInit, frames[0])
        assertEquals(64, frames[0].size)
        assertFalse(frames[0].contentEquals(clientInit))
        assertContentEquals(encryptedReqPq, frames[1])
    }

    @Test
    fun nativeTcpCandidateWritesRelayInitBeforeEncryptedReqPq() {
        val clientInit = MtProtoProbeHandshake.create(secret, 2, MtProtoTransport.INTERMEDIATE)
        val session = assertNotNull(MtProtoCryptoSession.create(clientInit, secret))
        val plainReqPq = MtProtoPlainProbe.buildReqPq(
            MtProtoTransport.INTERMEDIATE, MtProtoPlainProbe.newNonce(),
        )
        val encryptedReqPq = session.encryptToTelegram(plainReqPq)
        val writes = mutableListOf<ByteArray>()

        MtProtoCandidateProbe.writeUpstream(
            session, MtProtoTransport.INTERMEDIATE, encryptedReqPq, plainReqPq, websocket = false,
        ) { writes += it.copyOf() }

        assertEquals(2, writes.size)
        assertContentEquals(session.relayInit, writes[0])
        assertEquals(64, writes[0].size)
        assertFalse(writes[0].contentEquals(clientInit))
        assertContentEquals(encryptedReqPq, writes[1])
        assertTrue((writes[0] + writes[1]).copyOfRange(0, 64).contentEquals(session.relayInit))
    }

    private fun aesCtr(key: ByteArray, iv: ByteArray, mode: Int): Cipher =
        Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
}
