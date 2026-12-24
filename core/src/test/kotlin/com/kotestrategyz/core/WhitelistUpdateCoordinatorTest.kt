package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhitelistUpdateCoordinatorTest {
    private class FakeApplier : WhitelistRouteApplier {
        var applyCalls = 0
        var restoreCalls = 0
        var applyResult = true
        var restoreResult = true
        var appliedRules: List<WhitelistRule> = emptyList()
        var restoredRules: List<WhitelistRule> = emptyList()

        override fun apply(sourceId: String, rules: List<WhitelistRule>): Boolean {
            applyCalls++
            appliedRules = rules
            return applyResult
        }

        override fun restore(sourceId: String, previousRules: List<WhitelistRule>): Boolean {
            restoreCalls++
            restoredRules = previousRules
            return restoreResult
        }
    }

    private fun snapshot(
        revision: String,
        digest: String,
        loadedAt: Long,
        values: List<String>,
        purpose: WhitelistPurpose = WhitelistPurpose.DIRECT_BYPASS,
    ) = WhitelistSnapshot(
        sourceId = "community-feed",
        sourceTier = WhitelistSourceTier.COMMUNITY,
        revision = revision,
        contentSha256 = digest.repeat(64).take(64),
        loadedAtEpochMs = loadedAt,
        rules = values.map {
            WhitelistRule(WhitelistRuleType.DOMAIN, it, "community-feed", WhitelistSourceTier.COMMUNITY, "", purpose)
        },
        purpose = purpose,
    )

    @Test fun previewShowsAddedAndRemovedRulesWithoutApplying() {
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot("r1", "a", 1000, listOf("old.example", "shared.example"))))
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r2", "b", 2000, listOf("new.example", "shared.example")))
        assertEquals(1, preview.addedRules)
        assertEquals(1, preview.removedRules)
        assertEquals(0, applier.applyCalls)
        assertEquals("r1", engine.snapshot("community-feed")?.revision)
    }

    @Test fun commitRequiresBothUserApprovalAndSuccessfulProbe() {
        val engine = WhitelistEngine()
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r1", "a", 1000, listOf("example.com")))

        assertEquals(
            WhitelistApplyStatus.APPROVAL_REQUIRED,
            coordinator.commit(preview, userApproved = false, probePassed = true).status,
        )
        assertEquals(
            WhitelistApplyStatus.PROBE_REQUIRED,
            coordinator.commit(preview, userApproved = true, probePassed = false).status,
        )
        assertEquals(0, applier.applyCalls)
        assertTrue(engine.snapshot("community-feed") == null)
    }

    @Test fun invalidCandidateNeverReachesRouteApplier() {
        val engine = WhitelistEngine()
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val invalid = WhitelistUpdatePreview(
            candidate = snapshot("r1", "a", 1000, emptyList()),
            expectedPreviousRevision = null,
            expectedPreviousSha256 = null,
            addedRules = 0,
            removedRules = 0,
        )
        val result = coordinator.commit(invalid, userApproved = true, probePassed = true)
        assertEquals(WhitelistApplyStatus.INVALID_CANDIDATE, result.status)
        assertEquals(0, applier.applyCalls)
    }


    @Test fun nonBypassPurposesCannotReachTheRouteApplier() {
        listOf(WhitelistPurpose.UNCLASSIFIED, WhitelistPurpose.ALLOW_ONLY, WhitelistPurpose.DPI_BLOCKLIST)
            .forEach { purpose ->
                val engine = WhitelistEngine()
                val applier = FakeApplier()
                val coordinator = WhitelistUpdateCoordinator(engine, applier)
                val preview = coordinator.preview(snapshot("r1", "a", 1000, listOf("example.com"), purpose))
                val result = coordinator.commit(preview, userApproved = true, probePassed = true)
                assertEquals(WhitelistApplyStatus.PURPOSE_NOT_ROUTABLE, result.status, purpose.name)
                assertEquals(0, applier.applyCalls, "$purpose must not touch the route applier")
                assertTrue(engine.snapshot("community-feed") == null)
            }
    }

    @Test fun successfulCommitAppliesRouteAndInstallsSnapshot() {
        val engine = WhitelistEngine()
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r1", "a", 1000, listOf("example.com")))
        val result = coordinator.commit(preview, userApproved = true, probePassed = true)

        assertEquals(WhitelistApplyStatus.APPLIED, result.status)
        assertEquals(1, applier.applyCalls)
        assertEquals("r1", engine.snapshot("community-feed")?.revision)
        assertEquals(listOf("example.com"), applier.appliedRules.map { it.value })
    }

    @Test fun identicalRefreshIsANoOp() {
        val engine = WhitelistEngine()
        val current = snapshot("r1", "a", 1000, listOf("example.com"))
        assertTrue(engine.install(current))
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(current.copy(loadedAtEpochMs = 2000))
        val result = coordinator.commit(preview, userApproved = true, probePassed = true)
        assertEquals(WhitelistApplyStatus.NO_CHANGES, result.status)
        assertEquals(0, applier.applyCalls)
        assertEquals("r1", engine.snapshot("community-feed")?.revision)
    }

    @Test fun routeApplyFailureLeavesPreviousSnapshotUntouched() {
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot("r1", "a", 1000, listOf("old.example"))))
        val applier = FakeApplier().apply { applyResult = false }
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r2", "b", 2000, listOf("new.example")))
        val result = coordinator.commit(preview, userApproved = true, probePassed = true)

        assertEquals(WhitelistApplyStatus.ROUTE_APPLY_FAILED, result.status)
        assertEquals("r1", engine.snapshot("community-feed")?.revision)
        assertEquals(0, applier.restoreCalls)
    }

    @Test fun stalePreviewCannotOverwriteNewerSnapshot() {
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot("r1", "a", 1000, listOf("old.example"))))
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r2", "b", 2000, listOf("new.example")))
        assertTrue(engine.install(snapshot("r3", "c", 3000, listOf("latest.example"))))

        val result = coordinator.commit(preview, userApproved = true, probePassed = true)
        assertEquals(WhitelistApplyStatus.PREVIEW_STALE, result.status)
        assertEquals(0, applier.applyCalls)
        assertEquals("r3", engine.snapshot("community-feed")?.revision)
    }

    @Test fun engineInstallFailureRestoresPreviouslyAppliedRoutes() {
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot("r1", "a", 2000, listOf("old.example"))))
        val applier = FakeApplier()
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r2", "b", 1000, listOf("new.example")))

        val result = coordinator.commit(preview, userApproved = true, probePassed = true)
        assertEquals(WhitelistApplyStatus.ENGINE_INSTALL_FAILED_ROLLED_BACK, result.status)
        assertEquals(1, applier.applyCalls)
        assertEquals(1, applier.restoreCalls)
        assertEquals(listOf("old.example"), applier.restoredRules.map { it.value })
        assertEquals("r1", engine.snapshot("community-feed")?.revision)
    }

    @Test fun rollbackFailureIsReportedExplicitly() {
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot("r1", "a", 2000, listOf("old.example"))))
        val applier = FakeApplier().apply { restoreResult = false }
        val coordinator = WhitelistUpdateCoordinator(engine, applier)
        val preview = coordinator.preview(snapshot("r2", "b", 1000, listOf("new.example")))

        val result = coordinator.commit(preview, userApproved = true, probePassed = true)
        assertEquals(WhitelistApplyStatus.ROLLBACK_FAILED, result.status)
    }
}
