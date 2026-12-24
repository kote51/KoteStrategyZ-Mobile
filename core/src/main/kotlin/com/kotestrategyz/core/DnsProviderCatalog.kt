package com.kotestrategyz.core

/**
 * Android-facing metadata for the deliberately small release DoH pool.
 * Cloudflare is primary and Google Public DNS is the only automatic backup;
 * the AWG Go runtime mirrors these exact endpoint definitions.
 */
data class DnsProvider(
    val id: String,
    val displayName: String,
    val dohUrl: String,
    val bootstrapAddresses: List<String>,
    val profile: String = "standard",
    val requiresUserConfiguration: Boolean = false,
)

object DnsProviderCatalog {
    val providers: List<DnsProvider> = listOf(
        DnsProvider(
            id = "cloudflare",
            displayName = "Cloudflare",
            dohUrl = "https://cloudflare-dns.com/dns-query",
            bootstrapAddresses = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001"),
        ),
        DnsProvider(
            id = "google",
            displayName = "Google Public DNS",
            dohUrl = "https://dns.google/dns-query",
            bootstrapAddresses = listOf("8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"),
        ),
    )


    private val byId = providers.associateBy { it.id }

    fun get(id: String): DnsProvider? = byId[id]
}
