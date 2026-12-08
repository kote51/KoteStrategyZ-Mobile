package com.kotestrategyz.core

import java.net.InetAddress
import java.util.LinkedHashMap

/**
 * Bounded DNS-observation cache used by the future SOCKS/TUN destination router.
 *
 * A destination IP is classified only when every live hostname mapping agrees
 * on one service. Shared CDN addresses that map to multiple services remain
 * ambiguous and therefore use the router's safe default path.
 */
class ServiceDestinationRegistry(
    private val classifier: ServiceHostClassifier = ServiceHostClassifier(),
    private val maxAddresses: Int = 4096,
    private val maxTtlSeconds: Long = 86_400,
) {
    private data class HostMapping(
        val service: ServiceId,
        val expiresAtEpochMs: Long,
    )

    private val byAddress = object : LinkedHashMap<String, MutableMap<String, HostMapping>>(16, 0.75f, true) {}

    init {
        require(maxAddresses > 0)
        require(maxTtlSeconds > 0)
    }

    @Synchronized
    fun observe(
        host: String,
        addresses: Collection<String>,
        ttlSeconds: Long,
        nowEpochMs: Long,
    ): Int {
        val service = classifier.classify(host) ?: return 0
        val normalizedHost = normalizeHost(host) ?: return 0
        val ttl = ttlSeconds.coerceIn(1, maxTtlSeconds)
        val expiry = nowEpochMs + ttl * 1000L
        var accepted = 0

        addresses.forEach { raw ->
            val address = normalizeAddress(raw) ?: return@forEach
            val mappings = byAddress.getOrPut(address) { LinkedHashMap() }
            mappings.entries.removeAll { it.value.expiresAtEpochMs <= nowEpochMs }
            mappings[normalizedHost] = HostMapping(service, expiry)
            accepted++
        }
        trimToLimit()
        return accepted
    }

    @Synchronized
    fun classifyAddress(address: String, nowEpochMs: Long): ServiceId? {
        val normalizedAddress = normalizeAddress(address) ?: return null
        val mappings = byAddress[normalizedAddress] ?: return null
        mappings.entries.removeAll { it.value.expiresAtEpochMs <= nowEpochMs }
        if (mappings.isEmpty()) {
            byAddress.remove(normalizedAddress)
            return null
        }
        val services = mappings.values.map { it.service }.distinct()
        return services.singleOrNull()
    }

    @Synchronized
    fun purgeExpired(nowEpochMs: Long): Int {
        var removed = 0
        val iterator = byAddress.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val before = entry.value.size
            entry.value.entries.removeAll { it.value.expiresAtEpochMs <= nowEpochMs }
            removed += before - entry.value.size
            if (entry.value.isEmpty()) iterator.remove()
        }
        return removed
    }

    @Synchronized
    fun size(): Int = byAddress.size

    @Synchronized
    fun clear() = byAddress.clear()

    private fun trimToLimit() {
        while (byAddress.size > maxAddresses) {
            val oldest = byAddress.entries.iterator()
            if (!oldest.hasNext()) break
            oldest.next()
            oldest.remove()
        }
    }

    private fun normalizeHost(host: String): String? =
        host.trim().trimEnd('.').lowercase().takeIf { it.isNotBlank() }

    private fun normalizeAddress(value: String): String? {
        val candidate = value.trim().removePrefix("[").removeSuffix("]")
        if (candidate.isBlank() || candidate.any { it.isWhitespace() }) return null
        return runCatching {
            when {
                candidate.contains(':') -> {
                    val parsed = InetAddress.getByName(candidate)
                    if (parsed !is java.net.Inet6Address) return null
                    parsed.hostAddress.substringBefore('%').lowercase()
                }
                candidate.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) -> {
                    val octets = candidate.split('.').map { it.toIntOrNull() ?: return null }
                    if (octets.any { it !in 0..255 }) return null
                    octets.joinToString(".")
                }
                else -> null
            }
        }.getOrNull()
    }
}
