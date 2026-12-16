package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals

class DestinationRoutePolicyTest {
    private fun geo(country: String? = null, vararg tags: String) = GeoClassification(
        countryCode = country,
        geoSiteTags = tags.toSet(),
        matchedGeoIpCidr = null,
        matchedDomains = emptyList(),
        isKnown = country != null || tags.isNotEmpty(),
    )

    @Test
    fun russianDestinationsGoDirectAndForeignDestinationsUseAwg() {
        val policy = DestinationRoutePolicy()
        assertEquals(DestinationRoute.DIRECT, policy.decide(geo("RU")).route)
        assertEquals(DestinationRoute.AMNEZIA_WG, policy.decide(geo("NL")).route)
    }

    @Test
    fun unknownDestinationsUseFailClosedAwgDefault() {
        val decision = DestinationRoutePolicy().decide(null)
        assertEquals(DestinationRoute.AMNEZIA_WG, decision.route)
        assertEquals(DestinationRouteReason.UNKNOWN_SAFE_DEFAULT, decision.reason)
    }

    @Test
    fun explicitUserOverrideHasHighestPriority() {
        val policy = DestinationRoutePolicy(
            serviceOverrides = mapOf(ServiceId.YOUTUBE to DestinationRoute.AMNEZIA_WG),
            geoSiteOverrides = mapOf("ru-media" to DestinationRoute.DIRECT),
        )
        val decision = policy.decide(
            geo("RU", "ru-media"),
            service = ServiceId.YOUTUBE,
            userOverride = DestinationRoute.BLOCK,
        )
        assertEquals(DestinationRoute.BLOCK, decision.route)
        assertEquals(DestinationRouteReason.USER_OVERRIDE, decision.reason)
    }

    @Test
    fun serviceOverrideWinsOverGeoSiteAndCountry() {
        val policy = DestinationRoutePolicy(
            serviceOverrides = mapOf(ServiceId.YOUTUBE to DestinationRoute.AMNEZIA_WG),
            geoSiteOverrides = mapOf("ru-media" to DestinationRoute.DIRECT),
        )
        val decision = policy.decide(geo("RU", "ru-media"), ServiceId.YOUTUBE)
        assertEquals(DestinationRoute.AMNEZIA_WG, decision.route)
        assertEquals(DestinationRouteReason.SERVICE_OVERRIDE, decision.reason)
    }

    @Test
    fun geoSiteOverrideWinsOverCountryClassification() {
        val policy = DestinationRoutePolicy(geoSiteOverrides = mapOf("ru-media" to DestinationRoute.AMNEZIA_WG))
        val decision = policy.decide(geo("RU", "RU-MEDIA"))
        assertEquals(DestinationRoute.AMNEZIA_WG, decision.route)
        assertEquals(DestinationRouteReason.GEOSITE_OVERRIDE, decision.reason)
    }

    @Test
    fun explicitCountryOverrideWinsOverDefaultCountrySet() {
        val policy = DestinationRoutePolicy(
            directCountries = setOf("RU"),
            countryOverrides = mapOf("ru" to DestinationRoute.AMNEZIA_WG),
        )
        assertEquals(DestinationRoute.AMNEZIA_WG, policy.decide(geo("RU")).route)
    }

    @Test
    fun invalidCountryAndGeoSitePolicyKeysAreRejected() {
        kotlin.test.assertFails { DestinationRoutePolicy(directCountries = setOf("RUS")) }
        kotlin.test.assertFails { DestinationRoutePolicy(geoSiteOverrides = mapOf("../ru" to DestinationRoute.DIRECT)) }
    }
}
