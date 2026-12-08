package com.kotestrategyz.core

import java.io.ByteArrayOutputStream

/**
 * Splits a decrypted MTProto byte stream into original packet boundaries while
 * returning the matching encrypted slices for WebSocket binary frames.
 */
class MtProtoPacketSplitter(
    private val transport: MtProtoTransport,
    private val maxBufferedBytes: Int = 16 * 1024 * 1024,
) {
    private var cipherBuffer = ByteArray(0)
    private var plainBuffer = ByteArray(0)
    private var splittingEnabled = true

    init {
        require(maxBufferedBytes > 0)
    }

    @Synchronized
    fun split(cipherChunk: ByteArray, plainChunk: ByteArray): List<ByteArray> {
        require(cipherChunk.size == plainChunk.size) { "Cipher and plaintext chunks must have equal lengths" }
        if (cipherChunk.isEmpty()) return emptyList()
        if (!splittingEnabled) return listOf(cipherChunk.copyOf())

        cipherBuffer += cipherChunk
        plainBuffer += plainChunk
        if (cipherBuffer.size > maxBufferedBytes) return disableAndFlush()

        val packets = ArrayList<ByteArray>()
        var offset = 0
        while (offset < plainBuffer.size) {
            val packetLength = nextPacketLength(offset, plainBuffer.size - offset) ?: break
            if (packetLength <= 0 || packetLength > maxBufferedBytes) return disableAndFlush(packets, offset)
            if (plainBuffer.size - offset < packetLength) break
            packets += cipherBuffer.copyOfRange(offset, offset + packetLength)
            offset += packetLength
        }

        if (offset > 0) {
            cipherBuffer = cipherBuffer.copyOfRange(offset, cipherBuffer.size)
            plainBuffer = plainBuffer.copyOfRange(offset, plainBuffer.size)
        }
        return packets
    }

    @Synchronized
    fun flush(): List<ByteArray> {
        if (cipherBuffer.isEmpty()) return emptyList()
        val tail = cipherBuffer
        cipherBuffer = ByteArray(0)
        plainBuffer = ByteArray(0)
        return listOf(tail)
    }

    private fun nextPacketLength(offset: Int, available: Int): Int? {
        return when (transport) {
            MtProtoTransport.ABRIDGED -> abridgedPacketLength(offset, available)
            MtProtoTransport.INTERMEDIATE,
            MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE -> intermediatePacketLength(offset, available)
        }
    }

    private fun abridgedPacketLength(offset: Int, available: Int): Int? {
        if (available < 1) return null
        val first = plainBuffer[offset].toInt() and 0xff
        val headerLength: Int
        val payloadLength: Int
        if (first == 0x7f || first == 0xff) {
            if (available < 4) return null
            payloadLength = (plainBuffer[offset + 1].toInt() and 0xff) or
                ((plainBuffer[offset + 2].toInt() and 0xff) shl 8) or
                ((plainBuffer[offset + 3].toInt() and 0xff) shl 16)
            headerLength = 4
            if (payloadLength > maxBufferedBytes / 4) return -1
            return headerLength + payloadLength * 4
        }
        payloadLength = (first and 0x7f) * 4
        headerLength = 1
        if (payloadLength == 0) return -1
        return headerLength + payloadLength
    }

    private fun intermediatePacketLength(offset: Int, available: Int): Int? {
        if (available < 4) return null
        val rawLength = (plainBuffer[offset].toLong() and 0xff) or
            ((plainBuffer[offset + 1].toLong() and 0xff) shl 8) or
            ((plainBuffer[offset + 2].toLong() and 0xff) shl 16) or
            ((plainBuffer[offset + 3].toLong() and 0xff) shl 24)
        val payloadLength = (rawLength and 0x7fffffffL)
        if (payloadLength == 0L || payloadLength > maxBufferedBytes) return -1
        return 4 + payloadLength.toInt()
    }

    private fun disableAndFlush(alreadyParsed: List<ByteArray> = emptyList(), fromOffset: Int = 0): List<ByteArray> {
        splittingEnabled = false
        val result = ArrayList<ByteArray>(alreadyParsed.size + 1)
        result.addAll(alreadyParsed)
        if (fromOffset < cipherBuffer.size) result += cipherBuffer.copyOfRange(fromOffset, cipherBuffer.size)
        cipherBuffer = ByteArray(0)
        plainBuffer = ByteArray(0)
        return result
    }
}
