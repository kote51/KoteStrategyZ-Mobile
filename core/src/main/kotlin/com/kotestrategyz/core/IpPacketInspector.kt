package com.kotestrategyz.core

import java.net.InetAddress

/** Transport protocol understood by the bounded TUN packet inspector. */
enum class TransportProtocol(val ipNumber: Int) { TCP(6), UDP(17) }

enum class PacketTrafficKind { UNKNOWN, TCP, UDP, DNS, QUIC_INITIAL }

/** One endpoint of an inspected IP packet. */
data class PacketEndpoint(val address: String, val port: Int)

/**
 * A validated TCP/UDP payload extracted from one complete, unfragmented IP packet.
 * Payload is copied so callers cannot mutate the original packet through this object.
 */
data class InspectedIpPacket(
    val protocol: TransportProtocol,
    val source: PacketEndpoint,
    val destination: PacketEndpoint,
    val payload: ByteArray,
    val tcpSequenceNumber: Long? = null,
    val tcpSyn: Boolean = false,
    val tcpFin: Boolean = false,
    val tcpRst: Boolean = false,
    val trafficKind: PacketTrafficKind = if (protocol == TransportProtocol.TCP) PacketTrafficKind.TCP else PacketTrafficKind.UDP,
)

/**
 * Bounded IPv4/IPv6 packet decoder for a VPN TUN adapter.
 *
 * It deliberately rejects fragmented IP packets: callers must not classify a
 * partial DNS message as if it were complete. TCP sequence metadata is exposed
 * so the bounded TCP payload accumulator can join contiguous segments. IP
 * fragment reassembly and full TCP retransmission/window handling remain outside
 * this inspector.
 */
object IpPacketInspector {
    private const val IPV4 = 4
    private const val IPV6 = 6
    private const val TCP_HEADER_MIN = 20
    private const val UDP_HEADER_SIZE = 8
    private const val DNS_PORT = 53
    private const val QUIC_PORT = 443

    fun inspect(packet: ByteArray): InspectedIpPacket? {
        if (packet.isEmpty()) return null
        return when ((packet[0].toInt() ushr 4) and 0x0f) {
            IPV4 -> inspectIpv4(packet)
            IPV6 -> inspectIpv6(packet)
            else -> null
        }
    }

    private fun inspectIpv4(packet: ByteArray): InspectedIpPacket? {
        if (packet.size < 20) return null
        val headerLength = (packet[0].toInt() and 0x0f) * 4
        if (headerLength < 20 || headerLength > packet.size) return null
        val totalLength = u16(packet, 2) ?: return null
        if (totalLength < headerLength || totalLength > packet.size) return null

        // Reject MF and non-zero fragment offset; the decoder has no reassembler.
        val fragment = u16(packet, 6) ?: return null
        if ((fragment and 0x3fff) != 0) return null

        val protocol = protocol(packet[9].toInt() and 0xff) ?: return null
        val source = address(packet.copyOfRange(12, 16)) ?: return null
        val destination = address(packet.copyOfRange(16, 20)) ?: return null
        return decodeTransport(
            packet, headerLength, totalLength, protocol, source, destination
        )
    }

    private fun inspectIpv6(packet: ByteArray): InspectedIpPacket? {
        if (packet.size < 40) return null
        val payloadLength = u16(packet, 4) ?: return null
        val totalLength = 40 + payloadLength
        if (totalLength > packet.size) return null

        val source = address(packet.copyOfRange(8, 24)) ?: return null
        val destination = address(packet.copyOfRange(24, 40)) ?: return null
        var nextHeader = packet[6].toInt() and 0xff
        var offset = 40

        // Walk the standard extension headers with a strict packet-bound limit.
        while (nextHeader in setOf(0,  RoutingHeader, 43, 44, 51, 60)) {
            if (offset + 2 > totalLength) return null
            val following = packet[offset].toInt() and 0xff
            val length = when (nextHeader) {
                44 -> {
                    if (offset + 8 > totalLength) return null
                    val fragment = u16(packet, offset + 2) ?: return null
                    // Reject all fragmented IPv6 packets (offset or M flag).
                    if ((fragment and 0xfff9) != 0) return null
                    8
                }
                51 -> ((packet[offset + 1].toInt() and 0xff) + 2) * 4 // AH
                else -> ((packet[offset + 1].toInt() and 0xff) + 1) * 8
            }
            if (length <= 0 || offset + length > totalLength) return null
            offset += length
            nextHeader = following
        }

        val protocol = protocol(nextHeader) ?: return null
        return decodeTransport(packet, offset, totalLength, protocol, source, destination)
    }

