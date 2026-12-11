package com.kotestrategyz.core

/**
 * Writes a candidate probe using the same no-secret upstream obfuscation
 * session as the production relay. The sink represents one TCP write or one
 * WebSocket binary message, making wire boundaries directly testable.
 */
object MtProtoCandidateProbe {
    fun writeUpstream(
        session: MtProtoCryptoSession,
        transport: MtProtoTransport,
        encryptedReqPq: ByteArray,
        plainReqPq: ByteArray,
        websocket: Boolean,
        send: (ByteArray) -> Unit,
    ) {
        require(encryptedReqPq.size == plainReqPq.size) {
            "Encrypted and plaintext req_pq lengths must match"
        }
        send(session.relayInit.copyOf())
        if (websocket) {
            MtProtoPacketSplitter(transport)
                .split(encryptedReqPq, plainReqPq)
                .forEach { send(it) }
        } else {
            send(encryptedReqPq.copyOf())
        }
    }
}
