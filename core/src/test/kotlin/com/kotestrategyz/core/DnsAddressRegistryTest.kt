package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DnsAddressRegistryTest {
    @Test
    fun remembersAndResolvesServiceByAddress() {
        val registry = DnsAddressRegistry()
        val entry = registry.remember("142.250.72.14", "r1---sn.googlevideo.com.", 60, 1_000)
        assertEquals(ServiceId.YOUTUBE, entry?.service)
        assertEquals("r1---sn.googlevideo.com", registry.resolve("142.250.72.14", 2_000)?.hostname)
    }

    @Test
    fun expiresEntriesAtDnsTtlBoundary() {
        val registry = DnsAddressRegistry()
        registry.remember("149.154.167.99", "telegram.org", 5, 10_000)
        assertEquals(ServiceId.TELEGRAM, registry.resolve("149.154.167.99", 14_999)?.service)
        assertNull(registry.resolve("149.154.167.99", 15_000))
        assertEquals(0, registry.size())
    }

    @Test
    fun unknownHostStaysUnclassifiedAndInvalidInputsAreRejected() {
        val registry = DnsAddressRegistry()
        val entry = registry.remember("203.0.113.8", "example.net", 30, 0)
        assertNull(entry?.service)
        assertNull(registry.remember("not-an-ip", "discord.com", 30, 0))
        assertNull(registry.remember("1.2.3.4", "bad host", 30, 0))
        assertNull(registry.remember("1.2.3.4", "discord.com", 0, 0))
    }

    @Test
    fun capsTtlAndSupportsRemovalAndPurge() {
        val registry = DnsAddressRegistry(maxTtlSeconds = 10)
        registry.remember("1.1.1.1", "discord.com", 100, 0)
        assertEquals(10_000L, registry.resolve("1.1.1.1", 9_999)?.expiresAtMillis)
        assertEquals(1, registry.purgeExpired(10_000))
        registry.remember("8.8.8.8", "youtube.com", 10, 0)
        assertTrue(registry.remove("8.8.8.8"))
        assertNull(registry.resolve("8.8.8.8", 1))
    }
}
