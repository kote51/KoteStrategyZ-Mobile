package com.kotestrategyz.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.security.PublicKey

/**
 * A verified catalog ready for durable storage and native serialization.
 * payloadBytes are retained exactly: the detached signature authenticates these bytes.
 */
data class VerifiedGeoCatalog(
    val revision: Long,
    val payloadBytes: ByteArray,
    val detachedSignature: ByteArray,
    val payloadSha256: String,
    val nativeEnvelope: ByteArray,
    val geoIpRecords: List<GeoIpRecord>,
    val geoSiteRecords: List<GeoSiteRecord>,
    val routePolicy: GeoCatalogRoutePolicy,
)

data class GeoCatalogRoutePolicy(
    val directCountries: Set<String>,
    val countryOverrides: Map<String, DestinationRoute>,
    val geoSiteOverrides: Map<String, DestinationRoute>,
    val serviceOverrides: Map<ServiceId, DestinationRoute>,
    val unknownRoute: DestinationRoute,
)

/** Store implementations must replace all persisted fields as one durable transaction. */
interface GeoCatalogSnapshotStore {
    fun load(): StoredGeoCatalog?
    fun writeAtomically(snapshot: StoredGeoCatalog)
}

data class StoredGeoCatalog(
    val revision: Long,
    val payloadBytes: ByteArray,
    val detachedSignature: ByteArray,
    val payloadSha256: String,
)

/**
 * Signature-first GeoIP/GeoSite update pipeline.
 *
 * The exact payload bytes are authenticated before JSON parsing. The repository then
 * validates the complete classifier and route policy, rejects revision rollback,
 * and asks the store to atomically replace the last-known-good snapshot.
 */
