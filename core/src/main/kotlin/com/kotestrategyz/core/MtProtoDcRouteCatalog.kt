package com.kotestrategyz.core

data class MtProtoDcRoute(
    val dcId: Int,
    val websocketHosts: List<String>,
    val fallbackIpv4: String,
    val websocketPath: String = "/apiws",
    val port: Int = 443,
    val websocketIpv4Candidates: List<String> = emptyList(),
)

/** Endpoint map aligned with the DC routing used by Flowseal/tg-ws-proxy. */
object MtProtoDcRouteCatalog {
    private data class DcData(val websocketDc: Int, val fallbackIpv4: String)

    private val dcData = mapOf(
        1 to DcData(1, "149.154.175.50"),
        2 to DcData(2, "149.154.167.51"),
        3 to DcData(3, "149.154.175.100"),
        4 to DcData(4, "149.154.167.91"),
        5 to DcData(5, "149.154.171.5"),
        203 to DcData(2, "91.105.192.100"),
    )

    fun route(dcId: Int, isMedia: Boolean): MtProtoDcRoute? {
        val data = dcData[dcId] ?: return null
        val primary = "kws${data.websocketDc}.web.telegram.org"
        // Keep the DC-specific frontend first, then try its -1 sibling.
        // Every endpoint still has to pass Obfuscated2 and nonce-matched resPQ
        // before it can be selected; TLS/HTTP reachability is never sufficient.
        val sibling = "kws${data.websocketDc}-1.web.telegram.org"
        val hosts = if (isMedia) listOf(sibling, primary) else listOf(primary, sibling)
        return MtProtoDcRoute(
            dcId = dcId,
            websocketHosts = hosts,
            fallbackIpv4 = data.fallbackIpv4,
            // Probe these DC2 IPs with the kws2 hostname retained for TLS SNI and HTTP Host.
            websocketIpv4Candidates = if (data.websocketDc == 2) listOf(
                "149.154.174.100", "149.154.170.100", "149.154.167.99",
            ) else emptyList(),
        )
    }
}
