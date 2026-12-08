package com.kotestrategyz.core

import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HostnameExtractorTest {
    @Test
    fun extractsDnsQuestionHostname() {
        val packet = byteArrayOf(
            0x12, 0x34, 0x01, 0x00, 0x00, 0x01, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00,
            0x07, 0x74, 0x65, 0x6c, 0x65, 0x67, 0x72, 0x61, 0x6d,
            0x03, 0x6f, 0x72, 0x67, 0x00,
            0x00, 0x01, 0x00, 0x01
        )
        assertEquals("telegram.org", HostnameExtractor.dnsQuestionHostname(packet))
    }

    @Test
    fun rejectsDnsResponsesAndMalformedLabels() {
        val response = byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x00, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x03, 0x61, 0x62, 0x63, 0x00, 0x00, 0x01, 0x00, 0x01
        )
        assertNull(HostnameExtractor.dnsQuestionHostname(response))
        assertNull(HostnameExtractor.dnsQuestionHostname(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun extractsTlsClientHelloSni() {
        assertEquals("discord.com", HostnameExtractor.tlsClientHelloServerName(tlsClientHello("discord.com")))
    }

    @Test
    fun rejectsNonHandshakeAndTruncatedTls() {
        assertNull(HostnameExtractor.tlsClientHelloServerName(byteArrayOf(0x17, 0x03, 0x03, 0x00, 0x00)))
        assertNull(HostnameExtractor.tlsClientHelloServerName(byteArrayOf(0x16, 0x03, 0x01, 0x00, 0x20, 0x01)))
    }

    private fun tlsClientHello(host: String): ByteArray {
        val name = host.toByteArray(Charsets.US_ASCII)
        val sniEntry = ByteArrayOutputStream().apply {
            write(0) // host_name
            writeU16(name.size)
            write(name)
        }.toByteArray()
        val sniList = ByteArrayOutputStream().apply {
            writeU16(sniEntry.size)
            write(sniEntry)
        }.toByteArray()
        val extension = ByteArrayOutputStream().apply {
            writeU16(0) // server_name extension
            writeU16(sniList.size)
            write(sniList)
        }.toByteArray()

        val hello = ByteArrayOutputStream().apply {
            write(0x03); write(0x03) // legacy version
            write(ByteArray(32))
            write(0) // session ID
            writeU16(2); write(0x13); write(0x01) // cipher suites
            write(1); write(0) // compression methods
            writeU16(extension.size)
            write(extension)
        }.toByteArray()

        val handshake = ByteArrayOutputStream().apply {
            write(1) // ClientHello
            writeU24(hello.size)
            write(hello)
        }.toByteArray()

        return ByteArrayOutputStream().apply {
            write(0x16); write(0x03); write(0x01)
            writeU16(handshake.size)
            write(handshake)
        }.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write((value ushr 8) and 0xff)
        write(value and 0xff)
    }

    private fun ByteArrayOutputStream.writeU24(value: Int) {
        write((value ushr 16) and 0xff)
        write((value ushr 8) and 0xff)
        write(value and 0xff)
    }
}
