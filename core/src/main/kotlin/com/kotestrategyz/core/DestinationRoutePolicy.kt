package com.kotestrategyz.core

/** Final transport selected for a destination by the country/service policy. */
enum class DestinationRoute { DIRECT, AMNEZIA_WG, BLOCK }

enum class DestinationRouteReason {
    USER_OVERRIDE,
    SERVICE_OVERRIDE,
    GEOSITE_OVERRIDE,
    COUNTRY_POLICY,
    UNKNOWN_SAFE_DEFAULT,
}

data class DestinationRouteDecision(
    val route: DestinationRoute,
    val reason: DestinationRouteReason,
    val countryCode: String?,
    val matchedGeoSiteTags: Set<String>,
    val service: ServiceId?,
)

/**
 * Pure precedence resolver for destination-aware routing.
 *
 * This class does not install Android routes, open sockets, or alter the AWG
 * peer table. The live TUN adapter must apply the returned decision. The
 * default is deliberately fail-closed through AWG for unknown destinations.
 */
class DestinationRoutePolicy(
    private val directCountries: Set<String> = setOf("RU"),
    private val countryOverrides: Map<String, DestinationRoute> = emptyMap(),
    private val geoSiteOverrides: Map<String, DestinationRoute> = emptyMap(),
    private val serviceOverrides: Map<ServiceId, DestinationRoute> = emptyMap(),
    private val unknownRoute: DestinationRoute = DestinationRoute.AMNEZIA_WG,
) {
    private val normalizedDirectCountries = directCountries.mapTo(linkedSetOf()) { it.trim().uppercase() }
    private val normalizedCountryOverrides = countryOverrides.mapKeys { it.key.trim().uppercase() }
    private val normalizedGeoSiteOverrides = geoSiteOverrides.mapKeys { it.key.trim().lowercase() }

    init {
        require(normalizedDirectCountries.all { it.matches(Regex("^[A-Z]{2}$")) }) {
            "ROUTE_COUNTRY_INVALID"
        }
        require(normalizedCountryOverrides.keys.all { it.matches(Regex("^[A-Z]{2}$")) }) {
            "ROUTE_COUNTRY_OVERRIDE_INVALID"
        }
        require(normalizedGeoSiteOverrides.keys.all { it.matches(Regex("^[a-z0-9][a-z0-9._-]{0,63}$")) }) {
            "ROUTE_GEOSITE_TAG_INVALID"
        }
    }

    fun decide(
        geo: GeoClassification?,
        service: ServiceId? = null,
        userOverride: DestinationRoute? = null,
    ): DestinationRouteDecision {
        val country = geo?.countryCode?.trim()?.uppercase()?.takeIf { it.matches(Regex("^[A-Z]{2}$")) }
        val tags = geo?.geoSiteTags.orEmpty().mapTo(linkedSetOf()) { it.trim().lowercase() }

        val (route, reason) = when {
            userOverride != null -> userOverride to DestinationRouteReason.USER_OVERRIDE
            service != null && serviceOverrides[service] != null ->
                serviceOverrides.getValue(service) to DestinationRouteReason.SERVICE_OVERRIDE
            tags.firstNotNullOfOrNull { normalizedGeoSiteOverrides[it] } != null ->
                tags.firstNotNullOf { normalizedGeoSiteOverrides[it]!! } to DestinationRouteReason.GEOSITE_OVERRIDE
            country != null && normalizedCountryOverrides[country] != null ->
                normalizedCountryOverrides.getValue(country) to DestinationRouteReason.COUNTRY_POLICY
            country != null ->
                (if (country in normalizedDirectCountries) DestinationRoute.DIRECT else DestinationRoute.AMNEZIA_WG) to
                    DestinationRouteReason.COUNTRY_POLICY
            else -> unknownRoute to DestinationRouteReason.UNKNOWN_SAFE_DEFAULT
        }

        return DestinationRouteDecision(route, reason, country, tags, service)
    }
}
