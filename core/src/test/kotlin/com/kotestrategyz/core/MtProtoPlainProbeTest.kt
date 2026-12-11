package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MtProtoPlainProbeTest {
    private val secret = ByteArray(16) { (it * 11 + 3).toByte() }

    @Test
    fun reqPqHasExpectedLayout() {
        val nonce = ByteArray(16) { it.toByte() }
        val packet = MtProtoPlainProbe.buildReqPq(
            MtProtoTransport.INTERMEDIATE, nonce, nowSeconds = 1_700_000_000L,
        )
        assertEquals(44, packet.size)
        assertContentEquals(byteArrayOf(40, 0, 0, 0), packet.copyOfRange(0, 4))
        assertEquals(20, packet[4 + 16].toInt())
        assertContentEquals(
            byteArrayOf(0xf1.toByte(), 0x8e.toByte(), 0x7e, 0xbe.toByte()),
            packet.copyOfRange(4 + 20, 4 + 24),
        )
        assertContentEquals(nonce, packet.copyOfRange(4 + 24, 4 + 40))
        assertEquals(41, MtProtoPlainProbe.minReplySize(MtProtoTransport.ABRIDGED))
        assertEquals(44, MtProtoPlainProbe.minReplySize(MtProtoTransport.INTERMEDIATE))
    }

    @Test
    fun expectedFrameSizeConsumesTheEntireResPqForIntermediateAndAbridged() {
        val nonce = MtProtoPlainProbe.newNonce()
        val intermediate = fakeResPq(nonce)
        assertEquals(intermediate.size, MtProtoPlainProbe.expectedFrameSize(intermediate, MtProtoTransport.INTERMEDIATE))

        val body = intermediate.copyOfRange(4, intermediate.size)
        val abridged = ByteArray(1 + body.size)
        abridged[0] = (body.size / 4).toByte()
        body.copyInto(abridged, 1)
        assertEquals(abridged.size, MtProtoPlainProbe.expectedFrameSize(abridged, MtProtoTransport.ABRIDGED))
        assertEquals(null, MtProtoPlainProbe.expectedFrameSize(byteArrayOf(0x7f), MtProtoTransport.ABRIDGED))
        assertEquals(null, MtProtoPlainProbe.expectedFrameSize(byteArrayOf(0xff.toByte(), 0xff.toByte(), 0x7f, 0x7f), MtProtoTransport.INTERMEDIATE))
    }

    @Test
    fun probeClientStaysInSyncWithProxySessionAndResPqIsRecognised() {
        val init = MtProtoProbeHandshake.create(secret, 2, MtProtoTransport.INTERMEDIATE)
        val client = MtProtoProbeClient(init, secret)
        val session = assertNotNull(MtProtoCryptoSession.create(init, secret))
        val nonce = MtProtoPlainProbe.newNonce()

        val request = MtProtoPlainProbe.buildReqPq(MtProtoTransport.INTERMEDIATE, nonce)
        assertContentEquals(request, session.decryptFromClient(client.encrypt(request)))

        val reply = fakeResPq(nonce)
        val decoded = client.decrypt(session.encryptToClient(reply))
        assertTrue(MtProtoPlainProbe.isResPq(decoded, MtProtoTransport.INTERMEDIATE, nonce))
        assertFalse(MtProtoPlainProbe.isResPq(decoded, MtProtoTransport.INTERMEDIATE, ByteArray(16)))
    }

    @Test
    fun silentOrTruncatedRepliesAreRejected() {
        val nonce = MtProtoPlainProbe.newNonce()
        assertFalse(MtProtoPlainProbe.isResPq(ByteArray(0), MtProtoTransport.INTERMEDIATE, nonce))
        assertFalse(MtProtoPlainProbe.isResPq(ByteArray(43), MtProtoTransport.INTERMEDIATE, nonce))
    }

    private fun fakeResPq(nonce: ByteArray): ByteArray {
        val body = ByteArray(84)
        body[20] = 0x63
        body[21] = 0x24
        body[22] = 0x16
        body[23] = 0x05
        nonce.copyInto(body, 24)
        val frame = ByteArray(4 + body.size)
        frame[0] = body.size.toByte()
        body.copyInto(frame, 4)
        return frame
    }
}
