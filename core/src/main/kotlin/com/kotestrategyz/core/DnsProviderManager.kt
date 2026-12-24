package com.kotestrategyz.core

enum class DnsSelectionMode { AUTO, MANUAL }

data class DnsProviderHealth(
    val providerId: String,
    val consecutiveFailures: Int = 0,
    val latencyEwmaMillis: Long? = null,
    val lastSuccessAtMillis: Long? = null,
    val retryAfterMillis: Long = 0,
)

data class DnsSelection(
    val provider: DnsProvider,
    val reason: String,
    val health: DnsProviderHealth,
)

/**
 * Thread-safe Android-side resolver selection policy. Network I/O remains in
 * the AWG Go runtime, which currently performs automatic health-based failover.
 * This class does not yet transmit manual pinning into the native runtime.
 */
class DnsProviderManager(
    providers: List<DnsProvider> = DnsProviderCatalog.providers,
    private val baseBackoffMillis: Long = 1_000L,
    private val maxBackoffMillis: Long = 300_000L,
) {
    private val lock = Any()
    private val catalog = providers.associateBy { it.id }
    private val health = LinkedHashMap<String, DnsProviderHealth>()
    private var mode = DnsSelectionMode.AUTO
    private var pinnedProviderId: String? = null
    private var activeProviderId: String? = null

    init {
        require(catalog.isNotEmpty()) { "DNS_PROVIDER_CATALOG_EMPTY" }
        require(baseBackoffMillis > 0 && maxBackoffMillis >= baseBackoffMillis)
        catalog.keys.forEach { health[it] = DnsProviderHealth(it) }
    }

    fun configure(selectionMode: DnsSelectionMode, providerId: String? = null) = synchronized(lock) {
        if (selectionMode == DnsSelectionMode.MANUAL) {
            require(providerId != null && catalog.containsKey(providerId)) { "DNS_PROVIDER_UNKNOWN" }
        }
        mode = selectionMode
        pinnedProviderId = if (selectionMode == DnsSelectionMode.MANUAL) providerId else null
        activeProviderId = null
    }

    fun select(nowMillis: Long): DnsSelection? = synchronized(lock) {
        require(nowMillis >= 0)
        if (mode == DnsSelectionMode.AUTO) {
            val active = activeProviderId?.let(catalog::get)
            val activeHealth = active?.let { health[it.id] }
            if (active != null && activeHealth != null && activeHealth.retryAfterMillis <= nowMillis) {
                return@synchronized DnsSelection(active, "ACTIVE_PROVIDER", activeHealth)
            }
        }
        val candidates = if (mode == DnsSelectionMode.MANUAL) {
            listOfNotNull(pinnedProviderId?.let(catalog::get))
        } else {
            catalog.values.toList()
        }
        val selected = candidates
            .mapNotNull { provider -> health[provider.id]?.let { provider to it } }
            .filter { (_, state) -> state.retryAfterMillis <= nowMillis }
            .sortedWith(
                compareBy<Pair<DnsProvider, DnsProviderHealth>> { it.second.consecutiveFailures }
                    .thenBy { it.second.latencyEwmaMillis ?: Long.MAX_VALUE }
            )
            .firstOrNull() ?: return@synchronized null

        val reason = when {
            mode == DnsSelectionMode.MANUAL -> "MANUAL_PIN"
            activeProviderId == selected.first.id -> "ACTIVE_PROVIDER"
            activeProviderId == null -> "INITIAL_SELECTION"
            else -> "HEALTH_BASED_FAILOVER"
        }
        activeProviderId = selected.first.id
        DnsSelection(selected.first, reason, selected.second)
    }

    fun reportSuccess(providerId: String, latencyMillis: Long, nowMillis: Long) = synchronized(lock) {
        require(latencyMillis >= 0 && nowMillis >= 0)
        val previous = health[providerId] ?: return@synchronized
        val ewma = previous.latencyEwmaMillis?.let { (it * 7L + latencyMillis) / 8L } ?: latencyMillis
        health[providerId] = DnsProviderHealth(
            providerId = providerId,
            consecutiveFailures = 0,
            latencyEwmaMillis = ewma,
            lastSuccessAtMillis = nowMillis,
            retryAfterMillis = 0,
        )
        activeProviderId = providerId
    }

    fun reportFailure(providerId: String, nowMillis: Long) = synchronized(lock) {
        require(nowMillis >= 0)
        val previous = health[providerId] ?: return@synchronized
        val failures = (previous.consecutiveFailures + 1).coerceAtMost(30)
        val shift = (failures - 1).coerceAtMost(20)
        val multiplier = 1L shl shift
        val backoff = if (baseBackoffMillis > maxBackoffMillis / multiplier) {
            maxBackoffMillis
        } else {
            (baseBackoffMillis * multiplier).coerceAtMost(maxBackoffMillis)
        }
        val retryAt = if (nowMillis > Long.MAX_VALUE - backoff) Long.MAX_VALUE else nowMillis + backoff
        health[providerId] = previous.copy(
            consecutiveFailures = failures,
            retryAfterMillis = retryAt,
        )
        if (activeProviderId == providerId) activeProviderId = null
    }

    fun snapshot(): List<DnsProviderHealth> = synchronized(lock) {
        health.values.toList()
    }

    fun activeProviderId(): String? = synchronized(lock) { activeProviderId }
}
