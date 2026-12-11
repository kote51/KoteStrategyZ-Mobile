package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwgDnsRoutePolicyTest {
    @Test fun acceptsDnsServersCoveredByIpv4AndIpv6DefaultRoutes() {
        val result = AwgDnsRoutePolicy.assess(listOf("1.1.1.1", "2606:4700:4700::1111"), listOf("0.0.0.0/0", "::/0"))
        assertTrue(result.ready)
        assertEquals(AwgDnsRouteStatus.READY, result.status)
        assertEquals(1, result.ipv4DnsServerCount)
        assertEquals(1, result.ipv6DnsServerCount)
    }

    @Test fun acceptsDnsServersCoveredBySpecificRoutes() {
        val result = AwgDnsRoutePolicy.assess(listOf("1.1.1.1", "8.8.8.8"), listOf("1.1.1.0/24", "8.8.8.8/32"))
        assertTrue(result.ready)
    }

    @Test fun rejectsDnsServerOutsideAllowedIps() {
        val result = AwgDnsRoutePolicy.assess(listOf("1.1.1.1", "2606:4700:4700::1111"), listOf("0.0.0.0/0"))
        assertFalse(result.ready)
        assertEquals(AwgDnsRouteStatus.DNS_SERVER_NOT_ROUTED, result.status)
        assertEquals(1, result.unroutedDnsServerCount)
    }

    @Test fun rejectsMissingDnsConfiguration() {
        val result = AwgDnsRoutePolicy.assess(emptyList(), listOf("0.0.0.0/0", "::/0"))
        assertFalse(result.ready)
        assertEquals(AwgDnsRouteStatus.NO_DNS_SERVERS, result.status)
    }

    @Test fun rejectsHostnamesAndMalformedAddressesWithoutResolvingThem() {
        val result = AwgDnsRoutePolicy.assess(listOf("resolver.example", "999.1.1.1"), listOf("0.0.0.0/0", "::/0"))
        assertFalse(result.ready)
        assertEquals(AwgDnsRouteStatus.INVALID_DNS_SERVER, result.status)
    }

    @Test fun respectsIpv6PrefixBoundaries() {
        val inside = AwgDnsRoutePolicy.assess(listOf("2001:4860:4860::8888"), listOf("2001:4860:4860::/48"))
        val outside = AwgDnsRoutePolicy.assess(listOf("2001:4861::1"), listOf("2001:4860:4860::/48"))
        assertTrue(inside.ready)
        assertFalse(outside.ready)
    }
}