class GeoCatalogRepository(
    private val trustedPublisherKey: PublicKey?,
    private val store: GeoCatalogSnapshotStore,
) {
    /**
     * Return a fully re-decoded and signature-verified snapshot for a runtime consumer.
     * Byte arrays are copied so callers cannot mutate repository-owned state.
     */
    fun currentVerified(): VerifiedGeoCatalog? {
        val stored = try {
            store.load()
        } catch (_: Exception) {
            return null
        } ?: return null
        val verified = verifyStoredSnapshot(stored) ?: return null
        return verified.copy(
            payloadBytes = verified.payloadBytes.copyOf(),
            detachedSignature = verified.detachedSignature.copyOf(),
            nativeEnvelope = verified.nativeEnvelope.copyOf(),
            geoIpRecords = verified.geoIpRecords.toList(),
            geoSiteRecords = verified.geoSiteRecords.toList(),
        )
    }

    /** Return the persisted snapshot only when its signature and decoded metadata still verify. */
    fun current(): StoredGeoCatalog? {
        val stored = try {
            store.load()
        } catch (_: Exception) {
            return null
        } ?: return null
        return if (verifyStoredSnapshot(stored) != null) stored.copy(
            payloadBytes = stored.payloadBytes.copyOf(),
            detachedSignature = stored.detachedSignature.copyOf(),
        ) else null
    }

    fun install(payloadBytes: ByteArray, detachedSignature: ByteArray): GeoCatalogInstallResult {
        if (payloadBytes.isEmpty() || payloadBytes.size > GeoCatalogSignatureVerifier.MAX_PAYLOAD_BYTES) {
            return GeoCatalogInstallResult.Rejected("GEO_PAYLOAD_SIZE_INVALID")
        }
        if (!GeoCatalogSignatureVerifier.verify(payloadBytes, detachedSignature, trustedPublisherKey)) {
            return GeoCatalogInstallResult.Rejected("GEO_SIGNATURE_INVALID")
        }

        val candidate = try {
            decodeVerified(payloadBytes, detachedSignature)
        } catch (error: Exception) {
            return GeoCatalogInstallResult.Rejected(
                error.message?.takeIf { it.matches(Regex("^[A-Z0-9_]{1,80}$")) } ?: "GEO_CATALOG_INVALID",
            )
        }

        val previous = try {
            store.load()
        } catch (_: Exception) {
            return GeoCatalogInstallResult.Rejected("GEO_STORAGE_READ_FAILED")
        }
        val verifiedPrevious = previous?.let(::verifyStoredSnapshot)
        if (previous != null && verifiedPrevious == null) {
            return GeoCatalogInstallResult.Rejected("GEO_STORED_SNAPSHOT_INVALID")
        }
        if (verifiedPrevious != null && candidate.revision <= verifiedPrevious.revision) {
            return GeoCatalogInstallResult.Rejected("GEO_REVISION_ROLLBACK")
        }

        val persisted = StoredGeoCatalog(
            candidate.revision,
            candidate.payloadBytes.copyOf(),
            candidate.detachedSignature.copyOf(),
            candidate.payloadSha256,
        )
        try {
            store.writeAtomically(persisted)
        } catch (_: Exception) {
            return GeoCatalogInstallResult.Rejected("GEO_STORAGE_WRITE_FAILED")
        }
        return GeoCatalogInstallResult.Installed(candidate)
    }

    private fun verifyStoredSnapshot(stored: StoredGeoCatalog): VerifiedGeoCatalog? {
        if (stored.revision <= 0L || stored.payloadSha256.length != 64) return null
        if (!GeoCatalogSignatureVerifier.verify(
                stored.payloadBytes,
                stored.detachedSignature,
                trustedPublisherKey,
            )
        ) return null
        val decoded = runCatching { decodeVerified(stored.payloadBytes, stored.detachedSignature) }
            .getOrNull() ?: return null
        return decoded.takeIf {
            it.revision == stored.revision && it.payloadSha256.equals(stored.payloadSha256, ignoreCase = true)
        }
    }

    private fun decodeVerified(payloadBytes: ByteArray, signature: ByteArray): VerifiedGeoCatalog {
        val json = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(payloadBytes)).toString()
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "GEO_PAYLOAD_ROOT_INVALID" }
        val obj = root.asJsonObject
        requireOnlyKeys(obj, setOf("revision", "geo_ip", "geo_site", "route_policy"))
        val revisionText = requiredString(obj, "revision")
        require(revisionText.matches(Regex("^[1-9][0-9]{0,18}$"))) { "GEO_REVISION_INVALID" }
        val revision = revisionText.toLongOrNull() ?: error("GEO_REVISION_INVALID")
        val ipArray = obj.get("geo_ip")
        val siteArray = obj.get("geo_site")
        require(ipArray != null && ipArray.isJsonArray) { "GEOIP_ARRAY_INVALID" }
        require(siteArray != null && siteArray.isJsonArray) { "GEOSITE_ARRAY_INVALID" }
        require(ipArray.asJsonArray.size() + siteArray.asJsonArray.size() <= GeoCountryClassifier.MAX_RECORDS) {
            "GEO_RECORD_LIMIT"
        }

        val ips = ipArray.asJsonArray.map { element ->
            require(element.isJsonObject) { "GEOIP_RECORD_INVALID" }
            val item = element.asJsonObject
            requireOnlyKeys(item, setOf("cidr", "country", "priority"))
            GeoIpRecord(
                countryCode = requiredString(item, "country"),
                cidr = requiredString(item, "cidr"),
                sourceId = "ksz-signed-catalog",
                priority = optionalInt(item, "priority") ?: 0,
            )
        }
        val sites = siteArray.asJsonArray.map { element ->
            require(element.isJsonObject) { "GEOSITE_RECORD_INVALID" }
            val item = element.asJsonObject
            requireOnlyKeys(item, setOf("tag", "domain", "match_type", "priority", "country"))
            val match = when (requiredString(item, "match_type")) {
                "FULL" -> GeoSiteMatchType.FULL
                "DOMAIN" -> GeoSiteMatchType.DOMAIN
                "KEYWORD" -> GeoSiteMatchType.KEYWORD
                "REGEX" -> GeoSiteMatchType.REGEX
                else -> error("GEOSITE_MATCH_TYPE_INVALID")
            }
            GeoSiteRecord(
                tag = requiredString(item, "tag"),
                domain = requiredString(item, "domain"),
                matchType = match,
                sourceId = "ksz-signed-catalog",
                countryCode = optionalString(item, "country"),
                priority = optionalInt(item, "priority") ?: 0,
            )
        }
        val policy = decodePolicy(obj.get("route_policy"))
        val digest = sha256(payloadBytes)
        val classifier = GeoCountryClassifier(GeoCatalogSnapshot(
            revisionText, digest, ips, sites,
        ))
        // Force construction of the policy validator before durable state changes.
        DestinationRoutePolicy(
            directCountries = policy.directCountries,
            countryOverrides = policy.countryOverrides,
            geoSiteOverrides = policy.geoSiteOverrides,
            serviceOverrides = policy.serviceOverrides,
            unknownRoute = policy.unknownRoute,
        )
        require(classifier.let { ips.size + sites.size } <= GeoCountryClassifier.MAX_RECORDS)
        val envelope = """{"version":1,"sha256":"$digest","payload":$json}"""
            .toByteArray(Charsets.UTF_8)
        return VerifiedGeoCatalog(
            revision, payloadBytes.copyOf(), signature.copyOf(), digest, envelope,
            ips, sites, policy,
        )
    }

    private fun decodePolicy(element: JsonElement?): GeoCatalogRoutePolicy {
        require(element != null && element.isJsonObject) { "GEO_ROUTE_POLICY_INVALID" }
        val obj = element.asJsonObject
        requireOnlyKeys(obj, setOf(
            "direct_countries", "country_overrides", "geosite_overrides",
            "service_overrides", "unknown_route",
        ))
        val direct = stringBooleanMap(obj.get("direct_countries"), "GEO_DIRECT_COUNTRIES_INVALID")
            .filterValues { it }.keys
        val country = routeMap(obj.get("country_overrides"), "GEO_COUNTRY_POLICY_INVALID")
        val sites = routeMap(obj.get("geosite_overrides"), "GEO_GEOSITE_POLICY_INVALID")
        val services = routeMap(obj.get("service_overrides"), "GEO_SERVICE_POLICY_INVALID")
            .entries.associate { (name, route) ->
                val service = runCatching { ServiceId.valueOf(name.uppercase()) }
                    .getOrElse { error("GEO_SERVICE_ID_INVALID") }
                service to route
            }
        val unknown = parseRoute(requiredString(obj, "unknown_route"))
        require(unknown == DestinationRoute.AMNEZIA_WG) { "GEO_UNKNOWN_ROUTE_MUST_FAIL_CLOSED" }
        return GeoCatalogRoutePolicy(direct, country, sites, services, unknown)
    }

    private fun routeMap(element: JsonElement?, error: String): Map<String, DestinationRoute> {
        if (element == null || !element.isJsonObject) error(error)
        return element.asJsonObject.entrySet().associate { (key, value) ->
            require(key.isNotBlank() && key.length <= 64) { error }
            require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { error }
            key to parseRoute(value.asString)
        }
    }

    private fun stringBooleanMap(element: JsonElement?, error: String): Map<String, Boolean> {
        if (element == null || !element.isJsonObject) error(error)
        return element.asJsonObject.entrySet().associate { (key, value) ->
            require(key.matches(Regex("^[A-Za-z]{2}$"))) { error }
            require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { error }
            key.uppercase() to value.asBoolean
        }
    }

    private fun parseRoute(value: String): DestinationRoute = when (value) {
        "DIRECT" -> DestinationRoute.DIRECT
        "AMNEZIA_WG" -> DestinationRoute.AMNEZIA_WG
        "BLOCK" -> DestinationRoute.BLOCK
        else -> error("GEO_ROUTE_VALUE_INVALID")
    }

    private fun requireOnlyKeys(obj: JsonObject, allowed: Set<String>) {
        require(obj.keySet().all { it in allowed }) { "GEO_UNKNOWN_JSON_FIELD" }
    }

    private fun requiredString(obj: JsonObject, name: String): String {
        val value = obj.get(name) ?: error("GEO_FIELD_MISSING")
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "GEO_FIELD_TYPE_INVALID" }
        return value.asString.also { require(it.isNotBlank()) { "GEO_FIELD_EMPTY" } }
    }

    private fun optionalString(obj: JsonObject, name: String): String? {
        val value = obj.get(name) ?: return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "GEO_FIELD_TYPE_INVALID" }
        return value.asString
    }

    private fun optionalInt(obj: JsonObject, name: String): Int? {
        val value = obj.get(name) ?: return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "GEO_FIELD_TYPE_INVALID" }
        return value.asInt.also { require(it in -1_000_000..1_000_000) { "GEO_PRIORITY_INVALID" } }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}

sealed class GeoCatalogInstallResult {
    data class Installed(val catalog: VerifiedGeoCatalog) : GeoCatalogInstallResult()
    data class Rejected(val reasonCode: String) : GeoCatalogInstallResult()
}
