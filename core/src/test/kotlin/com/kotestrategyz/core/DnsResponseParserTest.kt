package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DnsResponseParserTest {
    @Test
    fun extractsCompressedAAnswer() {
        val packet = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(), // id, standard successful response
            0, 1, 0, 1, 0, 0, 0, 0, // counts
            7, 'd'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte(), 'c'.code.toByte(),
            'o'.code.toByte(), 'r'.code.toByte(), 'd'.code.toByte(),
            3, 'c'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(), 0,
            0, 1, 0, 1, // question A IN
            0xc0.toByte(), 0x0c, // answer owner pointer to question
            0, 1, 0, 1, // A IN
            0, 0, 0, 60, // TTL
            0, 4, 162.toByte(), 159.toByte(), 134.toByte(), 1, // 162.159.134.1
        )
        val records = DnsResponseParser.addressAnswers(packet)
        assertEquals(1, records.size)
        assertEquals("discord.com", records[0].hostname)
        assertEquals("162.159.134.1", records[0].address)
        assertEquals(60L, records[0].ttlSeconds)
    }

    @Test
    fun rejectsQueriesAndCompressionLoops() {
        val query = byteArrayOf(0, 1, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0)
        assertTrue(DnsResponseParser.addressAnswers(query).isEmpty())

        val loop = byteArrayOf(
            0, 1, 0x81.toByte(), 0x80.toByte(),
            0, 1, 0, 1, 0, 0, 0, 0,
            0xc0.toByte(), 0x0c,
            0, 1, 0, 1,
            0xc0.toByte(), 0x0c,
            0, 1, 0, 1, 0, 0, 0, 1, 0, 4, 1, 2, 3, 4,
        )
        assertTrue(DnsResponseParser.addressAnswers(loop).isEmpty())
    }
}
