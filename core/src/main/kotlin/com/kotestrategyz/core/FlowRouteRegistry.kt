package com.kotestrategyz.core

/**
 * Keeps a service decision stable for the lifetime of a network flow.
 *
 * The VPN data plane supplies a stable flow key (for example protocol +
 * source/destination addresses and ports) and an optional hostname obtained
 * from DNS or TLS SNI. Unknown flows remain unclassified and must use the
 * engine's safe default route.
 */
class FlowRouteRegistry(
    private val classifier: ServiceDomainClassifier = ServiceDomainClassifier(),
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val service: ServiceId?, val expiresAt: Long)
    private val routes = LinkedHashMap<String, Entry>()

    init {
        require(ttlMillis > 0) { "Flow TTL must be positive" }
    }

    @Synchronized
    fun bind(flowKey: String, hostname: String?): ServiceId? {
        require(flowKey.isNotBlank()) { "Flow key must not be blank" }
        val now = clock()
        purgeExpired(now)
        val existing = routes[flowKey]
        if (existing != null) {
            // Keep a known service decision stable, but allow an initially
            // incomplete/unknown flow to become classified when later packets
            // reveal SNI or a DNS-derived hostname.
            if (existing.service != null) return existing.service
            val observed = classifier.classify(hostname)
            if (observed != null) {
                routes[flowKey] = Entry(observed, now + ttlMillis)
                return observed
            }
            return null
        }

        val service = classifier.classify(hostname)
        routes[flowKey] = Entry(service, now + ttlMillis)
        return service
    }

    @Synchronized
    fun lookup(flowKey: String): ServiceId? {
        val now = clock()
        purgeExpired(now)
        return routes[flowKey]?.service
    }

    @Synchronized
    fun remove(flowKey: String) {
        routes.remove(flowKey)
    }

    @Synchronized
    fun clear() {
        routes.clear()
    }

    @Synchronized
    fun size(): Int {
        purgeExpired(clock())
        return routes.size
    }

    private fun purgeExpired(now: Long) {
        val iterator = routes.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAt <= now) iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_TTL_MILLIS = 120_000L
    }
}
