package com.kotestrategyz.core

data class PacketClassification(
    val service: ServiceId?,
    val hostname: String?,
    val dnsAddressesLearned: Int = 0,
    val trafficKind: PacketTrafficKind = PacketTrafficKind.UNKNOWN,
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
            return PacketClassification(classifier.classify(hostname), hostname, learned, PacketTrafficKind.DNS)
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
        return PacketClassification(service, hostname, learned, decoded.trafficKind)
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
    }

    companion object {
        private const val DNS_PORT = 53
        private const val TLS_PORT = 443
    }
}
