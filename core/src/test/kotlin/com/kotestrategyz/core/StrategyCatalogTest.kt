package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StrategyCatalogTest {
    @Test
    fun emitsOnlyArgumentsSupportedByBundledByeDpiV013() {
        val profiles = StrategyCatalog.parseByeByeDpi(
            listOf("-Q -s3:5:2+sm -At,r,s,c", "-S -Y", "-d1"),
            services = listOf(ServiceId.YOUTUBE, ServiceId.TELEGRAM),
            maxProfilesPerService = 20,
        )

        assertEquals(16, profiles.size)
        assertEquals(listOf("ciadpi", "-s1"), profiles.first().engineArgs)
        assertEquals(listOf("ciadpi", "-s1", "-q1"), profiles[7].engineArgs)
        assertEquals(ServiceId.YOUTUBE, profiles.first().service)
        assertEquals(ServiceId.TELEGRAM, profiles.last().service)
        profiles.forEach { profile ->
            assertTrue(profile.engineArgs.drop(1).all { it in setOf("-s1", "-d1", "-q1", "-o1+s", "-r1+s") })
            assertTrue(profile.engineArgs.none { it == "-Q" || it == "-S" || it == "-Y" })
        }
    }

    @Test
    fun enforcesCandidateLimitPerService() {
        val profiles = StrategyCatalog.parseByeByeDpi(
            listOf("-Q invalid source catalog line"),
            services = listOf(ServiceId.DISCORD),
            maxProfilesPerService = 2,
        )
        assertEquals(2, profiles.size)
        assertEquals(listOf("ciadpi", "-s1"), profiles.first().engineArgs)
    }

    @Test
    fun exposesOnlyEightStableAndroidV013FamilyIds() {
        val ids = StrategyCatalog.androidV013FamilyIds()
        assertEquals((1..8).map { "bbdpi-v013-$it" }, ids)
        assertTrue(ids.all(StrategyCatalog::isAndroidV013FamilyId))
        assertTrue(!StrategyCatalog.isAndroidV013FamilyId("balanced"))
        assertTrue(!StrategyCatalog.isAndroidV013FamilyId("bbdpi-v014-1"))
        val resolved = StrategyCatalog.resolveAndroidV013Family("bbdpi-v013-6", ServiceId.TELEGRAM)
        assertEquals("bbdpi-v013-6-telegram", resolved?.id)
        assertEquals(listOf("ciadpi", "-s1", "-r1+s"), resolved?.engineArgs)
        assertEquals(null, StrategyCatalog.resolveAndroidV013Family("balanced", ServiceId.TELEGRAM))
    }

    @Test
    fun rejectsMissingCatalogInsteadOfSilentlyStartingWithoutStrategies() {
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseByeByeDpi(emptyList())
        }
    }
}
