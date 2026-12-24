package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DnsLeakProtectionPolicyTest {
    @Test
    fun onlyVerifiedAwgRouteIsForwardedAsProtected() {
        val decision = DnsLeakProtectionPolicy.decide(
            DnsLeakMode.FAIL_CLOSED, DnsTunnelState.UP, DnsRouteEvidence.VERIFIED_AWG,
        )
        assertEquals(DnsPacketAction.FORWARD_THROUGH_AWG, decision.action)
        assertFalse(decision.degraded)
    }

    @Test
    fun failClosedBlocksUnknownPhysicalAndUnavailableTunnel() {
        listOf(
            DnsTunnelState.DOWN to DnsRouteEvidence.UNKNOWN,
            DnsTunnelState.STARTING to DnsRouteEvidence.UNKNOWN,
            DnsTunnelState.UP to DnsRouteEvidence.UNKNOWN,
            DnsTunnelState.UP to DnsRouteEvidence.VERIFIED_PHYSICAL,
        ).forEach { (tunnel, evidence) ->
            val decision = DnsLeakProtectionPolicy.decide(DnsLeakMode.FAIL_CLOSED, tunnel, evidence)
            assertEquals(DnsPacketAction.BLOCK, decision.action)
            assertTrue(decision.degraded)
        }
    }

    @Test
    fun failOpenIsExplicitlyMarkedDegraded() {
        val decision = DnsLeakProtectionPolicy.decide(
            DnsLeakMode.FAIL_OPEN, DnsTunnelState.UP, DnsRouteEvidence.VERIFIED_PHYSICAL,
        )
        assertEquals(DnsPacketAction.ALLOW_DEGRADED, decision.action)
        assertTrue(decision.degraded)
        assertTrue(decision.reason.endsWith("_FAIL_OPEN"))
    }
}
