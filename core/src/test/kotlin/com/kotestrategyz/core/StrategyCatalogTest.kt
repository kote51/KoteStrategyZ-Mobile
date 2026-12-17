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
    fun preservesUpstreamV17ArgumentsAndLineOrder() {
        val lines = listOf(
            "# upstream",
            "-s3:5:2+sm -f-200 -Qr -a1 -At,r,s,c",
            "-n {sni} -Qr -s1+sm -f-204 -a1",
        )
        val profiles = StrategyCatalog.parseUpstreamV17Catalog(
            lines,
            services = listOf(ServiceId.YOUTUBE, ServiceId.TELEGRAM),
        )

        assertEquals(4, profiles.size)
        assertEquals("byebye-v17-2-youtube", profiles[0].id)
        assertEquals(
            listOf("ciadpi", "-s3:5:2+sm", "-f-200", "-Qr", "-a1", "-At,r,s,c"),
            profiles[0].engineArgs,
        )
        assertEquals(
            listOf("ciadpi", "-n", "{sni}", "-Qr", "-s1+sm", "-f-204", "-a1"),
            profiles[1].engineArgs,
        )
        assertEquals(ServiceId.TELEGRAM, profiles[2].service)
        assertEquals(profiles[0].engineArgs, profiles[2].engineArgs)
    }

    @Test
    fun boundsUpstreamCatalogAndRejectsMalformedEntries() {
        val profiles = StrategyCatalog.parseUpstreamV17Catalog(
            listOf("-s1", "-d1", "-q1"),
            services = listOf(ServiceId.DISCORD),
            maxProfilesPerService = 2,
        )
        assertEquals(2, profiles.size)
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("not-a-command"))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1"), maxProfilesPerService = 129)
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1", "-d1"), maxProfilesPerService = 1)
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1", "-d1"), maxCatalogLines = 1)
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1"), services = emptyList())
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1"), services = listOf(ServiceId.TELEGRAM, ServiceId.TELEGRAM))
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseUpstreamV17Catalog(listOf("-s1 " + "x".repeat(257)))
        }
    }

    @Test
    fun rejectsMissingCatalogInsteadOfSilentlyStartingWithoutStrategies() {
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            StrategyCatalog.parseByeByeDpi(emptyList())
        }
    }
}
