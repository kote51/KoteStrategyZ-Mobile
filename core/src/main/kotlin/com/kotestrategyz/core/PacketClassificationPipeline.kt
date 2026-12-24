package com.kotestrategyz.core

data class PacketClassification(
    val service: ServiceId?,
    val hostname: String?,
    val dnsAddressesLearned: Int = 0,
    val trafficKind: PacketTrafficKind = PacketTrafficKind.UNKNOWN,
    val geo: GeoClassification? = null,
    val routeDecision: DestinationRouteDecision? = null,
)

/**
 * Stateful bridge between packet inspection and portable service registries.
 * A TUN adapter must call this explicitly; it is not wired into the upstream
 * hev-socks5-tunnel loop yet.
 */
class PacketClassificationPipeline(
    private val classifier: ServiceDomainClassifier = ServiceDomainClassifier(),
    private val dnsAddresses: DnsAddressRegistry = DnsAddressRegistry(classifier),
    private val flowRoutes: FlowRouteRegistry = FlowRouteRegistry(classifier),
    private val tcpStreams: TcpPayloadAssembler = TcpPayloadAssembler(),
    private val tcpDnsStreams: TcpPayloadAssembler = TcpPayloadAssembler(maxBytesPerFlow = 8 * 1024),
    private val geoClassifier: GeoCountryClassifier? = null,
    private val routePolicy: DestinationRoutePolicy? = null,
) {
    private var lastNetworkGeneration: Long? = null

    @Synchronized
    fun inspect(
        packet: ByteArray,
        nowMillis: Long,
        networkGeneration: Long = 0,
    ): PacketClassification? {
        if (networkGeneration < 0) return null
        val previousGeneration = lastNetworkGeneration
        if (previousGeneration != null && networkGeneration < previousGeneration) return null
        if (previousGeneration != null && networkGeneration != previousGeneration) clearState()
        lastNetworkGeneration = networkGeneration

        val decoded = IpPacketInspector.inspect(packet) ?: return null
        var hostname: String? = null
        var learned = 0

        if (decoded.protocol == TransportProtocol.UDP && decoded.source.port == DNS_PORT) {
            val records = DnsResponseParser.addressAnswers(decoded.payload)
            records.forEach { record ->
                if (dnsAddresses.remember(
                        record.address, record.hostname, record.ttlSeconds,
                        nowMillis, networkGeneration,
                    ) != null
                ) learned++
            }
        }

        if (decoded.protocol == TransportProtocol.UDP && decoded.destination.port == DNS_PORT) {
            hostname = HostnameExtractor.dnsQuestionHostname(decoded.payload)
            val service = classifier.classify(hostname)
            val geo = geoClassifier?.classify(hostname, null)
            return PacketClassification(
                service, hostname, learned, PacketTrafficKind.DNS, geo,
                routePolicy?.decide(geo, service),
            )
        }

        if (decoded.protocol == TransportProtocol.TCP &&
            (decoded.destination.port == DNS_PORT || decoded.source.port == DNS_PORT)
        ) {
            val streamKey = "${networkGeneration}|dns-tcp|${decoded.source.address}:${decoded.source.port}->" +
                "${decoded.destination.address}:${decoded.destination.port}"
            val sequence = decoded.tcpSequenceNumber ?: return null
            val stream = tcpDnsStreams.append(
                streamKey, sequence, decoded.payload,
                syn = decoded.tcpSyn, fin = decoded.tcpFin, rst = decoded.tcpRst,
            )
            val dnsMessage = stream?.let(::firstTcpDnsMessage)
            if (dnsMessage != null) {
                if (decoded.source.port == DNS_PORT) {
                    DnsResponseParser.addressAnswers(dnsMessage).forEach { record ->
                        if (dnsAddresses.remember(
                                record.address, record.hostname, record.ttlSeconds,
                                nowMillis, networkGeneration,
                            ) != null
                        ) learned++
                    }
                } else {
                    hostname = HostnameExtractor.dnsQuestionHostname(dnsMessage)
                }
                val service = classifier.classify(hostname)
                val geo = geoClassifier?.classify(hostname, null)
                return PacketClassification(
                    service, hostname, learned, PacketTrafficKind.DNS, geo,
                    routePolicy?.decide(geo, service),
                )
            }
        }

        if (decoded.protocol == TransportProtocol.TCP && decoded.destination.port == TLS_PORT) {
            val streamKey = "$networkGeneration|${decoded.source.address}:${decoded.source.port}->" +
                "${decoded.destination.address}:${decoded.destination.port}"
            val sequence = decoded.tcpSequenceNumber ?: return null
            val stream = tcpStreams.append(
                streamKey, sequence, decoded.payload,
                syn = decoded.tcpSyn, fin = decoded.tcpFin, rst = decoded.tcpRst,
            )
            if (stream != null) hostname = HostnameExtractor.tlsClientHelloServerName(stream)
        }

        if (hostname == null) {
            hostname = dnsAddresses.resolve(
                decoded.destination.address, nowMillis, networkGeneration,
            )?.hostname
        }

        val endpoints = listOf(
            "${decoded.source.address}:${decoded.source.port}",
            "${decoded.destination.address}:${decoded.destination.port}",
        ).sorted()
        val flowKey = "$networkGeneration|${decoded.protocol.name}|${endpoints[0]}|${endpoints[1]}"
        val service = flowRoutes.bind(flowKey, hostname)
        val geo = geoClassifier?.classify(hostname, decoded.destination.address)
        return PacketClassification(
            service, hostname, learned, decoded.trafficKind, geo,
            routePolicy?.decide(geo, service),
        )
    }

    @Synchronized
    fun clear() {
        clearState()
        lastNetworkGeneration = null
    }

    private fun clearState() {
        dnsAddresses.clear()
        flowRoutes.clear()
        tcpStreams.clear()
        tcpDnsStreams.clear()
    }

    private fun firstTcpDnsMessage(stream: ByteArray): ByteArray? {
        if (stream.size < 2) return null
        val length = ((stream[0].toInt() and 0xff) shl 8) or (stream[1].toInt() and 0xff)
        if (length !in 12..4096 || stream.size < length + 2) return null
        return stream.copyOfRange(2, length + 2)
    }

    companion object {
        private const val DNS_PORT = 53
        private const val TLS_PORT = 443
    }
}
