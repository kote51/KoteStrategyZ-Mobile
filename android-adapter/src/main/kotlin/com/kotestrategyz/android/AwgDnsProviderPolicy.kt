package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.DnsProviderCatalog

/**
 * Selects classic DNS server IPs from the shared provider catalog and applies
 * them to the runtime AWG Interface section. This is not a DoH transport.
 */
object AwgDnsProviderPolicy {
    private const val PREFS = "ksz_awg_dns_provider_v1"
    private const val PROVIDER_ID = "provider_id"

    fun selectedProviderId(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PROVIDER_ID, null)
            ?.takeIf { DnsProviderCatalog.get(it) != null }

    fun select(context: Context, providerId: String) {
        require(DnsProviderCatalog.get(providerId) != null) { "DNS_PROVIDER_UNKNOWN" }
        check(
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PROVIDER_ID, providerId).commit()
        ) { "DNS_PROVIDER_SAVE_FAILED" }
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(PROVIDER_ID).commit()
    }

    fun apply(configText: String, providerId: String?): String {
        if (providerId == null) return configText
        val provider = DnsProviderCatalog.get(providerId) ?: error("DNS_PROVIDER_UNKNOWN")
        val servers = provider.dnsServerAddresses.distinct()
        require(servers.isNotEmpty()) { "DNS_PROVIDER_HAS_NO_CLASSIC_DNS_ENDPOINTS" }
        return com.kotestrategyz.core.AwgInterfaceConfigEditor.replaceDnsServers(configText, servers)
    }
}
