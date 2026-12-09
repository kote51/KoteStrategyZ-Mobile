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
}
