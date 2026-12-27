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
            !isSpecialPurpose(ipv6.address) &&
            !ipv6.isAnyLocalAddress &&
            !ipv6.isLoopbackAddress &&
            !ipv6.isLinkLocalAddress &&
            !ipv6.isSiteLocalAddress &&
            !ipv6.isMulticastAddress
    }

    // Exclude special-purpose and transition ranges that can fall inside
    // 2000::/3 but are not ordinary globally reachable unicast endpoints.
    // Prefixes are aligned with the IANA IPv6 Special-Purpose Address Registry.
    private fun isSpecialPurpose(address: ByteArray): Boolean {
        val excluded = arrayOf(
            Prefix(byteArrayOf(0x20, 0x01, 0x00, 0x00), 23), // IETF protocol assignments
            Prefix(byteArrayOf(0x20, 0x01, 0x00, 0x02), 48), // benchmarking
            Prefix(byteArrayOf(0x20, 0x01, 0x00, 0x10), 28), // deprecated ORCHID
            Prefix(byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte()), 32), // documentation
            Prefix(byteArrayOf(0x20, 0x02), 16), // 6to4 transition
            Prefix(byteArrayOf(0x3f, 0xff.toByte(), 0x00, 0x00), 20), // documentation
            Prefix(byteArrayOf(0x5f, 0x00), 16), // SRv6 SID block
        )
        return excluded.any { it.matches(address) }
    }

    private data class Prefix(val bytes: ByteArray, val bits: Int) {
        fun matches(address: ByteArray): Boolean {
            val fullBytes = bits / 8
            val remainingBits = bits % 8
            for (index in 0 until fullBytes) {
                if (address[index] != bytes[index]) return false
            }
            if (remainingBits == 0) return true
            val mask = (0xff shl (8 - remainingBits)) and 0xff
            return ((address[fullBytes].toInt() and 0xff) and mask) ==
                ((bytes[fullBytes].toInt() and 0xff) and mask)
        }
    }
}
