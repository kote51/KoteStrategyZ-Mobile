package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DnsProviderCatalogTest {
    @Test
    fun builtInProvidersExposeOnlyExplicitIpv4ClassicDnsEndpoints() {
        assertEquals(
            setOf("cloudflare", "google", "quad9", "adguard"),
            DnsProviderCatalog.providers.map { it.id }.toSet(),
        )
        DnsProviderCatalog.providers.forEach { provider ->
            assertTrue(provider.dnsServerAddresses.isNotEmpty(), provider.id)
            assertTrue(provider.dnsServerAddresses.size <= 4, provider.id)
            provider.dnsServerAddresses.forEach { address ->
                assertFalse(':' in address, "${provider.id} must not silently add an IPv6 endpoint")
                val octets = address.split('.')
                assertEquals(4, octets.size, address)
                octets.forEach { octet ->
                    val value = octet.toIntOrNull()
                    assertTrue(value != null && value in 0..255, address)
                }
            }
        }
    }

    @Test
    fun classicDnsEndpointsAreASeparateExplicitFieldFromDohBootstrapMetadata() {
        DnsProviderCatalog.providers.forEach { provider ->
            assertTrue(provider.bootstrapAddresses.isNotEmpty(), provider.id)
            assertTrue(provider.dnsServerAddresses.all { it in provider.bootstrapAddresses }, provider.id)
        }
    }
}
