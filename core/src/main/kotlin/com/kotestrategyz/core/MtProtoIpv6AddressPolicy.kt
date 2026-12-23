package com.kotestrategyz.core

import java.net.Inet6Address
import java.net.InetAddress

/**
 * IPv6 candidates are admitted only when the selected physical link has an
 * address from the currently allocated global-unicast range (2000::/3).
 * Link-local, loopback, unspecified, multicast, ULA and other non-global
 * address classes must never enable public Telegram IPv6 candidates.
 */
object MtProtoIpv6AddressPolicy {
    fun isGlobalUnicast(address: InetAddress): Boolean {
        val ipv6 = address as? Inet6Address ?: return false
        val firstByte = ipv6.address[0].toInt() and 0xff
        val inGlobalUnicastRange = (firstByte and 0xe0) == 0x20
        val uniqueLocal = (firstByte and 0xfe) == 0xfc
        return inGlobalUnicastRange &&
            !uniqueLocal &&
            !ipv6.isAnyLocalAddress &&
            !ipv6.isLoopbackAddress &&
            !ipv6.isLinkLocalAddress &&
            !ipv6.isSiteLocalAddress &&
            !ipv6.isMulticastAddress
    }
}