    private const val RoutingHeader = 43

    private fun decodeTransport(
        packet: ByteArray,
        offset: Int,
        totalLength: Int,
        protocol: TransportProtocol,
        sourceAddress: String,
        destinationAddress: String,
    ): InspectedIpPacket? {
        if (offset > totalLength) return null
        if (protocol == TransportProtocol.TCP) {
            if (offset + TCP_HEADER_MIN > totalLength) return null
            val sourcePort = u16(packet, offset) ?: return null
            val destinationPort = u16(packet, offset + 2) ?: return null
            val headerLength = ((packet[offset + 12].toInt() ushr 4) and 0x0f) * 4
            if (headerLength < TCP_HEADER_MIN || offset + headerLength > totalLength) return null
            val sequence = u32(packet, offset + 4) ?: return null
            val flags = packet[offset + 13].toInt() and 0xff
            return InspectedIpPacket(
                protocol,
                PacketEndpoint(sourceAddress, sourcePort),
                PacketEndpoint(destinationAddress, destinationPort),
                packet.copyOfRange(offset + headerLength, totalLength),
                tcpSequenceNumber = sequence,
                tcpSyn = (flags and 0x02) != 0,
                tcpFin = (flags and 0x01) != 0,
                tcpRst = (flags and 0x04) != 0,
            )
        }

        if (offset + UDP_HEADER_SIZE > totalLength) return null
        val sourcePort = u16(packet, offset) ?: return null
        val destinationPort = u16(packet, offset + 2) ?: return null
        val udpLength = u16(packet, offset + 4) ?: return null
        if (udpLength < UDP_HEADER_SIZE || offset + udpLength > totalLength) return null
        val payload = packet.copyOfRange(offset + UDP_HEADER_SIZE, offset + udpLength)
        val kind = when {
            sourcePort == DNS_PORT || destinationPort == DNS_PORT -> PacketTrafficKind.DNS
            destinationPort == QUIC_PORT && QuicPacketInspector.isInitial(payload) -> PacketTrafficKind.QUIC_INITIAL
            else -> PacketTrafficKind.UDP
        }
        return InspectedIpPacket(
            protocol,
            PacketEndpoint(sourceAddress, sourcePort),
            PacketEndpoint(destinationAddress, destinationPort),
            payload,
            trafficKind = kind,
        )
    }

    private fun protocol(number: Int): TransportProtocol? =
        TransportProtocol.values().firstOrNull { it.ipNumber == number }

    private fun address(bytes: ByteArray): String? =
        try { InetAddress.getByAddress(bytes).hostAddress } catch (_: Exception) { null }

    private fun u32(data: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset + 4 > data.size) return null
        return ((data[offset].toLong() and 0xff) shl 24) or
            ((data[offset + 1].toLong() and 0xff) shl 16) or
            ((data[offset + 2].toLong() and 0xff) shl 8) or
            (data[offset + 3].toLong() and 0xff)
    }

    private fun u16(data: ByteArray, offset: Int): Int? {
        if (offset < 0 || offset + 2 > data.size) return null
        return ((data[offset].toInt() and 0xff) shl 8) or
            (data[offset + 1].toInt() and 0xff)
    }
}
