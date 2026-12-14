package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwgConfigApplyCoordinatorTest {
    private class FakeRuntime(
        var active: String? = "previous-private-config",
        var up: Boolean = true,
        var candidateHandshake: Boolean = true,
        var candidateProbe: Boolean = true,
        var rollbackHandshake: Boolean = true,
        var rollbackProbe: Boolean = true,
        var failCandidateReplace: Boolean = false,
        var failDependentRestore: Boolean = false,
    ) : AwgConfigRuntime {
        val replacements = mutableListOf<String>()
        private var firstCandidateConfig: String? = null
        var persisted: String? = null
        val restoredProfiles = mutableListOf<String>()
        val routedProbeTargets = mutableListOf<AwgProbeTarget>()
        override fun activeConfig() = active
        override fun isTunnelUp() = up
        override fun replaceConfig(configText: String) {
            if (firstCandidateConfig == null) firstCandidateConfig = configText
            replacements += configText
            if (configText == "candidate-private-config" && failCandidateReplace) {
                up = false
                error("NATIVE_RESTART_FAILED")
            }
            up = true
        }
        override fun awaitHandshake(timeoutMs: Long): Boolean =
            if (replacements.lastOrNull() == firstCandidateConfig) candidateHandshake
            else rollbackHandshake
        override fun probeThroughTunnel(): Boolean =
            if (replacements.lastOrNull() == firstCandidateConfig) candidateProbe
            else rollbackProbe
        override fun probeThroughTunnel(target: AwgProbeTarget): Boolean {
            routedProbeTargets += target
            return probeThroughTunnel()
        }
        override fun persistActiveConfig(configText: String) {
            persisted = configText
            active = configText
        }
        override fun onConfigRestored(configText: String) {
            if (failDependentRestore) error("DEPENDENT_ROUTE_RESTORE_FAILED")
            restoredProfiles += configText
        }
    }

    @Test fun requiresExplicitApprovalBeforeTouchingRuntime() {
        val runtime = FakeRuntime()
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", false)
        assertEquals(AwgConfigApplyStatus.APPROVAL_REQUIRED, result.status)
        assertTrue(runtime.replacements.isEmpty())
        assertEquals(null, runtime.persisted)
        assertTrue(runtime.restoredProfiles.isEmpty())
    }

    @Test fun refusesToApplyWithoutLiveTunnelOrPreviousConfig() {
        assertEquals(
            AwgConfigApplyStatus.TUNNEL_NOT_UP,
            AwgConfigApplyCoordinator(FakeRuntime(up = false)).apply("candidate-private-config", true).status,
        )
        assertEquals(
            AwgConfigApplyStatus.PREVIOUS_CONFIG_UNAVAILABLE,
            AwgConfigApplyCoordinator(FakeRuntime(active = null)).apply("candidate-private-config", true).status,
        )
    }

    @Test fun persistsCandidateOnlyAfterHandshakeAndTunnelProbePass() {
        val runtime = FakeRuntime()
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", true)
        assertEquals(AwgConfigApplyStatus.APPLIED, result.status)
        assertEquals(listOf("candidate-private-config"), runtime.replacements)
        assertEquals("candidate-private-config", runtime.persisted)
        assertEquals("candidate-private-config", runtime.active)
        assertTrue(runtime.restoredProfiles.isEmpty())
    }

    @Test fun failedCandidateProbeRestoresPreviousConfigAndDependentRoutes() {
        val runtime = FakeRuntime(candidateProbe = false)
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", true)
        assertEquals(AwgConfigApplyStatus.CANDIDATE_FAILED_ROLLED_BACK, result.status)
        assertEquals(listOf("candidate-private-config", "previous-private-config"), runtime.replacements)
        assertEquals(null, runtime.persisted)
        assertEquals("previous-private-config", runtime.active)
        assertEquals(listOf("previous-private-config"), runtime.restoredProfiles)
    }

    @Test fun failedCandidateRestartAlsoAttemptsRollback() {
        val runtime = FakeRuntime(failCandidateReplace = true)
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", true)
        assertEquals(AwgConfigApplyStatus.CANDIDATE_FAILED_ROLLED_BACK, result.status)
        assertEquals(listOf("candidate-private-config", "previous-private-config"), runtime.replacements)
        assertFalse(runtime.persisted == "candidate-private-config")
        assertEquals(listOf("previous-private-config"), runtime.restoredProfiles)
    }

    @Test fun reportsRollbackFailureInsteadOfClaimingRecovery() {
        val runtime = FakeRuntime(candidateHandshake = false, rollbackProbe = false)
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", true)
        assertEquals(AwgConfigApplyStatus.ROLLBACK_FAILED, result.status)
        assertEquals(null, runtime.persisted)
        assertTrue(runtime.restoredProfiles.isEmpty())
    }

    @Test fun dependentRouteRestoreFailureIsReportedAsRollbackFailure() {
        val runtime = FakeRuntime(candidateProbe = false, failDependentRestore = true)
        val result = AwgConfigApplyCoordinator(runtime).apply("candidate-private-config", true)
        assertEquals(AwgConfigApplyStatus.ROLLBACK_FAILED, result.status)
        assertEquals("AWG_DEPENDENT_ROUTE_RESTORE_FAILED", result.reason)
        assertTrue(runtime.restoredProfiles.isEmpty())
    }

    @Test fun rejectsEmptyOversizedAndUnchangedCandidates() {
        val runtime = FakeRuntime()
        val coordinator = AwgConfigApplyCoordinator(runtime)
        assertEquals(AwgConfigApplyStatus.CANDIDATE_REJECTED, coordinator.apply("", true).status)
        assertEquals(
            AwgConfigApplyStatus.CANDIDATE_REJECTED,
            coordinator.apply("previous-private-config", true).status,
        )
        assertTrue(runtime.replacements.isEmpty())
    }

    private fun awgConfig(allowed: String, endpoint: String) = """
        [Interface]
        PrivateKey = private
        Address = 10.0.0.2/32

        [Peer]
        PublicKey = public
        Endpoint = $endpoint:51820
        AllowedIPs = $allowed
    """.trimIndent()

    @Test fun targetProbeMustBeCoveredByCandidateAndPreviousBeforeTunnelRestart() {
        val previous = awgConfig("10.20.0.0/16", "old.example")
        val candidate = awgConfig("10.30.0.0/16", "new.example")
        val runtime = FakeRuntime(active = previous)
        val result = AwgConfigApplyCoordinator(runtime).apply(
            candidate,
            true,
            AwgProbeTarget("10.30.1.2", "probe.example.org"),
        )
        assertEquals(AwgConfigApplyStatus.CANDIDATE_REJECTED, result.status)
        assertEquals("AWG_PROBE_TARGET_NOT_COVERED_BY_PREVIOUS", result.reason)
        assertTrue(runtime.replacements.isEmpty())
    }

    @Test fun literalIpProbeTargetIsPassedToRuntimeOnlyAfterBothProfilesCoverIt() {
        val previous = awgConfig("10.20.0.0/16, 10.30.0.0/16", "old.example")
        val candidate = awgConfig("10.30.0.0/16, 10.20.0.0/16", "new.example")
        val runtime = FakeRuntime(active = previous)
        val target = AwgProbeTarget("10.30.1.2", "probe.example.org", 443)
        val result = AwgConfigApplyCoordinator(runtime).apply(candidate, true, target)
        assertEquals(AwgConfigApplyStatus.APPLIED, result.status)
        assertEquals(listOf(target), runtime.routedProbeTargets)
        assertEquals(listOf(candidate), runtime.replacements)
    }

    @Test fun rejectsInvalidTlsProbeNameBeforeReplacingTunnel() {
        val previous = awgConfig("10.20.0.0/16", "old.example")
        val candidate = awgConfig("10.20.0.0/16, 10.30.0.0/16", "new.example")
        val runtime = FakeRuntime(active = previous)
        val result = AwgConfigApplyCoordinator(runtime).apply(
            candidate,
            true,
            AwgProbeTarget("10.30.1.2", "not a hostname"),
        )
        assertEquals(AwgConfigApplyStatus.CANDIDATE_REJECTED, result.status)
        assertEquals("AWG_PROBE_TLS_NAME_INVALID", result.reason)
        assertTrue(runtime.replacements.isEmpty())
    }


    @Test fun targetProbeIsReusedToVerifyRollback() {
        val previous = awgConfig("10.20.0.0/16, 10.30.0.0/16", "old.example")
        val candidate = awgConfig("10.30.0.0/16, 10.20.0.0/16", "new.example")
        val runtime = FakeRuntime(active = previous, candidateProbe = false)
        val target = AwgProbeTarget("10.30.1.2", "probe.example.org")
        val result = AwgConfigApplyCoordinator(runtime).apply(candidate, true, target)
        assertEquals(AwgConfigApplyStatus.CANDIDATE_FAILED_ROLLED_BACK, result.status)
        assertEquals(listOf(target, target), runtime.routedProbeTargets)
        assertEquals(listOf(candidate, previous), runtime.replacements)
    }

    @Test fun targetNotCoveredByCandidateIsRejectedBeforeRestart() {
        val previous = awgConfig("10.20.0.0/16, 10.30.0.0/16", "old.example")
        val candidate = awgConfig("10.20.0.0/16", "new.example")
        val runtime = FakeRuntime(active = previous)
        val result = AwgConfigApplyCoordinator(runtime).apply(
            candidate,
            true,
            AwgProbeTarget("10.30.1.2", "probe.example.org"),
        )
        assertEquals(AwgConfigApplyStatus.CANDIDATE_REJECTED, result.status)
        assertEquals("AWG_PROBE_TARGET_NOT_COVERED_BY_CANDIDATE", result.reason)
        assertTrue(runtime.replacements.isEmpty())
    }


    @Test fun handshakeFreshnessRejectsPreviousHandshakeEvenWithinRestartSecond() {
        assertFalse(AwgHandshakeFreshness.isFresh(1_800_000_000L, 1_800_000_000L, 1_800_000_000L))
        assertFalse(AwgHandshakeFreshness.isFresh(1_800_000_000L, 1_800_000_001L, 1_799_999_999L))
        assertTrue(AwgHandshakeFreshness.isFresh(1_800_000_001L, 1_800_000_000L, 1_800_000_000L))
        assertFalse(AwgHandshakeFreshness.isFresh(0L, 1_800_000_000L, 0L))
    }

}
