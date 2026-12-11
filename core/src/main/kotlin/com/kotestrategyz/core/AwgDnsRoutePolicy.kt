package com.kotestrategyz.core

import java.net.InetAddress

enum class AwgDnsRouteStatus { READY, NO_DNS_SERVERS, INVALID_DNS_SERVER, DNS_SERVER_NOT_ROUTED }

data class AwgDnsRouteAssessment(
    val status: AwgDnsRouteStatus,
    val dnsServerCount: Int,
    val ipv4DnsServerCount: Int,
    val ipv6DnsServerCount: Int,
    val unroutedDnsServerCount: Int,
) {
    val ready: Boolean get() = status == AwgDnsRouteStatus.READY
}

/**
 * Verifies that every DNS server Android installs on the AWG VPN interface
 * is covered by one of the peer AllowedIPs routes installed by GoBackend.
 * This is configuration-level route evidence, not packet-capture proof.
 */
object AwgDnsRoutePolicy {
    private data class NetworkPrefix(val address: ByteArray, val prefixBits: Int)

    fun assess(dnsServers: List<String>, allowedIps: List<String>): AwgDnsRouteAssessment {
        if (dnsServers.isEmpty()) return AwgDnsRouteAssessment(AwgDnsRouteStatus.NO_DNS_SERVERS, 0, 0, 0, 0)
        val routes = allowedIps.mapNotNull(::parsePrefix)
        var ipv4 = 0
        var ipv6 = 0
        var unrouted = 0
        var invalid = false
        dnsServers.forEach { raw ->
            val address = parseAddress(raw)
            if (address == null) {
                invalid = true
                return@forEach
            }
            if (address.size == 4) ipv4++ else ipv6++
            if (routes.none { contains(it, address) }) unrouted++
        }
        val status = when {
            invalid -> AwgDnsRouteStatus.INVALID_DNS_SERVER
            unrouted > 0 -> AwgDnsRouteStatus.DNS_SERVER_NOT_ROUTED
            else -> AwgDnsRouteStatus.READY
        }
        return AwgDnsRouteAssessment(status, dnsServers.size, ipv4, ipv6, unrouted)
    }

    private fun parsePrefix(value: String): NetworkPrefix? {
        val parts = value.trim().split('/')
        if (parts.size != 2) return null
        val address = parseAddress(parts[0]) ?: return null
        val bits = parts[1].toIntOrNull() ?: return null
        if (bits !in 0..(address.size * 8)) return null
        return NetworkPrefix(address, bits)
    }

    private fun parseAddress(value: String): ByteArray? {
        val literal = value.trim()
        if (literal.isEmpty() || literal.any { !(it.isDigit() || it in "abcdefABCDEF:.") }) return null
        if (':' !in literal && !literal.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return null
        return runCatching { InetAddress.getByName(literal).address }
            .getOrNull()
            ?.takeIf { it.size == 4 || it.size == 16 }
            ?.takeIf { bytes ->
                if (bytes.size == 4) literal.split('.').all { octet ->
                    octet.toIntOrNull()?.let { it in 0..255 } == true
                } else ':' in literal
            }
    }

    private fun contains(prefix: NetworkPrefix, address: ByteArray): Boolean {
        if (prefix.address.size != address.size) return false
        val fullBytes = prefix.prefixBits / 8
        val remainingBits = prefix.prefixBits % 8
        for (index in 0 until fullBytes) if (prefix.address[index] != address[index]) return false
        if (remainingBits == 0) return true
        val mask = (0xff shl (8 - remainingBits)) and 0xff
        return (prefix.address[fullBytes].toInt() and 0xff and mask) ==
            (address[fullBytes].toInt() and 0xff and mask)
    }
}
