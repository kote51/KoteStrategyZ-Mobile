package com.kotestrategyz.core

import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class MtProtoProbeHandshakeTest {
    @Test
    fun generatedProbeHandshakeIsAcceptedByInspectorAndCryptoSession() {
        val secret = ByteArray(16) { (it * 13 + 7).toByte() }
        for (dcId in listOf(1, 2, 3, 4, 5, 203)) {
            val packet = MtProtoProbeHandshake.create(
                secret = secret,
                dcId = dcId,
                transport = MtProtoTransport.INTERMEDIATE,
                random = SecureRandom(byteArrayOf(1, 2, 3, dcId.toByte())),
            )
            val parsed = assertNotNull(MtProtoHandshakeInspector.inspect(packet, secret))
            assertEquals(dcId, parsed.dcId)
            assertEquals(MtProtoTransport.INTERMEDIATE, parsed.transport)
            val session = assertNotNull(MtProtoCryptoSession.create(packet, secret))
            val serverPlain = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE) { (it * 5 + dcId).toByte() }
            val encryptedReply = session.encryptToClient(serverPlain)
            assertContentEquals(
                serverPlain,
                MtProtoProbeHandshake.decryptServerHandshake(packet, secret, encryptedReply),
            )
        }
    }
    @Test
    fun mediaProbeHandshakeEncodesNegativeDcId() {
        val secret = ByteArray(16) { (it * 9 + 3).toByte() }
        val packet = MtProtoProbeHandshake.create(
            secret = secret,
            dcId = 2,
            transport = MtProtoTransport.INTERMEDIATE,
            isMedia = true,
            random = SecureRandom(byteArrayOf(9, 8, 7, 6)),
        )
        val parsed = assertNotNull(MtProtoHandshakeInspector.inspect(packet, secret))
        assertEquals(2, parsed.dcId)
        kotlin.test.assertTrue(parsed.isMedia)
    }

}
