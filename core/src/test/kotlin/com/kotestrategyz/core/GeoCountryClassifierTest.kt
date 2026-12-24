package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeoCountryClassifierTest {
    private fun snapshot(
        ip: List<GeoIpRecord> = emptyList(),
        site: List<GeoSiteRecord> = emptyList(),
    ) = GeoCatalogSnapshot("test-r1", "a".repeat(64), ip, site)

    @Test fun geoIpUsesLongestPrefixAndSeparatesIpv4FromIpv6() {
        val classifier = GeoCountryClassifier(snapshot(ip = listOf(
            GeoIpRecord("RU", "203.0.0.0/16", "test"),
            GeoIpRecord("DE", "203.0.113.0/24", "test", priority = 1),
            GeoIpRecord("US", "2001:db8:abcd::/48", "test"),
        )))
        assertEquals("DE", classifier.classify(null, "203.0.113.7").countryCode)
        assertEquals("RU", classifier.classify(null, "203.0.8.7").countryCode)
        assertEquals("US", classifier.classify(null, "2001:db8:abcd::42").countryCode)
        assertNull(classifier.classify(null, "198.51.100.1").countryCode)
    }

    @Test fun geoSiteSupportsFullSuffixAndKeywordWithoutSuffixLookalikes() {
        val classifier = GeoCountryClassifier(snapshot(site = listOf(
            GeoSiteRecord("category-ru", "example.ru", GeoSiteMatchType.DOMAIN, "ru-feed", "RU"),
            GeoSiteRecord("exact-only", "login.example.net", GeoSiteMatchType.FULL, "test"),
            GeoSiteRecord("keyword-test", "video", GeoSiteMatchType.KEYWORD, "test"),
        )))
        assertEquals(setOf("category-ru"), classifier.classify("api.example.ru", null).geoSiteTags)
        assertEquals("RU", classifier.classify("example.ru", null).countryCode)
        assertTrue(classifier.classify("notexample.ru", null).geoSiteTags.isEmpty())
        assertEquals(setOf("exact-only"), classifier.classify("login.example.net", null).geoSiteTags)
        assertTrue(classifier.classify("api.login.example.net", null).geoSiteTags.isEmpty())
        assertEquals(setOf("keyword-test"), classifier.classify("cdn.video.example", null).geoSiteTags)
    }

    @Test fun ipCountryTakesPrecedenceOverDomainCountryHint() {
        val classifier = GeoCountryClassifier(snapshot(
            ip = listOf(GeoIpRecord("DE", "192.0.2.0/24", "geoip")),
            site = listOf(GeoSiteRecord("ru-list", "example.ru", GeoSiteMatchType.DOMAIN, "geosite", "RU")),
        ))
        assertEquals("DE", classifier.classify("example.ru", "192.0.2.4").countryCode)
        assertEquals("RU", classifier.classify("example.ru", null).countryCode)
    }

    @Test fun normalizesIdnAndLeavesUnknownDestinationsUnknown() {
        val classifier = GeoCountryClassifier(snapshot(site = listOf(
            GeoSiteRecord("ru", "пример.рф", GeoSiteMatchType.DOMAIN, "ru"),
        )))
        assertEquals(setOf("ru"), classifier.classify("WWW.ПРИМЕР.РФ.", null).geoSiteTags)
        val unknown = classifier.classify("unlisted.example", "198.51.100.8")
        assertFalse(unknown.isKnown)
        assertNull(unknown.countryCode)
    }

    @Test fun rejectsInvalidRecordsAndUnboundedCatalogs() {
        assertTrue(runCatching {
            GeoCountryClassifier(snapshot(ip = listOf(GeoIpRecord("RUS", "192.0.2.0/24", "bad"))))
        }.isFailure)
        assertTrue(runCatching {
            GeoCountryClassifier(snapshot(site = listOf(
                GeoSiteRecord("bad tag", "example.com", GeoSiteMatchType.DOMAIN, "bad"),
            )))
        }.isFailure)
        assertTrue(runCatching {
            GeoCountryClassifier(GeoCatalogSnapshot("r", "bad", emptyList(), emptyList()))
        }.isFailure)
    }
}
