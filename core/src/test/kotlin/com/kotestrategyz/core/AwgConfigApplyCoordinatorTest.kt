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
        var persisted: String? = null
        val restoredProfiles = mutableListOf<String>()
        override fun activeConfig() = active
        override fun isTunnelUp() = up
        override fun replaceConfig(configText: String) {
            replacements += configText
            if (configText == "candidate-private-config" && failCandidateReplace) {
                up = false
                error("NATIVE_RESTART_FAILED")
            }
            up = true
        }
        override fun awaitHandshake(timeoutMs: Long): Boolean =
            if (replacements.lastOrNull() == "candidate-private-config") candidateHandshake
            else rollbackHandshake
        override fun probeThroughTunnel(): Boolean =
            if (replacements.lastOrNull() == "candidate-private-config") candidateProbe
            else rollbackProbe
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
}
