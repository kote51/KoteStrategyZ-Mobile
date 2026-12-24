package com.kotestrategyz.core

/**
 * Bounded parsers for hostnames visible in plaintext DNS questions and TLS
 * ClientHello records. These helpers do not inspect encrypted DNS, ECH, QUIC,
 * or arbitrary TCP streams; callers must assemble a complete handshake first.
 */
object HostnameExtractor {
    private const val DNS_HEADER_SIZE = 12
    private const val MAX_DNS_PACKET = 4096
    private const val MAX_TLS_RECORD = 18_432
    private const val TLS_HANDSHAKE = 22
    private const val TLS_CLIENT_HELLO = 1
    private const val EXT_SERVER_NAME = 0

    /** Returns the first DNS question name, or null for malformed/non-query packets. */
    fun dnsQuestionHostname(packet: ByteArray): String? {
        if (packet.size < DNS_HEADER_SIZE || packet.size > MAX_DNS_PACKET) return null
        val flags = u16(packet, 2) ?: return null
        if ((flags and 0x8000) != 0) return null // response, not query
        val questions = u16(packet, 4) ?: return null
        if (questions < 1) return null

        var offset = DNS_HEADER_SIZE
        val labels = ArrayList<String>()
        var totalLength = 0
        while (offset < packet.size) {
            val length = packet[offset].toInt() and 0xff
            offset++
            if (length == 0) break
            // Compression pointers are not expected in a question name. Reject
            // them rather than following potentially cyclic/out-of-range offsets.
            if ((length and 0xc0) != 0 || length > 63) return null
            if (offset + length > packet.size) return null
            val labelBytes = packet.copyOfRange(offset, offset + length)
            if (labelBytes.any { (it.toInt() and 0xff) !in 0x21..0x7e }) return null
            val label = labelBytes.toString(Charsets.US_ASCII)
            labels.add(label)
            totalLength += length + 1
            if (totalLength > 253) return null
            offset += length
        }
        if (labels.isEmpty() || offset + 4 > packet.size) return null
        return labels.joinToString(".").takeIf { it.isNotBlank() }
    }

    /**
     * Extracts SNI from one complete TLS handshake record containing a
     * ClientHello. Returns null for fragmentation, malformed data, or no SNI.
     */
    fun tlsClientHelloServerName(record: ByteArray): String? {
        if (record.size < 9 || record.size > MAX_TLS_RECORD) return null
        if ((record[0].toInt() and 0xff) != TLS_HANDSHAKE) return null
        val recordLength = u16(record, 3) ?: return null
        if (recordLength + 5 != record.size) return null
        if ((record[5].toInt() and 0xff) != TLS_CLIENT_HELLO) return null

        val helloLength = u24(record, 6) ?: return null
        if (helloLength + 4 != recordLength) return null
        var p = 9
        if (p + 34 > record.size) return null // legacy_version + random
        p += 34

        val sessionLength = byteAt(record, p++) ?: return null
        p += sessionLength
        if (p + 2 > record.size) return null
        val cipherLength = u16(record, p) ?: return null
        p += 2 + cipherLength
        val compressionLength = byteAt(record, p++) ?: return null
        p += compressionLength
        if (p + 2 > record.size) return null
        val extensionsLength = u16(record, p) ?: return null
        p += 2
        val extensionsEnd = p + extensionsLength
        if (extensionsEnd != record.size || extensionsEnd < p) return null

        while (p + 4 <= extensionsEnd) {
            val type = u16(record, p) ?: return null
            val length = u16(record, p + 2) ?: return null
            p += 4
            val end = p + length
            if (end > extensionsEnd) return null
            if (type == EXT_SERVER_NAME) {
                if (length < 5) return null
                val listLength = u16(record, p) ?: return null
                var q = p + 2
                val listEnd = q + listLength
                if (listEnd != end) return null
                while (q + 3 <= listEnd) {
                    val nameType = byteAt(record, q++) ?: return null
                    val nameLength = u16(record, q) ?: return null
                    q += 2
                    if (q + nameLength > listEnd) return null
                    if (nameType == 0 && nameLength in 1..253) {
                        val bytes = record.copyOfRange(q, q + nameLength)
                        if (bytes.any { (it.toInt() and 0xff) !in 0x21..0x7e }) return null
                        return bytes.toString(Charsets.US_ASCII)
                    }
                    q += nameLength
                }
                return null
            }
            p = end
        }
        return null
    }

    private fun byteAt(data: ByteArray, offset: Int): Int? =
        if (offset in data.indices) data[offset].toInt() and 0xff else null

    private fun u16(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > data.size) return null
        return ((data[offset].toInt() and 0xff) shl 8) or
            (data[offset + 1].toInt() and 0xff)
    }

    private fun u24(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 3 > data.size) return null
        return ((data[offset].toInt() and 0xff) shl 16) or
            ((data[offset + 1].toInt() and 0xff) shl 8) or
            (data[offset + 2].toInt() and 0xff)
    }
}
