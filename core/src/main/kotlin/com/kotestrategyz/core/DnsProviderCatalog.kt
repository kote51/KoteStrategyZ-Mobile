package com.kotestrategyz.core

/**
 * Verified public DNS-over-HTTPS endpoints. Bootstrap IPs are explicit so a
 * future resolver transport can connect without first resolving its own host.
 * This catalog is metadata only; it does not claim that DoH is routed through
 * AmneziaWG until the Android network-bound transport is wired and verified.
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
        DnsProvider(
            id = "quad9",
            displayName = "Quad9",
            dohUrl = "https://dns.quad9.net/dns-query",
            bootstrapAddresses = listOf("9.9.9.9", "149.112.112.112", "2620:fe::fe", "2620:fe::9"),
        ),
        DnsProvider(
            id = "adguard",
            displayName = "AdGuard DNS",
            dohUrl = "https://dns.adguard-dns.com/dns-query",
            bootstrapAddresses = listOf("94.140.14.14", "94.140.15.15", "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff"),
        ),
        DnsProvider(
            id = "mullvad",
            displayName = "Mullvad DNS",
            dohUrl = "https://dns.mullvad.net/dns-query",
            bootstrapAddresses = listOf("194.242.2.2", "2a07:e340::2"),
        ),
    )

    /** Providers requiring profile IDs or special policy are intentionally not guessed. */
    val pendingProviderIds: Set<String> = setOf(
        "comss-one", "zapret-dns", "control-d", "nextdns", "dns4eu",
    )

    private val byId = providers.associateBy { it.id }

    fun get(id: String): DnsProvider? = byId[id]
}
