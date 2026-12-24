package com.kotestrategyz.core

import java.net.InetAddress
import java.util.Locale
import com.google.re2j.Pattern as SafePattern

enum class GeoSiteMatchType { FULL, DOMAIN, KEYWORD, REGEX }

data class GeoIpRecord(
    val countryCode: String,
    val cidr: String,
    val sourceId: String,
    val priority: Int = 0,
)

data class GeoSiteRecord(
    val tag: String,
    val domain: String,
    val matchType: GeoSiteMatchType,
    val sourceId: String,
    /** Optional ISO-3166-1 alpha-2 country hint carried by a country-specific GeoSite list. */
    val countryCode: String? = null,
    val priority: Int = 0,
    /** V2Fly GeoSite rule attributes, preserved by the binary decoder. */
    val attributes: Map<String, String> = emptyMap(),
)

data class GeoCatalogSnapshot(
    val revision: String,
    val contentSha256: String,
    val geoIpRecords: List<GeoIpRecord>,
    val geoSiteRecords: List<GeoSiteRecord>,
)

data class GeoClassification(
    val countryCode: String?,
    val geoSiteTags: Set<String>,
    val matchedGeoIpCidr: String?,
    val matchedDomains: List<String>,
    val isKnown: Boolean,
)

/**
 * Portable GeoIP/GeoSite matching engine.
 *
 * The engine consumes already decoded, provenance-bearing records. It performs no
 * network access and never resolves a hostname. GeoIP uses longest-prefix matching;
 * GeoSite supports full, suffix-domain and keyword rules with label-boundary safety
 * for suffixes. Unknown destinations stay unknown.
 *
 * Binary v2fly/MaxMind dataset decoding and live TUN route application are separate
 * adapters and must not be inferred from this matcher.
 */
class GeoCountryClassifier(snapshot: GeoCatalogSnapshot) {
    private data class ParsedCidr(
        val countryCode: String,
        val canonical: String,
        val bytes: ByteArray,
        val prefix: Int,
        val sourceId: String,
        val priority: Int,
    )

    private data class ParsedDomain(
        val tag: String,
        val domain: String,
        val matchType: GeoSiteMatchType,
        val sourceId: String,
        val countryCode: String?,
        val priority: Int,
        val regex: SafePattern?,
    )

    private val ipRecords: List<ParsedCidr>
    private val siteRecords: List<ParsedDomain>

    init {
        require(snapshot.revision.isNotBlank() && snapshot.revision.length <= 128) {
            "GEO_REVISION_INVALID"
        }
        require(snapshot.contentSha256.matches(Regex("^[a-fA-F0-9]{64}$"))) {
            "GEO_DIGEST_INVALID"
        }
        require(snapshot.geoIpRecords.size + snapshot.geoSiteRecords.size <= MAX_RECORDS) {
            "GEO_RECORD_LIMIT"
        }

        ipRecords = snapshot.geoIpRecords.map { record ->
            val country = normalizeCountry(record.countryCode) ?: error("GEO_COUNTRY_INVALID")
            val cidr = WhitelistNormalizer.normalizeCidr(record.cidr) ?: error("GEO_CIDR_INVALID")
            val slash = cidr.lastIndexOf('/')
            val address = cidr.substring(0, slash)
            ParsedCidr(
                country, cidr, parseIpLiteral(address) ?: error("GEO_IP_INVALID"),
                cidr.substring(slash + 1).toInt(), record.sourceId, record.priority,
            )
        }.sortedWith(compareByDescending<ParsedCidr> { it.prefix }.thenByDescending { it.priority })

        siteRecords = snapshot.geoSiteRecords.map { record ->
            require(record.tag.matches(TAG_PATTERN)) { "GEO_TAG_INVALID" }
            require(record.sourceId.isNotBlank() && record.sourceId.length <= 64) { "GEO_SOURCE_INVALID" }
            val domain = when (record.matchType) {
                GeoSiteMatchType.FULL, GeoSiteMatchType.DOMAIN ->
                    WhitelistNormalizer.normalizeDomain(record.domain) ?: error("GEO_DOMAIN_INVALID")
                GeoSiteMatchType.KEYWORD -> record.domain.trim().lowercase(Locale.ROOT).takeIf {
                    it.isNotEmpty() && it.length <= 253 && it.none { char ->
                        char.isWhitespace() || char.isISOControl()
                    }
                } ?: error("GEO_KEYWORD_INVALID")
                GeoSiteMatchType.REGEX -> record.domain.takeIf {
                    it.isNotBlank() && it.length <= 1024 && it.none { char -> char.isISOControl() }
                } ?: error("GEO_REGEX_INVALID")
            }
            val country = record.countryCode?.let { normalizeCountry(it) ?: error("GEO_COUNTRY_INVALID") }
            val compiled = if (record.matchType == GeoSiteMatchType.REGEX) {
                runCatching { SafePattern.compile(domain) }.getOrElse { error("GEO_REGEX_INVALID") }
            } else null
            ParsedDomain(record.tag.lowercase(Locale.ROOT), domain, record.matchType, record.sourceId, country, record.priority, compiled)
        }.sortedWith(
            compareByDescending<ParsedDomain> { it.domain.length }
                .thenByDescending { it.priority }
                .thenBy { it.tag },
        )
    }

