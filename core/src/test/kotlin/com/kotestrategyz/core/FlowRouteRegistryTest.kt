package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FlowRouteRegistryTest {
    @Test
    fun keepsServiceDecisionStableForFlowLifetime() {
        var now = 1_000L
        val registry = FlowRouteRegistry(ttlMillis = 500L, clock = { now })

        assertEquals(ServiceId.YOUTUBE, registry.bind("tcp:flow-1", "youtube.com"))
        // Later hostname observations cannot silently change an established flow.
        assertEquals(ServiceId.YOUTUBE, registry.bind("tcp:flow-1", "telegram.org"))
        assertEquals(ServiceId.YOUTUBE, registry.lookup("tcp:flow-1"))
    }

    @Test
    fun expiresFlowAndAllowsFreshClassification() {
        var now = 1_000L
        val registry = FlowRouteRegistry(ttlMillis = 500L, clock = { now })

        registry.bind("udp:flow-2", "discord.com")
        now = 1_501L

        assertNull(registry.lookup("udp:flow-2"))
        assertEquals(ServiceId.TELEGRAM, registry.bind("udp:flow-2", "telegram.org"))
    }

    @Test
    fun unknownFlowCanBeUpgradedWhenHostnameBecomesVisible() {
        val registry = FlowRouteRegistry(clock = { 10L })
        assertNull(registry.bind("tcp:late-sni", null))
        assertEquals(ServiceId.DISCORD, registry.bind("tcp:late-sni", "discord.com"))
        assertEquals(ServiceId.DISCORD, registry.lookup("tcp:late-sni"))
    }

    @Test
    fun unknownHostStaysUnclassifiedAndCanBeRemoved() {
        val registry = FlowRouteRegistry(clock = { 10L })

        assertNull(registry.bind("tcp:unknown", "example.net"))
        assertNull(registry.lookup("tcp:unknown"))
        assertEquals(1, registry.size())

        registry.remove("tcp:unknown")
        assertEquals(0, registry.size())
    }
}
