package com.kotestrategyz.core

/**
 * Short-lived DNS observation cache. A caller records addresses learned from
 * a DNS answer; later IP-only flows can reuse the hostname/service decision.
 *
 * Entries are scoped to a network generation and bounded to avoid stale
 * attribution after network changes or unbounded growth on long sessions.
 * This class does not read packets or perform DNS interception itself.
 */
class DnsAddressRegistry(
    private val classifier: ServiceDomainClassifier = ServiceDomainClassifier(),
    private val maxTtlSeconds: Long = 86_400L,
    private val maxEntries: Int = 4096,
) {
    data class Entry(
        val hostname: String,
        val service: ServiceId?,
        val expiresAtMillis: Long,
        val networkGeneration: Long,
    )

    private val entries = LinkedHashMap<String, Entry>()

    init {
        require(maxTtlSeconds > 0) { "maxTtlSeconds must be positive" }
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    @Synchronized
    fun remember(
        address: String,
        hostname: String,
        ttlSeconds: Long,
        nowMillis: Long,
        networkGeneration: Long = 0,
    ): Entry? {
        if (networkGeneration < 0) return null
        val key = normalizeAddress(address) ?: return null
        val host = normalizeHostname(hostname) ?: return null
        if (ttlSeconds <= 0) return null
        val ttl = ttlSeconds.coerceAtMost(maxTtlSeconds)
        val ttlMillis = if (ttl > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else ttl * 1000L
        val expiry = if (nowMillis > Long.MAX_VALUE - ttlMillis) {
            Long.MAX_VALUE
        } else {
            nowMillis + ttlMillis
        }
        val entry = Entry(host, classifier.classify(host), expiry, networkGeneration)
        entries[key] = entry
        while (entries.size > maxEntries) {
            val oldest = entries.entries.iterator()
            if (oldest.hasNext()) {
                oldest.next()
                oldest.remove()
            } else break
        }
        return entry
    }

    @Synchronized
    fun resolve(address: String, nowMillis: Long, networkGeneration: Long = 0): Entry? {
        if (networkGeneration < 0) return null
        val key = normalizeAddress(address) ?: return null
        val entry = entries[key] ?: return null
        if (nowMillis >= entry.expiresAtMillis || entry.networkGeneration != networkGeneration) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun remove(address: String): Boolean {
        val key = normalizeAddress(address) ?: return false
        return entries.remove(key) != null
    }

    @Synchronized
    fun purgeExpired(nowMillis: Long): Int {
        val expired = entries.filterValues { nowMillis >= it.expiresAtMillis }.keys
        expired.forEach(entries::remove)
        return expired.size
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun size(): Int = entries.size

    private fun normalizeHostname(value: String): String? {
        val host = value.trim().trimEnd('.').lowercase()
        if (host.isEmpty() || host.length > 253 || host.any { it.isWhitespace() }) return null
        if (host.split('.').any { label ->
                label.isEmpty() || label.length > 63 ||
                    label.first() == '-' || label.last() == '-' ||
                    label.any { !(it in 'a'..'z' || it in '0'..'9' || it == '-') }
            }) return null
        return host
    }

    private fun normalizeAddress(value: String): String? {
        val address = value.trim().lowercase()
        if (address.isEmpty() || address.length > 45 || address.any { it.isWhitespace() }) return null
        if (address.any { !(it in '0'..'9' || it in 'a'..'f' || it == '.' || it == ':') }) return null
        if (address.count { it == '.' } !in setOf(0, 3)) return null
        if (address.contains('.') && address.split('.').any { it.isEmpty() || it.toIntOrNull() !in 0..255 }) return null
        if (address.contains(':') && address.count { it == ':' } < 2) return null
        return address
    }
}
