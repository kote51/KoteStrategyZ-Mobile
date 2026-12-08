package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StrategyCatalogTest {
    @Test
    fun parsesPresetsForEachServiceAndKeepsArgumentBoundaries() {
        val profiles = StrategyCatalog.parseByeByeDpi(
            listOf("-q 1 -f 2", "# comment", "-d 1 -s 3"),
            services = listOf(ServiceId.YOUTUBE, ServiceId.TELEGRAM),
            maxProfilesPerService = 10,
        )

        assertEquals(4, profiles.size)
        assertEquals(listOf("ciadpi", "-q", "1", "-f", "2"), profiles.first().engineArgs)
        assertEquals(ServiceId.YOUTUBE, profiles.first().service)
        assertEquals(ServiceId.TELEGRAM, profiles.last().service)
    }

    @Test
    fun filtersLinuxOnlyFlagsAndIgnoresInvalidLines() {
        val profiles = StrategyCatalog.parseByeByeDpi(
            listOf("-q 1 -S", "-d 1 -Y", "not-an-option", "-f -1"),
            services = listOf(ServiceId.DISCORD),
        )

        assertEquals(1, profiles.size)
        assertTrue(profiles.single().engineArgs.contains("-f"))
        assertFalse(profiles.single().engineArgs.contains("-S"))
    }

    @Test
    fun enforcesCandidateLimit() {
        val profiles = StrategyCatalog.parseByeByeDpi(
            listOf("-q 1", "-d 1", "-f 1"),
            services = listOf(ServiceId.YOUTUBE),
            maxProfilesPerService = 2,
        )
        assertEquals(2, profiles.size)
    }
}
