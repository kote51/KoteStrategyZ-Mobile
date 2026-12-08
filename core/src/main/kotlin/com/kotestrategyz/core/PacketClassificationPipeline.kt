package com.kotestrategyz.core

/**
 * Result of classifying one outgoing packet. DNS packets can expose a hostname;
 * ordinary flows can be classified by TLS SNI or a recently observed DNS IP.
 */
data class PacketClassification(
    val service: ServiceId?,
    val hostname: String?,
    val dnsAddressesLearned: Int = 0,
)

/**
 * Stateful bridge between packet inspection and the portable service registries.
 *
 * This class is ready for a TUN adapter to call, but is not yet invoked by the
 * upstream hev-socks5-tunnel loop. Unknown flows stay on the safe default path.
 */
class PacketClassificationPipeline(
    private val classifier: ServiceDomainClassifier = ServiceDomainClassifier(),
    private val dnsAddresses: DnsAddressRegistry = DnsAddressRegistry(classifier),
    private val flowRoutes: FlowRouteRegistry = FlowRouteRegistry(classifier),
    private val tcpStreams: TcpPayloadAssembler = TcpPayloadAssembler(),
) {
    fun inspect(packet: ByteArray, nowMillis: Long): PacketClassification? {
        val decoded = IpPacketInspector.inspect(packet) ?: return null
        var hostname: String? = null
        var learned = 0

        if (decoded.protocol == TransportProtocol.UDP &&
            decoded.source.port == DNS_PORT
        ) {
            val records = DnsResponseParser.addressAnswers(decoded.payload)
            records.forEach { record ->
                if (dnsAddresses.remember(record.address, record.hostname, record.ttlSeconds, nowMillis) != null) {
                    learned++
                }
            }
        }

        if (decoded.protocol == TransportProtocol.UDP &&
            decoded.destination.port == DNS_PORT
        ) {
            hostname = HostnameExtractor.dnsQuestionHostname(decoded.payload)
            return PacketClassification(classifier.classify(hostname), hostname, learned)
        }

        if (decoded.protocol == TransportProtocol.TCP &&
            decoded.destination.port == TLS_PORT
        ) {
            val streamKey = "${decoded.source.address}:${decoded.source.port}->" +
                "${decoded.destination.address}:${decoded.destination.port}"
            val sequence = decoded.tcpSequenceNumber ?: return null
            val stream = tcpStreams.append(
                streamKey,
                sequence,
                decoded.payload,
                syn = decoded.tcpSyn,
                fin = decoded.tcpFin,
                rst = decoded.tcpRst,
            )
            if (stream != null) {
                hostname = HostnameExtractor.tlsClientHelloServerName(stream)
            }
        }

        if (hostname == null) {
            hostname = dnsAddresses.resolve(decoded.destination.address, nowMillis)?.hostname
        }

        val endpoints = listOf(
            "${decoded.source.address}:${decoded.source.port}",
            "${decoded.destination.address}:${decoded.destination.port}",
        ).sorted()
        val flowKey = "${decoded.protocol.name}|${endpoints[0]}|${endpoints[1]}"
        val service = flowRoutes.bind(flowKey, hostname)
        return PacketClassification(service, hostname, learned)
    }

    fun clear() {
        dnsAddresses.clear()
        flowRoutes.clear()
        tcpStreams.clear()
    }

    companion object {
        private const val DNS_PORT = 53
        private const val TLS_PORT = 443
    }
}
