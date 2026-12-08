package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VpnConfigParserTest {
    private val keyA = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    private val keyB = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
    private fun config(extraInterface: String = "", extraPeer: String = "") = """
        [Interface]
        PrivateKey = $keyA
        Address = 10.7.0.2/32, fd00::2/128
        DNS = 1.1.1.1, 2606:4700:4700::1111
        $extraInterface
        [Peer]
        PublicKey = $keyB
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = vpn.example.net:51820
        $extraPeer
    """.trimIndent()

    @Test fun parsesStandardWireGuardWithoutExposingSecrets() {
        val result = VpnConfigParser.parse(config())
        assertTrue(result.isValid, result.errors.joinToString())
        val summary = assertNotNull(result.summary)
        assertEquals(VpnProtocol.WIREGUARD, summary.protocol)
        assertEquals(1, summary.peerCount)
        assertEquals(listOf("vpn.example.net:51820"), summary.endpoints)
        assertFalse(result.toString().contains(keyA))
        assertFalse(summary.toString().contains(keyA))
    }

    @Test fun normalizesBareIpv4AndIpv6InterfaceAddresses() {
        val bare = config().replace("10.7.0.2/32, fd00::2/128", "172.16.0.2, 2606:4700:110:8502:5ef9:7ef3:3cc5:c861")
        val result = VpnConfigParser.parse(bare)
        assertTrue(result.isValid, result.errors.joinToString())
        assertEquals(
            listOf("172.16.0.2/32", "2606:4700:110:8502:5ef9:7ef3:3cc5:c861/128"),
            result.summary?.addresses,
        )
    }

    @Test fun detectsAmneziaFromObfuscationDirectives() {
        val result = VpnConfigParser.parse(config(extraPeer = "Jc = 4\nJmin = 40\nJmax = 70\nS1 = 0\nH1 = 123456"))
        assertTrue(result.isValid, result.errors.joinToString())
        assertEquals(VpnProtocol.AMNEZIA_WG, result.summary?.protocol)
        assertEquals(setOf("Jc", "Jmin", "Jmax", "S1", "H1"), result.summary?.amneziaParameters)
    }

    @Test fun rejectsMalformedKeysAndMissingAllowedRoutes() {
        val bad = config().replace(keyA, "not-a-key").replace("AllowedIPs = 0.0.0.0/0, ::/0", "AllowedIPs =")
        val result = VpnConfigParser.parse(bad)
        assertFalse(result.isValid)
        assertTrue(result.errors.any { "PrivateKey" in it })
        assertTrue(result.errors.any { "AllowedIPs" in it })
    }

    @Test fun warnsOnHooksInsteadOfExecutingThem() {
        val result = VpnConfigParser.parse(config(extraInterface = "PreUp = touch /tmp/pwned"))
        assertTrue(result.isValid, result.errors.joinToString())
        assertTrue(result.warnings.any { "PreUp" in it })
    }

    @Test fun rejectsInvalidEndpointPort() {
        val result = VpnConfigParser.parse(config().replace("vpn.example.net:51820", "vpn.example.net:99999"))
        assertFalse(result.isValid)
        assertTrue(result.errors.any { "Endpoint" in it })
    }
}
