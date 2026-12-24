package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class StrategySelectorTest {
    private fun profile(id: String, service: ServiceId) =
        StrategyProfile(id, service, listOf("--profile", id))

    private fun result(service: ServiceId, profileId: String, passed: Boolean) =
        ProbeResult(service, profileId, passed, 40L, 1_000L)

    @Test
    fun failureRollsBackOnlyTheAffectedService() {
        val selector = StrategySelector(
            listOf(
                profile("yt-a", ServiceId.YOUTUBE),
                profile("yt-b", ServiceId.YOUTUBE),
                profile("dc-a", ServiceId.DISCORD),
                profile("dc-b", ServiceId.DISCORD),
                profile("tg-a", ServiceId.TELEGRAM),
                profile("tg-b", ServiceId.TELEGRAM),
            ),
            maxFailuresBeforeRollback = 1,
        )

        selector.record(result(ServiceId.TELEGRAM, "tg-a", passed = false))

        assertEquals("tg-b", selector.activeProfile(ServiceId.TELEGRAM)?.id)
        assertEquals("yt-a", selector.activeProfile(ServiceId.YOUTUBE)?.id)
        assertEquals("dc-a", selector.activeProfile(ServiceId.DISCORD)?.id)
    }

    @Test
    fun passingProbeActivatesItsProfileAndResetsFailureCounter() {
        val selector = StrategySelector(
            listOf(profile("yt-a", ServiceId.YOUTUBE), profile("yt-b", ServiceId.YOUTUBE)),
            maxFailuresBeforeRollback = 2,
        )

        selector.record(result(ServiceId.YOUTUBE, "yt-a", passed = false))
        selector.record(result(ServiceId.YOUTUBE, "yt-a", passed = true))

        assertEquals("yt-a", selector.activeProfile(ServiceId.YOUTUBE)?.id)
    }

    @Test
    fun unknownProfileCannotChangeSelection() {
        val selector = StrategySelector(listOf(profile("tg-a", ServiceId.TELEGRAM)))
        val current = selector.activeProfile(ServiceId.TELEGRAM)

        val after = selector.record(result(ServiceId.TELEGRAM, "not-installed", passed = false))

        assertNotNull(current)
        assertEquals(current.id, after?.id)
    }
}
