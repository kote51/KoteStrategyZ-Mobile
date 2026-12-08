package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServiceDestinationRegistryTest {
    @Test fun mapsObservedAddressesToAClassifiedService() {
        val registry = ServiceDestinationRegistry()
        assertEquals(1, registry.observe("www.youtube.com", listOf("142.250.72.14"), 60, 1_000))
        assertEquals(ServiceId.YOUTUBE, registry.classifyAddress("142.250.72.14", 2_000))
    }

    @Test fun sharedAddressesAcrossServicesRemainAmbiguous() {
        val registry = ServiceDestinationRegistry()
        registry.observe("www.youtube.com", listOf("203.0.113.8"), 60, 1_000)
        registry.observe("discord.com", listOf("203.0.113.8"), 60, 1_000)
        assertNull(registry.classifyAddress("203.0.113.8", 2_000))
    }

    @Test fun expiredDnsEntriesAreNotUsed() {
        val registry = ServiceDestinationRegistry()
        registry.observe("api.telegram.org", listOf("149.154.167.220"), 1, 1_000)
        assertNull(registry.classifyAddress("149.154.167.220", 2_001))
        assertEquals(0, registry.size())
    }

    @Test fun mappingCapacityDoesNotEvictAStillValidClassification() {
        val registry = ServiceDestinationRegistry(maxMappings = 1)
        assertEquals(1, registry.observe("youtube.com", listOf("203.0.113.10"), 60, 1_000))
        assertEquals(0, registry.observe("discord.com", listOf("203.0.113.11"), 60, 1_000))
        assertEquals(ServiceId.YOUTUBE, registry.classifyAddress("203.0.113.10", 2_000))
        assertNull(registry.classifyAddress("203.0.113.11", 2_000))
    }

    @Test fun supportsIpv6Destinations() {
        val registry = ServiceDestinationRegistry()
        registry.observe("discord.com", listOf("2001:db8::44"), 60, 1_000)
        assertEquals(ServiceId.DISCORD, registry.classifyAddress("2001:db8:0:0:0:0:0:44", 2_000))
    }

    @Test fun ignoresUnknownHostsAndInvalidAddresses() {
        val registry = ServiceDestinationRegistry()
        assertEquals(0, registry.observe("unknown.example", listOf("203.0.113.1"), 60, 1_000))
        assertEquals(0, registry.observe("youtube.com", listOf("999.1.1.1", "not-an-ip"), 60, 1_000))
        assertNull(registry.classifyAddress("203.0.113.1", 2_000))
    }

    @Test fun expiresOnlyTheStaleHostMappingForASharedAddress() {
        val registry = ServiceDestinationRegistry()
        registry.observe("youtube.com", listOf("203.0.113.9"), 1, 1_000)
        registry.observe("discord.com", listOf("203.0.113.9"), 60, 1_000)
        assertEquals(ServiceId.DISCORD, registry.classifyAddress("203.0.113.9", 2_001))
    }
}
