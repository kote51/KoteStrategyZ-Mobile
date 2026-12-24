package com.kotestrategyz.core

/**
 * Bounded QUIC long-header recognizer.
 *
 * It identifies Initial packets only; it does not decrypt QUIC Initial payloads
 * or claim to extract TLS SNI. Service attribution still comes from a recent,
 * unambiguous DNS A/AAAA answer for the destination IP.
 */
object QuicPacketInspector {
    private const val QUIC_V1 = 0x00000001L
    private const val QUIC_V2 = 0x6b3343cfL
    private const val MAX_CONNECTION_ID = 20

    fun isInitial(packet: ByteArray): Boolean {
        if (packet.size < 7) return false
        val first = packet[0].toInt() and 0xff
        if ((first and 0xc0) != 0xc0) return false // long + fixed bits
        val version = u32(packet, 1) ?: return false
        if (version == 0L) return false // Version Negotiation
        val packetType = (first ushr 4) and 0x03
        val initialType = when (version) {
            QUIC_V1 -> 0
            QUIC_V2 -> 1
            else -> return false
        }
        if (packetType != initialType) return false

        var offset = 5
        val dcidLength = packet[offset++].toInt() and 0xff
        if (dcidLength > MAX_CONNECTION_ID || offset + dcidLength + 1 > packet.size) return false
        offset += dcidLength
        val scidLength = packet[offset++].toInt() and 0xff
        if (scidLength > MAX_CONNECTION_ID || offset + scidLength >= packet.size) return false
        offset += scidLength

        val tokenLength = readVarInt(packet, offset) ?: return false
        offset += tokenLength.second
        if (tokenLength.first > (packet.size - offset).toLong()) return false
        offset += tokenLength.first.toInt()

        val payloadLength = readVarInt(packet, offset) ?: return false
        offset += payloadLength.second
        return payloadLength.first > 0L && payloadLength.first <= (packet.size - offset).toLong()
    }

    private fun readVarInt(data: ByteArray, offset: Int): Pair<Long, Int>? {
        if (offset >= data.size) return null
        val first = data[offset].toInt() and 0xff
        val size = 1 shl (first ushr 6)
        if (offset + size > data.size) return null
        var value = (first and 0x3f).toLong()
        for (index in 1 until size) {
            value = (value shl 8) or (data[offset + index].toLong() and 0xff)
        }
        return value to size
    }

    private fun u32(data: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset + 4 > data.size) return null
        return ((data[offset].toLong() and 0xff) shl 24) or
            ((data[offset + 1].toLong() and 0xff) shl 16) or
            ((data[offset + 2].toLong() and 0xff) shl 8) or
            (data[offset + 3].toLong() and 0xff)
    }
}
