package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IpFamilyAutoControllerTest {
    private fun v4(ok: Boolean, latency: Long? = 40) = IpFamilyProbe(IpFamily.IPV4, ok, latency)
    private fun v6(ok: Boolean, latency: Long? = 20) = IpFamilyProbe(IpFamily.IPV6, ok, latency)

    @Test fun failoverRequiresTwoFailedSamples() {
        val controller = IpFamilyAutoController(failuresBeforeFailover = 2)
        assertEquals(IpFamily.IPV4, controller.update(IpFamilyMode.AUTO_FAILOVER, v4(true), v6(false)).selected)
        val first = controller.update(IpFamilyMode.AUTO_FAILOVER, v4(false), v6(true))
        assertEquals(IpFamily.IPV4, first.selected)
        assertFalse(first.changed)
        val second = controller.update(IpFamilyMode.AUTO_FAILOVER, v4(false), v6(true))
        assertEquals(IpFamily.IPV6, second.selected)
        assertTrue(second.changed)
    }

    @Test fun staysOnCurrentFamilyUntilPreferredRecoveryIsStable() {
        val controller = IpFamilyAutoController(preferredRecoverySamples = 3)
        controller.update(IpFamilyMode.AUTO_FAILOVER, v4(true, 10), v6(false))
        controller.update(IpFamilyMode.AUTO_FAILOVER, v4(false), v6(true, 30))
        controller.update(IpFamilyMode.AUTO_FAILOVER, v4(false), v6(true, 30))
        assertEquals(IpFamily.IPV6, controller.currentFamily())
        repeat(2) {
            assertEquals(IpFamily.IPV6, controller.update(IpFamilyMode.AUTO_FAILOVER, v4(true, 5), v6(true, 50)).selected)
        }
        val recovered = controller.update(IpFamilyMode.AUTO_FAILOVER, v4(true, 5), v6(true, 50))
        assertEquals(IpFamily.IPV4, recovered.selected)
    }

    @Test fun autoModeDoesNotFlapForSmallLatencyDifferences() {
        val controller = IpFamilyAutoController(minimumLatencyImprovementPercent = 20)
        assertEquals(IpFamily.IPV4, controller.update(IpFamilyMode.AUTO, v4(true, 100), v6(true, 200)).selected)
        val next = controller.update(IpFamilyMode.AUTO, v4(true, 100), v6(true, 85))
        assertEquals(IpFamily.IPV4, next.selected)
    }

    @Test fun autoModeRequiresThreeConsecutiveClearLatencyWinsBeforeSwitching() {
        val controller = IpFamilyAutoController(preferredRecoverySamples = 3)
        assertEquals(IpFamily.IPV4, controller.update(IpFamilyMode.AUTO, v4(true, 100), v6(true, 200)).selected)
        repeat(2) {
            val pending = controller.update(IpFamilyMode.AUTO, v4(true, 100), v6(true, 70))
            assertEquals(IpFamily.IPV4, pending.selected)
            assertFalse(pending.changed)
        }
        val confirmed = controller.update(IpFamilyMode.AUTO, v4(true, 100), v6(true, 70))
        assertEquals(IpFamily.IPV6, confirmed.selected)
        assertTrue(confirmed.changed)
    }

    @Test fun autoModeFailsOverImmediatelyWhenCurrentFamilyIsUnreachable() {
        val controller = IpFamilyAutoController()
        controller.update(IpFamilyMode.AUTO, v4(true, 30), v6(true, 60))
        val fallback = controller.update(IpFamilyMode.AUTO, v4(false), v6(true, 60))
        assertEquals(IpFamily.IPV6, fallback.selected)
        assertTrue(fallback.changed)
        assertEquals("CURRENT_UNREACHABLE_FALLBACK", fallback.reason)
    }

    @Test fun forcedFamilyNeverSilentlyFallsBack() {
        val controller = IpFamilyAutoController()
        val result = controller.update(IpFamilyMode.IPV6_ONLY, v4(true), v6(false))
        assertEquals(null, result.selected)
        assertEquals("FORCED_FAMILY_UNREACHABLE", result.reason)
    }
}
