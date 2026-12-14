package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhitelistAwgConfigPlannerTest {
    private val config = """
        [Interface]
        PrivateKey = REDACTED
        Address = 10.0.0.2/32
        DNS = 1.1.1.1

        [Peer]
        PublicKey = REDACTED
        Endpoint = vpn.example.org:51820
        AllowedIPs = 10.0.0.0/8, 192.0.2.0/24
        PersistentKeepalive = 25
    """.trimIndent()

    private fun rule(
        value: String,
        type: WhitelistRuleType = WhitelistRuleType.IP_CIDR,
        purpose: WhitelistPurpose = WhitelistPurpose.DIRECT_BYPASS,
    ) = WhitelistRule(
        type = type,
        value = value,
        sourceId = "community-feed",
        sourceTier = WhitelistSourceTier.COMMUNITY,
        reason = "test",
        purpose = purpose,
    )

    @Test fun mergesOnlyNormalizedCidrsIntoTheSinglePeerAndPreservesExistingRules() {
        val result = WhitelistAwgConfigPlanner.plan(
            config,
            listOf(rule("198.51.100.77/24"), rule("192.0.2.0/24")),
        )
        assertTrue(result.isSuccess)
        val plan = result.getOrThrow()
        assertTrue(plan.configText.contains("AllowedIPs = 10.0.0.0/8, 192.0.2.0/24, 198.51.100.0/24"))
        assertEquals(listOf("198.51.100.0/24"), plan.addedCidrs)
        assertEquals(listOf("192.0.2.0/24"), plan.unchangedCidrs)
        assertTrue(plan.configText.contains("PrivateKey = REDACTED"))
        assertTrue(plan.configText.contains("Endpoint = vpn.example.org:51820"))
    }

    @Test fun rejectsDomainRulesUntilDnsRouteAdapterExists() {
        val result = WhitelistAwgConfigPlanner.plan(
            config,
            listOf(rule("example.org", WhitelistRuleType.DOMAIN)),
        )
        assertTrue(result.isFailure)
        assertEquals("WHITELIST_DOMAIN_ROUTES_REQUIRE_DNS_ADAPTER", result.exceptionOrNull()?.message)
    }

    @Test fun rejectsNonBypassPurposesAndMultiplePeers() {
        val allowOnly = WhitelistAwgConfigPlanner.plan(
            config,
            listOf(rule("198.51.100.0/24", purpose = WhitelistPurpose.ALLOW_ONLY)),
        )
        assertTrue(allowOnly.isFailure)
        assertEquals("WHITELIST_PURPOSE_NOT_DIRECT_BYPASS", allowOnly.exceptionOrNull()?.message)

        val multiPeer = WhitelistAwgConfigPlanner.plan(
            config + "\n\n[Peer]\nPublicKey = OTHER\nAllowedIPs = 203.0.113.0/24",
            listOf(rule("198.51.100.0/24")),
        )
        assertTrue(multiPeer.isFailure)
        assertEquals("AWG_CONFIG_SINGLE_PEER_REQUIRED", multiPeer.exceptionOrNull()?.message)
    }

    @Test fun rejectsMalformedOrEmptyAllowedIpsWithoutChangingInput() {
        val malformed = config.replace("10.0.0.0/8, 192.0.2.0/24", "not-a-cidr")
        val result = WhitelistAwgConfigPlanner.plan(malformed, listOf(rule("198.51.100.0/24")))
        assertTrue(result.isFailure)
        assertFalse(result.isSuccess)
        assertTrue(WhitelistAwgConfigPlanner.plan(config, emptyList()).isFailure)
    }

    @Test fun probeTargetMustBeLiteralAndCoveredByAllowedIpsForBothFamilies() {
        assertTrue(WhitelistAwgConfigPlanner.isProbeTargetCovered(config, "10.20.30.40").getOrThrow())
        assertTrue(WhitelistAwgConfigPlanner.isProbeTargetCovered(config, "192.0.2.77").getOrThrow())
        assertFalse(WhitelistAwgConfigPlanner.isProbeTargetCovered(config, "198.51.100.10").getOrThrow())
        assertTrue(WhitelistAwgConfigPlanner.isProbeTargetCovered(
            config.replace("10.0.0.0/8, 192.0.2.0/24", "2001:db8::/32, 192.0.2.0/24"),
            "2001:db8::1234",
        ).getOrThrow())
        val hostname = WhitelistAwgConfigPlanner.isProbeTargetCovered(config, "probe.example.org")
        assertTrue(hostname.isFailure)
        assertEquals("AWG_PROBE_TARGET_MUST_BE_LITERAL_IP", hostname.exceptionOrNull()?.message)
        val shorthandIpv4 = WhitelistAwgConfigPlanner.isProbeTargetCovered(config, "192.0.2")
        assertTrue(shorthandIpv4.isFailure)
        assertEquals("AWG_PROBE_TARGET_INVALID", shorthandIpv4.exceptionOrNull()?.message)

        val ambiguous = WhitelistAwgConfigPlanner.isProbeTargetCovered(
            config.replace("AllowedIPs = 10.0.0.0/8, 192.0.2.0/24", "AllowedIPs = 10.0.0.0/8\nAllowedIPs = 192.0.2.0/24"),
            "10.1.2.3",
        )
        assertTrue(ambiguous.isFailure)
        assertEquals("AWG_ALLOWEDIPS_ENTRY_AMBIGUOUS", ambiguous.exceptionOrNull()?.message)
    }


    @Test fun keepsExistingIpv4AndIpv6DefaultRoutesButDoesNotAllowFeedsToAddThem() {
        val fullTunnel = config.replace(
            "10.0.0.0/8, 192.0.2.0/24",
            "0.0.0.0/0, ::/0",
        )
        val planned = WhitelistAwgConfigPlanner.plan(fullTunnel, listOf(rule("198.51.100.0/24")))
        assertTrue(planned.isSuccess)
        assertTrue(planned.getOrThrow().configText.contains("0.0.0.0/0, ::/0, 198.51.100.0/24"))
        assertTrue(WhitelistAwgConfigPlanner.isProbeTargetCovered(fullTunnel, "203.0.113.8").getOrThrow())
        assertTrue(WhitelistAwgConfigPlanner.isProbeTargetCovered(fullTunnel, "2001:db8::8").getOrThrow())
        assertTrue(WhitelistAwgConfigPlanner.plan(fullTunnel, listOf(rule("0.0.0.0/0"))).isFailure)
    }

}
