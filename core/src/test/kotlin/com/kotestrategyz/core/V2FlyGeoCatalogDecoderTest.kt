package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class V2FlyGeoCatalogDecoderTest {
    private fun varint(value: Long): ByteArray {
        var v = value
        val out = ArrayList<Byte>()
        while (v and -128L != 0L) {
            out += ((v and 127L) or 128L).toByte()
            v = v ushr 7
        }
        out += v.toByte()
        return out.toByteArray()
    }

    private fun field(number: Int, bytes: ByteArray) =
        varint(((number shl 3) or 2).toLong()) + varint(bytes.size.toLong()) + bytes
    private fun scalar(number: Int, value: Long) =
        varint(((number shl 3)).toLong()) + varint(value)
    private fun text(value: String) = value.toByteArray(Charsets.UTF_8)

    private fun geoIpFixture(): ByteArray {
        val cidr = field(1, byteArrayOf(203.toByte(), 0, 113, 0)) + scalar(2, 24)
        val entry = field(1, text("RU")) + field(2, cidr)
        val ipv6 = byteArrayOf(
            0x20.toByte(), 0x01.toByte(), 0x0d.toByte(), 0xb8.toByte(),
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        )
        val cidr6 = field(1, ipv6) + scalar(2, 32)
        val entry6 = field(1, text("RU")) + field(2, cidr6)
        return field(1, entry) + field(1, entry6)
    }

    private fun domain(type: Int, value: String, attribute: ByteArray? = null): ByteArray {
        var result = scalar(1, type.toLong()) + field(2, text(value))
        if (attribute != null) result += field(3, attribute)
        return result
    }

    private fun geoSiteFixture(): ByteArray {
        val boolAttribute = field(1, text("重要")) + scalar(2, 1)
        val intAttribute = field(1, text("level")) + scalar(3, 7)
        val domains = domain(0, "video") + domain(1, ".*\\.example\\.org") +
            domain(2, "example.net") + domain(3, "login.example.com") +
            domain(0, "stream", boolAttribute) + domain(0, "media", intAttribute)
        val entry = field(1, text("CATEGORY-RU")) + field(2, domain(0, "video")) +
            field(2, domain(1, ".*\\.example\\.org")) +
            field(2, domain(2, "example.net")) +
            field(2, domain(3, "login.example.com")) +
            field(2, domain(0, "stream", boolAttribute)) +
            field(2, domain(0, "media", intAttribute))
        return field(1, entry)
    }

    @Test fun decodesV2FlyGeoIpCidrAndGeoSiteRuleKinds() {
        val ips = V2FlyGeoCatalogDecoder.decodeGeoIp(geoIpFixture())
        assertEquals(2, ips.size)
        assertEquals("RU", ips.first().countryCode)
        assertEquals("203.0.113.0/24", ips.first().cidr)
        assertEquals(32, ips.last().cidr.substringAfter('/').toInt())
        assertEquals(true, ips.last().cidr.substringBefore('/').contains(':'))

        val sites = V2FlyGeoCatalogDecoder.decodeGeoSite(geoSiteFixture())
        assertEquals(
            listOf(GeoSiteMatchType.KEYWORD, GeoSiteMatchType.REGEX, GeoSiteMatchType.DOMAIN,
                GeoSiteMatchType.FULL, GeoSiteMatchType.KEYWORD, GeoSiteMatchType.KEYWORD),
            sites.map { it.matchType },
        )
        assertEquals("CATEGORY-RU", sites.first().tag)
        assertEquals("true", sites[4].attributes["重要"])
        assertEquals("7", sites.last().attributes["level"])

        val classifier = GeoCountryClassifier(
            GeoCatalogSnapshot("fixture", "a".repeat(64), ips, sites),
        )
        assertEquals("RU", classifier.classify(null, "203.0.113.8").countryCode)
        assertEquals("RU", classifier.classify(null, "2001:db8::1234").countryCode)
        assertEquals(setOf("category-ru"), classifier.classify("x.example.org", null).geoSiteTags)
        assertEquals(setOf("category-ru"), classifier.classify("login.example.com", null).geoSiteTags)
    }

    @Test fun combinedCatalogDigestIsDeterministicAndMalformedInputRejected() {
        val decoded = V2FlyGeoCatalogDecoder.decode(geoIpFixture(), geoSiteFixture(), "fixture-r1")
        assertEquals(64, decoded.contentSha256.length)
        assertEquals(decoded.contentSha256,
            V2FlyGeoCatalogDecoder.decode(geoIpFixture(), geoSiteFixture(), "fixture-r2").contentSha256)
        assertFails { V2FlyGeoCatalogDecoder.decodeGeoIp(byteArrayOf(0x0a, 0x7f)) }
        assertFails { V2FlyGeoCatalogDecoder.decodeGeoSite(byteArrayOf(0x0a, 0x02, 0x0a)) }
        assertFails {
            V2FlyGeoCatalogDecoder.decodeGeoIp(
                byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(),
                    0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(),
                    0x80.toByte(), 0x02),
            )
        }
    }
}