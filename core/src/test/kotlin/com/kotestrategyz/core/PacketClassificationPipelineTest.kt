package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PacketClassificationPipelineTest {
    @Test
    fun unknownFlowCanBeClassifiedWhenHostnameAppearsLater() {
        val pipeline = PacketClassificationPipeline()
        // DNS response records are covered by DnsResponseParserTest; this test
        // verifies a complete TLS ClientHello can classify an outgoing flow.
        val packet = tlsPacket("discord.com")
        val result = pipeline.inspect(packet, 1_000)
        assertEquals(ServiceId.DISCORD, result?.service)
        assertEquals("discord.com", result?.hostname)
    }

    @Test
    fun rejectsMalformedIpPacket() {
        val pipeline = PacketClassificationPipeline()
        assertNull(pipeline.inspect(byteArrayOf(0x45), 0))
    }

    private fun tlsPacket(hostname: String): ByteArray {
        val name = hostname.toByteArray(Charsets.US_ASCII)
        val serverName = byteArrayOf(
            0, 0, 0, (name.size + 5).toByte(), // extension type and length
            0, (name.size + 3).toByte(), // server-name list length
            0, 0, name.size.toByte(), // host_name type and name length
        ) + name
        val extensions = serverName
        val helloBody = byteArrayOf(
            0x03, 0x03, // legacy version
        ) + ByteArray(32) + byteArrayOf(
            0, // session id
            0, 2, 0x13, 0x01, // cipher suites
            1, 0, // compression
            (extensions.size ushr 8).toByte(), extensions.size.toByte(),
        ) + extensions
        val hello = byteArrayOf(
            1, (helloBody.size ushr 16).toByte(),
            (helloBody.size ushr 8).toByte(), helloBody.size.toByte(),
        ) + helloBody
        val tls = byteArrayOf(
            22, 3, 1, (hello.size ushr 8).toByte(), hello.size.toByte()
        ) + hello
        val packet = ByteArray(20 + 20 + tls.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 6
        packet[12] = 192.toByte(); packet[13] = 0; packet[14] = 2; packet[15] = 1
        packet[16] = 1; packet[17] = 1; packet[18] = 1; packet[19] = 1
        put16(packet, 20, 49152); put16(packet, 22, 443)
        packet[32] = 0x50
        tls.copyInto(packet, 40)
        return packet
    }

    private fun put16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }
}
