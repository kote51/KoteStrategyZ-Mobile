package com.kotestrategyz.core

/**
 * A literal-IP probe target used to verify candidate and rollback routes.
 * TLS identity is validated independently through [tlsServerName].
 */
data class AwgProbeTarget(
    val address: String,
    val tlsServerName: String,
    val port: Int = 443,
)

/**
 * Rejects stale WireGuard handshake timestamps, including the same-second
 * case caused by diagnostics APIs that expose only whole-second precision.
 */
object AwgHandshakeFreshness {
    fun isFresh(handshakeEpochSeconds: Long, startedAtEpochSeconds: Long, previousEpochSeconds: Long): Boolean =
        handshakeEpochSeconds > 0L &&
            handshakeEpochSeconds >= startedAtEpochSeconds &&
            handshakeEpochSeconds > previousEpochSeconds
}

/**
 * Narrow platform boundary for a transactional AWG config replacement.
 *
 * Implementations must use the existing KSZ GoBackend/Tunnel instance (never
 * create a second VpnService). [replaceConfig] must stop and restart that same
 * tunnel with the supplied config. [persistActiveConfig] must write encrypted
 * app-private storage and must not log or expose the config text.
 */
interface AwgConfigRuntime {
    /** Last-known-good config loaded from encrypted storage, not a live backend dump. */
    fun activeConfig(): String?
    fun isTunnelUp(): Boolean
    fun replaceConfig(configText: String)
    fun awaitHandshake(timeoutMs: Long): Boolean
    /** Must probe through the AWG tunnel, not the physical underlay. */
    fun probeThroughTunnel(): Boolean
    /** Probe a literal IP routed by the candidate, with TLS identity checked against tlsServerName. */
    fun probeThroughTunnel(target: AwgProbeTarget): Boolean = probeThroughTunnel()
    fun persistActiveConfig(configText: String)

    /**
     * Restore dependent routing only after the previous profile is live and verified.
     * Default keeps existing portable test/runtime implementations source-compatible.
     */
    fun onConfigRestored(configText: String) {}
}

enum class AwgConfigApplyStatus {
    APPROVAL_REQUIRED,
    TUNNEL_NOT_UP,
    PREVIOUS_CONFIG_UNAVAILABLE,
    CANDIDATE_REJECTED,
    APPLIED,
    CANDIDATE_FAILED_ROLLED_BACK,
    ROLLBACK_FAILED,
}

data class AwgConfigApplyResult(
    val status: AwgConfigApplyStatus,
    /** Stable machine-readable reason; never contains config material. */
    val reason: String? = null,
)

/**
 * Applies an already reviewed planner candidate as a transaction.
 *
 * The active profile is not changed until the candidate tunnel has completed a
 * handshake and a tunnel-bound probe. Any candidate failure triggers a restart
 * with the previous encrypted profile and a second handshake/probe verification.
 */
class AwgConfigApplyCoordinator(
    private val runtime: AwgConfigRuntime,
    private val handshakeTimeoutMs: Long = 15_000L,
) {
    init {
        require(handshakeTimeoutMs in 1_000L..120_000L)
    }

    @Synchronized
    fun apply(
        candidateConfig: String,
        userApproved: Boolean,
        probeTarget: AwgProbeTarget? = null,
    ): AwgConfigApplyResult {
        if (!userApproved) return AwgConfigApplyResult(AwgConfigApplyStatus.APPROVAL_REQUIRED)
        if (!runtime.isTunnelUp()) return AwgConfigApplyResult(AwgConfigApplyStatus.TUNNEL_NOT_UP)

        val previous = runtime.activeConfig()
            ?.takeIf { it.isNotBlank() && it.length <= WhitelistAwgConfigPlanner.MAX_CONFIG_CHARS }
            ?: return AwgConfigApplyResult(AwgConfigApplyStatus.PREVIOUS_CONFIG_UNAVAILABLE)

        if (candidateConfig.isBlank() ||
            candidateConfig.length > WhitelistAwgConfigPlanner.MAX_CONFIG_CHARS ||
            candidateConfig == previous
        ) {
            return AwgConfigApplyResult(AwgConfigApplyStatus.CANDIDATE_REJECTED, "AWG_CANDIDATE_INVALID_OR_UNCHANGED")
        }
        if (probeTarget != null) {
            if (probeTarget.port !in 1..65535 ||
                !probeTarget.tlsServerName.matches(Regex("(?i)^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$"))
            ) return AwgConfigApplyResult(AwgConfigApplyStatus.CANDIDATE_REJECTED, "AWG_PROBE_TLS_NAME_INVALID")
            val candidateCoverage = WhitelistAwgConfigPlanner.isProbeTargetCovered(candidateConfig, probeTarget.address)
            if (candidateCoverage.getOrNull() != true) {
                return AwgConfigApplyResult(AwgConfigApplyStatus.CANDIDATE_REJECTED, "AWG_PROBE_TARGET_NOT_COVERED_BY_CANDIDATE")
            }
            val previousCoverage = WhitelistAwgConfigPlanner.isProbeTargetCovered(previous, probeTarget.address)
            if (previousCoverage.getOrNull() != true) {
                return AwgConfigApplyResult(AwgConfigApplyStatus.CANDIDATE_REJECTED, "AWG_PROBE_TARGET_NOT_COVERED_BY_PREVIOUS")
            }
        }

        fun probe(): Boolean = if (probeTarget == null) runtime.probeThroughTunnel()
            else runtime.probeThroughTunnel(probeTarget)

        return try {
            runtime.replaceConfig(candidateConfig)
            check(runtime.isTunnelUp()) { "AWG_CANDIDATE_TUNNEL_DOWN" }
            check(runtime.awaitHandshake(handshakeTimeoutMs)) { "AWG_CANDIDATE_HANDSHAKE_FAILED" }
            check(probe()) { "AWG_CANDIDATE_PROBE_FAILED" }
            runtime.persistActiveConfig(candidateConfig)
            AwgConfigApplyResult(AwgConfigApplyStatus.APPLIED)
        } catch (candidateError: Exception) {
            val reason = candidateError.message
                ?.takeIf { it.matches(Regex("[A-Z0-9_]{1,80}")) }
                ?: "AWG_CANDIDATE_APPLY_FAILED"
            val restored = runCatching {
                runtime.replaceConfig(previous)
                runtime.isTunnelUp() &&
                    runtime.awaitHandshake(handshakeTimeoutMs) &&
                    probe()
            }.getOrDefault(false)
            if (!restored) {
                AwgConfigApplyResult(AwgConfigApplyStatus.ROLLBACK_FAILED, reason)
            } else {
                val dependentsRestored = runCatching {
                    runtime.onConfigRestored(previous)
                }.isSuccess
                if (dependentsRestored) {
                    AwgConfigApplyResult(AwgConfigApplyStatus.CANDIDATE_FAILED_ROLLED_BACK, reason)
                } else {
                    AwgConfigApplyResult(
                        AwgConfigApplyStatus.ROLLBACK_FAILED,
                        "AWG_DEPENDENT_ROUTE_RESTORE_FAILED",
                    )
                }
            }
        }
    }
}
