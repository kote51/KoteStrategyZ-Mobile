package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IpPacketInspectorTest {
    @Test
    fun extractsIpv4UdpPayloadAndEndpoints() {
        val dns = byteArrayOf(0x12, 0x34, 0x01, 0x00)
        val packet = ipv4Udp(dns)
        val decoded = IpPacketInspector.inspect(packet)
        assertEquals(TransportProtocol.UDP, decoded?.protocol)
        assertEquals(PacketEndpoint("192.0.2.10", 53000), decoded?.source)
        assertEquals(PacketEndpoint("8.8.8.8", 53), decoded?.destination)
        assertContentEquals(dns, decoded?.payload)
    }

    @Test
    fun extractsIpv4TcpPayload() {
        val data = byteArrayOf(1, 2, 3)
        val packet = ByteArray(20 + 20 + data.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 6
        packet[12] = 192.toByte(); packet[13] = 0; packet[14] = 2; packet[15] = 10
        packet[16] = 1; packet[17] = 1; packet[18] = 1; packet[19] = 1
        put16(packet, 20, 49152); put16(packet, 22, 443)
        packet[32] = 0x50
        data.copyInto(packet, 40)
        val decoded = IpPacketInspector.inspect(packet)
        assertEquals(TransportProtocol.TCP, decoded?.protocol)
        assertEquals(443, decoded?.destination?.port)
        assertContentEquals(data, decoded?.payload)
    }

    @Test
    fun rejectsFragmentsMalformedLengthsAndUnsupportedProtocols() {
        val fragmented = ipv4Udp(byteArrayOf(1, 2))
        put16(fragmented, 6, 0x2000)
        assertNull(IpPacketInspector.inspect(fragmented))

        val malformed = ipv4Udp(byteArrayOf(1, 2))
        put16(malformed, 2, 10)
        assertNull(IpPacketInspector.inspect(malformed))

        val unsupported = ipv4Udp(byteArrayOf(1))
        unsupported[9] = 1
        assertNull(IpPacketInspector.inspect(unsupported))
    }

    @Test
    fun extractsIpv6UdpPayload() {
        val payload = byteArrayOf(9, 8, 7)
        val packet = ByteArray(40 + 8 + payload.size)
        packet[0] = 0x60
        put16(packet, 4, 8 + payload.size)
        packet[6] = 17
        // 2001:db8::1 -> 2001:db8::2
        packet[8] = 0x20.toByte(); packet[9] = 0x01.toByte(); packet[10] = 0x0d.toByte(); packet[11] = 0xb8.toByte()
        packet[23] = 1
        packet[24] = 0x20.toByte(); packet[25] = 0x01.toByte(); packet[26] = 0x0d.toByte(); packet[27] = 0xb8.toByte()
        packet[39] = 2
        put16(packet, 40, 53000); put16(packet, 42, 53)
        put16(packet, 44, 8 + payload.size)
        payload.copyInto(packet, 48)
        val decoded = IpPacketInspector.inspect(packet)
        assertEquals(TransportProtocol.UDP, decoded?.protocol)
        assertEquals(53, decoded?.destination?.port)
        assertContentEquals(payload, decoded?.payload)
    }

    private fun ipv4Udp(payload: ByteArray): ByteArray {
        val packet = ByteArray(20 + 8 + payload.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 17
        packet[12] = 192.toByte(); packet[13] = 0; packet[14] = 2; packet[15] = 10
        packet[16] = 8; packet[17] = 8; packet[18] = 8; packet[19] = 8
        put16(packet, 20, 53000); put16(packet, 22, 53)
        put16(packet, 24, 8 + payload.size)
        payload.copyInto(packet, 28)
        return packet
    }

    private fun put16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }
}