    fun classify(hostname: String?, ipAddress: String?): GeoClassification {
        val host = hostname?.let(WhitelistNormalizer::normalizeDomain)
        val ip = ipAddress?.let(::parseIpLiteral)

        val matchingSites = if (host == null) emptyList() else siteRecords.filter { record ->
            when (record.matchType) {
                GeoSiteMatchType.FULL -> host == record.domain
                GeoSiteMatchType.DOMAIN -> host == record.domain || host.endsWith(".${record.domain}")
                GeoSiteMatchType.KEYWORD -> host.contains(record.domain)
                GeoSiteMatchType.REGEX -> record.regex!!.matcher(host).find()
            }
        }

        val ipMatch = ip?.let { address ->
            ipRecords.firstOrNull { record ->
                record.bytes.size == address.size && prefixMatches(address, record.bytes, record.prefix)
            }
        }
        val country = ipMatch?.countryCode
            ?: matchingSites.firstNotNullOfOrNull { it.countryCode }

        return GeoClassification(
            countryCode = country,
            geoSiteTags = matchingSites.mapTo(linkedSetOf()) { it.tag },
            matchedGeoIpCidr = ipMatch?.canonical,
            matchedDomains = matchingSites.map { it.domain }.distinct(),
            isKnown = ipMatch != null || matchingSites.isNotEmpty(),
        )
    }

    private fun prefixMatches(address: ByteArray, network: ByteArray, prefix: Int): Boolean {
        var remaining = prefix
        for (index in address.indices) {
            if (remaining <= 0) return true
            val bits = remaining.coerceAtMost(8)
            val mask = (0xff shl (8 - bits)) and 0xff
            if ((address[index].toInt() and mask) != (network[index].toInt() and mask)) return false
            remaining -= bits
        }
        return true
    }

    private fun parseIpLiteral(value: String): ByteArray? {
        val candidate = value.trim().substringBefore('%')
        if (candidate.isEmpty()) return null
        val looksIpv4 = candidate.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
        val looksIpv6 = candidate.contains(':')
        if (!looksIpv4 && !looksIpv6) return null
        return runCatching { InetAddress.getByName(candidate).address }.getOrNull()
    }

    private fun normalizeCountry(value: String): String? =
        value.trim().uppercase(Locale.ROOT).takeIf { COUNTRY_PATTERN.matches(it) }

    companion object {
        const val MAX_RECORDS = 500_000
        private val COUNTRY_PATTERN = Regex("^[A-Z]{2}$")
        private val TAG_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    }
}
