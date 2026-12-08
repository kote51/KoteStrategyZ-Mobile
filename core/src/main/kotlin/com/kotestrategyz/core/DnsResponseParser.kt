package com.kotestrategyz.core

import java.net.InetAddress

/** An A or AAAA address learned from a DNS response answer section. */
data class DnsAddressRecord(
    val hostname: String,
    val address: String,
    val ttlSeconds: Long,
)

/**
 * Bounded DNS response parser. Supports compressed owner names and extracts
 * IN-class A/AAAA answer records. It never follows compression pointers outside
 * the message and limits pointer hops to reject cycles.
 */
object DnsResponseParser {
    private const val HEADER_SIZE = 12
    private const val MAX_MESSAGE_SIZE = 4096
    private const val TYPE_A = 1
    private const val TYPE_AAAA = 28
    private const val CLASS_IN = 1

    fun addressAnswers(message: ByteArray): List<DnsAddressRecord> {
        if (message.size < HEADER_SIZE || message.size > MAX_MESSAGE_SIZE) return emptyList()
        val flags = u16(message, 2) ?: return emptyList()
        if ((flags and 0x8000) == 0 || (flags and 0x000f) != 0) return emptyList()
        val questions = u16(message, 4) ?: return emptyList()
        val answers = u16(message, 6) ?: return emptyList()
        if (questions > 64 || answers > 256) return emptyList()

        var offset = HEADER_SIZE
        repeat(questions) {
            val name = readName(message, offset) ?: return emptyList()
            offset = name.nextOffset
            if (offset + 4 > message.size) return emptyList()
            offset += 4 // QTYPE + QCLASS
        }

        val result = ArrayList<DnsAddressRecord>()
        repeat(answers) {
            val owner = readName(message, offset) ?: return result
            offset = owner.nextOffset
            if (offset + 10 > message.size) return result
            val type = u16(message, offset) ?: return result
            val recordClass = u16(message, offset + 2) ?: return result
            val ttl = u32(message, offset + 4) ?: return result
            val dataLength = u16(message, offset + 8) ?: return result
            offset += 10
            if (offset + dataLength > message.size) return result

            val expectedLength = when (type) {
                TYPE_A -> 4
                TYPE_AAAA -> 16
                else -> -1
            }
            if (recordClass == CLASS_IN && dataLength == expectedLength) {
                val address = try {
                    InetAddress.getByAddress(message.copyOfRange(offset, offset + dataLength)).hostAddress
                } catch (_: Exception) {
                    null
                }
                if (address != null) {
                    result.add(DnsAddressRecord(owner.name, address, ttl))
                }
            }
            offset += dataLength
        }
        return result
    }

    private data class ParsedName(val name: String, val nextOffset: Int)

    private fun readName(message: ByteArray, start: Int): ParsedName? {
        if (start !in message.indices) return null
        var offset = start
        var nextOffset = -1
        var jumped = false
        var hops = 0
        var totalLength = 0
        val labels = ArrayList<String>()
        val visited = HashSet<Int>()

        while (offset < message.size) {
            val length = message[offset].toInt() and 0xff
            if (length == 0) {
                if (!jumped) nextOffset = offset + 1
                break
            }
            if ((length and 0xc0) == 0xc0) {
                if (offset + 1 >= message.size) return null
                val pointer = ((length and 0x3f) shl 8) or (message[offset + 1].toInt() and 0xff)
                if (pointer >= message.size || !visited.add(pointer) || ++hops > 16) return null
                if (!jumped) nextOffset = offset + 2
                jumped = true
                offset = pointer
                continue
            }
            if ((length and 0xc0) != 0 || length > 63 || offset + 1 + length > message.size) return null
            val bytes = message.copyOfRange(offset + 1, offset + 1 + length)
            if (bytes.any { (it.toInt() and 0xff) !in 0x21..0x7e }) return null
            labels.add(bytes.toString(Charsets.US_ASCII))
            totalLength += length + 1
            if (totalLength > 253) return null
            offset += length + 1
            if (!jumped) nextOffset = offset
        }
        if (labels.isEmpty() || nextOffset < 0) return null
        return ParsedName(labels.joinToString(".").lowercase(), nextOffset)
    }

    private fun u16(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > data.size) return null
        return ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
    }

    private fun u32(data: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset + 4 > data.size) return null
        return ((data[offset].toLong() and 0xff) shl 24) or
            ((data[offset + 1].toLong() and 0xff) shl 16) or
            ((data[offset + 2].toLong() and 0xff) shl 8) or
            (data[offset + 3].toLong() and 0xff)
    }
}
