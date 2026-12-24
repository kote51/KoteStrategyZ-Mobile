package com.kotestrategyz.core

import java.security.SecureRandom

/** Plain MTProto req_pq_multi / resPQ exchange used by active health probes. */
object MtProtoPlainProbe {
    const val NONCE_SIZE = 16
    const val MIN_REPLY_SIZE = 44

    private const val MESSAGE_SIZE = 8 + 8 + 4 + 4 + NONCE_SIZE
    private const val REQ_PQ_MULTI = 0xbe7e8ef1L
    private const val RES_PQ = 0x05162463L

    fun newNonce(random: SecureRandom = SecureRandom()): ByteArray =
        ByteArray(NONCE_SIZE).also(random::nextBytes)

    fun minReplySize(transport: MtProtoTransport): Int {
        val headerSize = if (transport == MtProtoTransport.ABRIDGED) 1 else 4
        return headerSize + 8 + 8 + 4 + 4 + NONCE_SIZE
    }

    /** Transport-framed plaintext req_pq_multi, before obfuscation. */
    fun buildReqPq(
        transport: MtProtoTransport,
        nonce: ByteArray,
        nowSeconds: Long = System.currentTimeMillis() / 1000,
    ): ByteArray {
        require(nonce.size == NONCE_SIZE) { "nonce must be 16 bytes" }
        val message = ByteArray(MESSAGE_SIZE)
        // auth_key_id (bytes 0..7) remains zero for an unencrypted message.
        val messageId = nowSeconds shl 32
        for (i in 0 until 8) message[8 + i] = (messageId ushr (8 * i)).toByte()
        message[16] = (4 + NONCE_SIZE).toByte()
        for (i in 0 until 4) message[20 + i] = (REQ_PQ_MULTI ushr (8 * i)).toByte()
        nonce.copyInto(message, 24)
        val header = when (transport) {
            MtProtoTransport.ABRIDGED -> byteArrayOf((MESSAGE_SIZE / 4).toByte())
            else -> byteArrayOf(MESSAGE_SIZE.toByte(), 0, 0, 0)
        }
        return header + message
    }

    /**
     * Returns the total encrypted-frame size from a decrypted transport prefix.
     * The caller must read/decrypt the remaining bytes before reusing the cipher
     * stream; a partial resPQ frame must never leak into the live Telegram relay.
     */
    fun expectedFrameSize(prefix: ByteArray, transport: MtProtoTransport): Int? {
        if (prefix.isEmpty()) return null
        val bodySize = when (transport) {
            MtProtoTransport.INTERMEDIATE, MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE -> {
                if (prefix.size < 4) return null
                (prefix[0].toInt() and 0xff) or
                    ((prefix[1].toInt() and 0xff) shl 8) or
                    ((prefix[2].toInt() and 0xff) shl 16) or
                    ((prefix[3].toInt() and 0xff) shl 24)
            }
            MtProtoTransport.ABRIDGED -> {
                val marker = prefix[0].toInt() and 0xff
                if (marker == 0x7f) {
                    if (prefix.size < 4) return null
                    ((prefix[1].toInt() and 0xff) or
                        ((prefix[2].toInt() and 0xff) shl 8) or
                        ((prefix[3].toInt() and 0xff) shl 16)) * 4
                } else marker * 4
            }
        }
        val headerSize = when (transport) {
            MtProtoTransport.ABRIDGED -> if ((prefix[0].toInt() and 0xff) == 0x7f) 4 else 1
            else -> 4
        }
        if (bodySize < 40 || bodySize > 1_048_576) return null
        return headerSize + bodySize
    }

    /** True when [reply] is a transport-framed resPQ echoing [nonce]. */
    fun isResPq(reply: ByteArray, transport: MtProtoTransport, nonce: ByteArray): Boolean {
        if (nonce.size != NONCE_SIZE || reply.isEmpty()) return false
        val bodyOffset = when (transport) {
            MtProtoTransport.ABRIDGED -> if ((reply[0].toInt() and 0x7f) == 0x7f) 4 else 1
            else -> 4
        }
        if (reply.size < bodyOffset + 8 + 8 + 4 + 4 + NONCE_SIZE) return false
        for (i in 0 until 8) if (reply[bodyOffset + i] != 0.toByte()) return false
        var constructor = 0L
        for (i in 0 until 4) {
            constructor = constructor or ((reply[bodyOffset + 20 + i].toLong() and 0xff) shl (8 * i))
        }
        if (constructor != RES_PQ) return false
        return reply.copyOfRange(bodyOffset + 24, bodyOffset + 24 + NONCE_SIZE).contentEquals(nonce)
    }
}
