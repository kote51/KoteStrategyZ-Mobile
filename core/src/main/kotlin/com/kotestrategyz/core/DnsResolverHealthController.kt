package com.kotestrategyz.core

enum class ResolverHealthStatus { UNKNOWN, HEALTHY, UNHEALTHY }

data class ResolverHealthState(
    val providerId: String,
    val status: ResolverHealthStatus = ResolverHealthStatus.UNKNOWN,
    val consecutiveSuccesses: Int = 0,
    val consecutiveFailures: Int = 0,
    val latencyEwmaMillis: Long? = null,
    val lastProbeAtMillis: Long? = null,
    val retryAfterMillis: Long = 0,
    val lastFailureReason: String? = null,
)

data class ResolverSelection(
    val provider: DnsProvider,
    val reason: String,
    val health: ResolverHealthState,
)

/**
 * Portable DNS health/failover policy. It performs no network I/O.
 *
 * The Android transport must run probes over the selected AWG-bound Network,
 * then report the observed result here. Unknown providers are probe candidates;
 * unhealthy providers are retried only after their bounded cooldown.
 */
class DnsResolverHealthController(
    providers: List<DnsProvider> = DnsProviderCatalog.providers,
    private val failuresBeforeUnhealthy: Int = 2,
    private val successesBeforeRecovery: Int = 2,
    private val baseBackoffMillis: Long = 1_000L,
    private val maxBackoffMillis: Long = 300_000L,
) {
    private val lock = Any()
    private val catalog = providers.associateBy { it.id }
    private val states = LinkedHashMap<String, ResolverHealthState>()
    private var activeProviderId: String? = null

    init {
        require(catalog.isNotEmpty()) { "DNS_PROVIDER_CATALOG_EMPTY" }
        require(failuresBeforeUnhealthy > 0 && successesBeforeRecovery > 0)
        require(baseBackoffMillis > 0 && maxBackoffMillis >= baseBackoffMillis)
        catalog.keys.forEach { states[it] = ResolverHealthState(it) }
    }

    fun recordProbe(
        providerId: String,
        success: Boolean,
        latencyMillis: Long?,
        nowMillis: Long,
        failureReason: String? = null,
    ): ResolverHealthState = synchronized(lock) {
        require(nowMillis >= 0)
        require(latencyMillis == null || latencyMillis >= 0)
        val previous = states[providerId] ?: error("DNS_PROVIDER_UNKNOWN")
        if (success) {
            val successes = (previous.consecutiveSuccesses + 1).coerceAtMost(30)
            val recovered = previous.status != ResolverHealthStatus.UNHEALTHY ||
                successes >= successesBeforeRecovery
            val nextStatus = if (recovered) ResolverHealthStatus.HEALTHY else ResolverHealthStatus.UNHEALTHY
            val ewma = latencyMillis?.let { sample ->
                previous.latencyEwmaMillis?.let { (it * 7L + sample) / 8L } ?: sample
            } ?: previous.latencyEwmaMillis
            val next = previous.copy(
                status = nextStatus,
                consecutiveSuccesses = successes,
                consecutiveFailures = 0,
                latencyEwmaMillis = ewma,
                lastProbeAtMillis = nowMillis,
                retryAfterMillis = if (recovered) 0 else previous.retryAfterMillis,
                lastFailureReason = if (recovered) null else previous.lastFailureReason,
            )
            states[providerId] = next
            if (nextStatus == ResolverHealthStatus.HEALTHY) {
                val activeStatus = activeProviderId?.let(states::get)?.status
                if (activeProviderId == null || activeProviderId == providerId || activeStatus != ResolverHealthStatus.HEALTHY) {
                    activeProviderId = providerId
                }
            }
            next
        } else {
            val failures = (previous.consecutiveFailures + 1).coerceAtMost(30)
            val unhealthy = previous.status == ResolverHealthStatus.UNHEALTHY ||
                failures >= failuresBeforeUnhealthy
            val retryAt = if (unhealthy) {
                val shift = (failures - failuresBeforeUnhealthy).coerceIn(0, 20)
                val multiplier = 1L shl shift
                val delay = if (baseBackoffMillis > maxBackoffMillis / multiplier) {
                    maxBackoffMillis
                } else {
                    (baseBackoffMillis * multiplier).coerceAtMost(maxBackoffMillis)
                }
                if (nowMillis > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowMillis + delay
            } else previous.retryAfterMillis
            val next = previous.copy(
                status = if (unhealthy) ResolverHealthStatus.UNHEALTHY else previous.status,
                consecutiveSuccesses = 0,
                consecutiveFailures = failures,
                lastProbeAtMillis = nowMillis,
                retryAfterMillis = retryAt,
                lastFailureReason = failureReason?.filter { it.isLetterOrDigit() || it == '_' }?.uppercase()?.take(64)
                    ?.ifBlank { "PROBE_FAILED" } ?: "PROBE_FAILED",
            )
            states[providerId] = next
            if (unhealthy && activeProviderId == providerId) activeProviderId = null
            next
        }
    }

    /**
     * Returns the active healthy resolver, a healthy/unknown candidate, or an
     * unhealthy resolver whose retry cooldown has expired. A manual pin never
     * silently falls through to another provider.
     */
    fun select(nowMillis: Long, pinnedProviderId: String? = null): ResolverSelection? = synchronized(lock) {
        require(nowMillis >= 0)
        if (pinnedProviderId != null) {
            val provider = catalog[pinnedProviderId] ?: error("DNS_PROVIDER_UNKNOWN")
            val state = states.getValue(pinnedProviderId)
            if (state.status == ResolverHealthStatus.UNHEALTHY && nowMillis < state.retryAfterMillis) {
                return@synchronized null
            }
            return@synchronized ResolverSelection(
                provider,
                if (state.status == ResolverHealthStatus.UNHEALTHY) "MANUAL_RETRY_PROBE" else "MANUAL_PIN",
                state,
            )
        }

        val active = activeProviderId?.let(catalog::get)
        val activeState = active?.let { states[it.id] }
        if (active != null && activeState?.status == ResolverHealthStatus.HEALTHY) {
            return@synchronized ResolverSelection(active, "ACTIVE_HEALTHY", activeState)
        }

        val eligible = catalog.values.map { it to states.getValue(it.id) }
            .filter { (_, state) ->
                state.status != ResolverHealthStatus.UNHEALTHY || nowMillis >= state.retryAfterMillis
            }
        val selected = eligible.minWithOrNull(
            compareBy<Pair<DnsProvider, ResolverHealthState>> {
                when (it.second.status) {
                    ResolverHealthStatus.HEALTHY -> 0
                    ResolverHealthStatus.UNKNOWN -> 1
                    ResolverHealthStatus.UNHEALTHY -> 2
                }
            }.thenBy { it.second.latencyEwmaMillis ?: Long.MAX_VALUE }
                .thenBy { it.second.retryAfterMillis }
        ) ?: return@synchronized null

        val reason = when (selected.second.status) {
            ResolverHealthStatus.HEALTHY -> "HEALTHY_FAILOVER"
            ResolverHealthStatus.UNKNOWN -> "INITIAL_PROBE"
            ResolverHealthStatus.UNHEALTHY -> "COOLDOWN_EXPIRED_RETRY"
        }
        activeProviderId = selected.first.id
        ResolverSelection(selected.first, reason, selected.second)
    }

    fun snapshot(): List<ResolverHealthState> = synchronized(lock) { states.values.toList() }

    fun activeProviderId(): String? = synchronized(lock) { activeProviderId }

    fun resetNetworkState() = synchronized(lock) {
        states.keys.forEach { states[it] = ResolverHealthState(it) }
        activeProviderId = null
    }
}
