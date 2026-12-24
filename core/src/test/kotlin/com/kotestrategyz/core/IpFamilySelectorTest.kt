package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IpFamilySelectorTest {
    private val v4 get() = IpFamilyProbe(IpFamily.IPV4, true, 40)
    private val v6 get() = IpFamilyProbe(IpFamily.IPV6, true, 20)
    private val dead4 get() = IpFamilyProbe(IpFamily.IPV4, false)
    private val dead6 get() = IpFamilyProbe(IpFamily.IPV6, false)

    @Test fun autoChoosesLowerLatencyReachableFamily() {
        assertEquals(IpFamily.IPV6, IpFamilySelector.select(IpFamilyMode.AUTO, v4, v6).selected)
    }

    @Test fun autoFallsBackWhenOnlyOneFamilyWorks() {
        assertEquals(IpFamily.IPV4, IpFamilySelector.select(IpFamilyMode.AUTO, v4, dead6).selected)
    }

    @Test fun forcedModeDoesNotSilentlySwitch() {
        assertNull(IpFamilySelector.select(IpFamilyMode.IPV6_ONLY, v4, dead6).selected)
        assertEquals(IpFamily.IPV4, IpFamilySelector.select(IpFamilyMode.IPV4_ONLY, v4, v6).selected)
    }

    @Test fun failoverKeepsHealthyCurrentFamilyEvenIfOtherIsFaster() {
        val result = IpFamilySelector.select(IpFamilyMode.AUTO_FAILOVER, v4, v6, IpFamily.IPV4)
        assertEquals(IpFamily.IPV4, result.selected)
        assertFalse(result.changed)
    }

    @Test fun failoverSwitchesWhenCurrentFamilyFails() {
        val result = IpFamilySelector.select(IpFamilyMode.AUTO_FAILOVER, dead4, v6, IpFamily.IPV4)
        assertEquals(IpFamily.IPV6, result.selected)
        assertTrue(result.changed)
    }

    @Test fun noFamilyAvailableReturnsNoSelection() {
        assertNull(IpFamilySelector.select(IpFamilyMode.AUTO_FAILOVER, dead4, dead6).selected)
    }
}
