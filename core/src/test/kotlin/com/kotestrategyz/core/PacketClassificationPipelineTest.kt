package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PacketClassificationPipelineTest {
    @Test
    fun unknownFlowCanBeClassifiedWhenHostnameAppearsLater() {
        val pipeline = PacketClassificationPipeline()
        val result = pipeline.inspect(tcpPacket(tlsPayload("discord.com"), 10_000), 1_000)
        assertEquals(ServiceId.DISCORD, result?.service)
        assertEquals("discord.com", result?.hostname)
    }

    @Test
    fun classifiesTlsClientHelloSplitAcrossTcpSegments() {
        val pipeline = PacketClassificationPipeline()
        val tls = tlsPayload("discord.com")
        val split = tls.size / 2
        val first = tcpPacket(tls.copyOfRange(0, split), 10_000)
        val second = tcpPacket(tls.copyOfRange(split, tls.size), 10_000 + split)
        assertNull(pipeline.inspect(first, 1_000)?.hostname)
        val result = pipeline.inspect(second, 1_001)
        assertEquals(ServiceId.DISCORD, result?.service)
        assertEquals("discord.com", result?.hostname)
    }

    @Test
    fun olderNetworkGenerationCannotReplaceCurrentClassificationState() {
        val pipeline = PacketClassificationPipeline()
        assertEquals(
            ServiceId.YOUTUBE,
            pipeline.inspect(tcpPacket(tlsPayload("youtube.com"), 10_000), 1_000, networkGeneration = 12)?.service,
        )
        assertNull(
            pipeline.inspect(tcpPacket(tlsPayload("telegram.org"), 10_000), 1_001, networkGeneration = 11),
        )
    }

    @Test
    fun networkChangeClearsTcpAndFlowClassificationState() {
        val pipeline = PacketClassificationPipeline()
        assertEquals(
            ServiceId.DISCORD,
            pipeline.inspect(tcpPacket(tlsPayload("discord.com"), 10_000), 1_000, networkGeneration = 1)?.service,
        )
        assertEquals(
            ServiceId.TELEGRAM,
            pipeline.inspect(tcpPacket(tlsPayload("telegram.org"), 10_000), 1_001, networkGeneration = 2)?.service,
        )
    }

    @Test
    fun classifiesQuicInitialByRecentDnsAddressWithoutGuessingSni() {
        val pipeline = PacketClassificationPipeline()
        val dnsReply = dnsAReply("youtube.com", byteArrayOf(203.toByte(), 0, 113, 9))
        val learned = pipeline.inspect(udpPacket(
            sourceAddress = byteArrayOf(8, 8, 8, 8), destinationAddress = byteArrayOf(192.toByte(), 0, 2, 10),
            sourcePort = 53, destinationPort = 53000, payload = dnsReply,
        ), 1_000)
        assertEquals(1, learned?.dnsAddressesLearned)

        val quic = pipeline.inspect(udpPacket(
            sourceAddress = byteArrayOf(192.toByte(), 0, 2, 10), destinationAddress = byteArrayOf(203.toByte(), 0, 113, 9),
            sourcePort = 53000, destinationPort = 443, payload = quicV1Initial(),
        ), 1_001)
        assertEquals(ServiceId.YOUTUBE, quic?.service)
        assertEquals(PacketTrafficKind.QUIC_INITIAL, quic?.trafficKind)
        assertEquals("youtube.com", quic?.hostname) // Hostname comes from DNS, not encrypted QUIC SNI.
    }

    @Test
    fun associatesDnsLearnedHostnameWithGeoIpAndGeoSiteForLaterFlow() {
        val geo = GeoCountryClassifier(
            GeoCatalogSnapshot(
                revision = "geo-r1",
                contentSha256 = "a".repeat(64),
                geoIpRecords = listOf(GeoIpRecord("RU", "203.0.113.0/24", "fixture-geoip")),
                geoSiteRecords = listOf(
                    GeoSiteRecord("ru-media", "youtube.com", GeoSiteMatchType.FULL, "fixture-geosite", "RU"),
                ),
            ),
        )
        val pipeline = PacketClassificationPipeline(geoClassifier = geo, routePolicy = DestinationRoutePolicy())
        val dnsReply = dnsAReply("youtube.com", byteArrayOf(203.toByte(), 0, 113, 9))
        val learned = pipeline.inspect(udpPacket(
            sourceAddress = byteArrayOf(8, 8, 8, 8), destinationAddress = byteArrayOf(192.toByte(), 0, 2, 10),
            sourcePort = 53, destinationPort = 53000, payload = dnsReply,
        ), 1_000)
        assertEquals(1, learned?.dnsAddressesLearned)

        val flow = pipeline.inspect(udpPacket(
            sourceAddress = byteArrayOf(192.toByte(), 0, 2, 10), destinationAddress = byteArrayOf(203.toByte(), 0, 113, 9),
            sourcePort = 53000, destinationPort = 443, payload = quicV1Initial(),
        ), 1_001)
        assertEquals("youtube.com", flow?.hostname)
        assertEquals("RU", flow?.geo?.countryCode)
        assertEquals(setOf("ru-media"), flow?.geo?.geoSiteTags)
        assertEquals("203.0.113.0/24", flow?.geo?.matchedGeoIpCidr)
        assertEquals(DestinationRoute.DIRECT, flow?.routeDecision?.route)
        assertEquals(DestinationRouteReason.COUNTRY_POLICY, flow?.routeDecision?.reason)
    }

    private fun quicV1Initial() = byteArrayOf(
        0xc0.toByte(), 0, 0, 0, 1, 0, 0, 0, 1, 0
    )

    private fun dnsAReply(host: String, ip: ByteArray): ByteArray {
        val labels = host.split(".").flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        } + 0.toByte()
        return byteArrayOf(
            0x12, 0x34, 0x81.toByte(), 0x80.toByte(), 0, 1, 0, 1, 0, 0, 0, 0,
        ) + labels + byteArrayOf(
            0, 1, 0, 1, 0xc0.toByte(), 0x0c, 0, 1, 0, 1,
            0, 0, 0, 60, 0, 4,
        ) + ip
    }

    private fun udpPacket(
        sourceAddress: ByteArray,
        destinationAddress: ByteArray,
        sourcePort: Int,
        destinationPort: Int,
        payload: ByteArray,
    ): ByteArray {
        val packet = ByteArray(20 + 8 + payload.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 17
        sourceAddress.copyInto(packet, 12)
        destinationAddress.copyInto(packet, 16)
        put16(packet, 20, sourcePort)
        put16(packet, 22, destinationPort)
        put16(packet, 24, 8 + payload.size)
        payload.copyInto(packet, 28)
        return packet
    }

    @Test
    fun classifiesDnsOverTcpWhenLengthPrefixedQueryIsSplitAcrossSegments() {
        val pipeline = PacketClassificationPipeline()
        val dns = dnsQuery("telegram.org")
        val framed = byteArrayOf((dns.size ushr 8).toByte(), dns.size.toByte()) + dns
        val split = framed.size / 2
        val first = tcpDnsPacket(framed.copyOfRange(0, split), 20_000)
        val second = tcpDnsPacket(framed.copyOfRange(split, framed.size), 20_000 + split)

        assertEquals(PacketTrafficKind.TCP, pipeline.inspect(first, 1_000)?.trafficKind)
        val result = pipeline.inspect(second, 1_001)
        assertEquals("telegram.org", result?.hostname)
        assertEquals(ServiceId.TELEGRAM, result?.service)
        assertEquals(PacketTrafficKind.DNS, result?.trafficKind)
    }

    @Test
    fun rejectsMalformedIpPacket() {
        assertNull(PacketClassificationPipeline().inspect(byteArrayOf(0x45), 0))
    }

    private fun dnsQuery(host: String): ByteArray {
        val labels = host.split(".").flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        } + 0.toByte()
        return byteArrayOf(0x12, 0x34, 0x01, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            labels + byteArrayOf(0, 1, 0, 1)
    }

    private fun tcpDnsPacket(payload: ByteArray, sequence: Int): ByteArray {
        val packet = ByteArray(20 + 20 + payload.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 6
        packet[12] = 192.toByte(); packet[13] = 0; packet[14] = 2; packet[15] = 1
        packet[16] = 1; packet[17] = 1; packet[18] = 1; packet[19] = 1
        put16(packet, 20, 49152); put16(packet, 22, 53)
        packet[24] = (sequence ushr 24).toByte()
        packet[25] = (sequence ushr 16).toByte()
        packet[26] = (sequence ushr 8).toByte()
        packet[27] = sequence.toByte()
        packet[32] = 0x50
        payload.copyInto(packet, 40)
        return packet
    }

    private fun tlsPayload(hostname: String): ByteArray {
        val name = hostname.toByteArray(Charsets.US_ASCII)
        val serverName = byteArrayOf(
            0, 0, 0, (name.size + 5).toByte(),
            0, (name.size + 3).toByte(),
            0, 0, name.size.toByte(),
        ) + name
        val extensions = serverName
        val helloBody = byteArrayOf(0x03, 0x03) + ByteArray(32) + byteArrayOf(
            0, 0, 2, 0x13, 0x01, 1, 0,
            (extensions.size ushr 8).toByte(), extensions.size.toByte(),
        ) + extensions
        val hello = byteArrayOf(
            1, (helloBody.size ushr 16).toByte(),
            (helloBody.size ushr 8).toByte(), helloBody.size.toByte(),
        ) + helloBody
        return byteArrayOf(22, 3, 1, (hello.size ushr 8).toByte(), hello.size.toByte()) + hello
    }

    private fun tcpPacket(tls: ByteArray, sequence: Int): ByteArray {
        val packet = ByteArray(20 + 20 + tls.size)
        packet[0] = 0x45
        put16(packet, 2, packet.size)
        packet[9] = 6
        packet[12] = 192.toByte(); packet[13] = 0; packet[14] = 2; packet[15] = 1
        packet[16] = 1; packet[17] = 1; packet[18] = 1; packet[19] = 1
        put16(packet, 20, 49152); put16(packet, 22, 443)
        packet[24] = (sequence ushr 24).toByte()
        packet[25] = (sequence ushr 16).toByte()
        packet[26] = (sequence ushr 8).toByte()
        packet[27] = sequence.toByte()
        packet[32] = 0x50
        tls.copyInto(packet, 40)
        return packet
    }

    private fun put16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value ushr 8).toByte()
        data[offset + 1] = value.toByte()
    }
}
