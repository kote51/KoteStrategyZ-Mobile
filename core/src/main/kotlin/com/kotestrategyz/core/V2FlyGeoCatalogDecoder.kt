package com.kotestrategyz.core

import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Bounded decoder for the V2Fly/V2Ray protobuf geoip.dat and geosite.dat formats.
 * It deliberately accepts bytes supplied by the caller: downloading, signature
 * verification and persistence belong to the catalog update layer.
 */
object V2FlyGeoCatalogDecoder {
    private const val MAX_FILE_BYTES = 64 * 1024 * 1024
    private const val MAX_STRING_BYTES = 4096
    private const val MAX_ENTRIES = 500_000

    data class DecodedCatalog(
        val revision: String,
        val contentSha256: String,
        val geoIpRecords: List<GeoIpRecord>,
        val geoSiteRecords: List<GeoSiteRecord>,
    )

    fun decode(geoIpDat: ByteArray, geoSiteDat: ByteArray, revision: String): DecodedCatalog {
        require(revision.isNotBlank() && revision.length <= 128) { "GEO_REVISION_INVALID" }
        require(geoIpDat.size <= MAX_FILE_BYTES && geoSiteDat.size <= MAX_FILE_BYTES) { "GEO_FILE_TOO_LARGE" }
        val ip = decodeGeoIp(geoIpDat)
        val sites = decodeGeoSite(geoSiteDat)
        require(ip.size.toLong() + sites.size.toLong() <= MAX_ENTRIES) { "GEO_RECORD_LIMIT" }
        val digestEngine = MessageDigest.getInstance("SHA-256")
        digestEngine.update(geoIpDat)
        digestEngine.update(geoSiteDat)
        val digest = digestEngine.digest().joinToString("") { "%02x".format(it) }
        return DecodedCatalog(revision, digest, ip, sites)
    }

    fun decodeGeoIp(bytes: ByteArray): List<GeoIpRecord> {
        require(bytes.isNotEmpty() && bytes.size <= MAX_FILE_BYTES) { "GEOIP_FILE_SIZE" }
        val result = ArrayList<GeoIpRecord>()
        val root = ProtoReader(bytes)
        while (root.hasRemaining()) {
            val (field, wire) = root.tag()
            if (field == 1 && wire == 2) {
                val entry = ProtoReader(root.bytes(MAX_FILE_BYTES))
                var country: String? = null
                val cidrs = ArrayList<Pair<ByteArray, Int>>()
                while (entry.hasRemaining()) {
                    val (f, w) = entry.tag()
                    when {
                        f == 1 && w == 2 -> country = entry.string()
                        f == 2 && w == 2 -> {
                            require(cidrs.size < MAX_ENTRIES) { "GEO_RECORD_LIMIT" }
                            cidrs += decodeCidr(entry.bytes(64))
                        }
                        else -> entry.skip(w)
                    }
                }
                val code = country?.takeIf { it.matches(Regex("(?i)^[a-z]{2}$")) }
                    ?.uppercase() ?: error("GEOIP_COUNTRY_INVALID")
                cidrs.forEach { (address, prefix) ->
                    val max = address.size * 8
                    require((address.size == 4 || address.size == 16) && prefix in 0..max) {
                        "GEOIP_CIDR_INVALID"
                    }
                    val ip = InetAddress.getByAddress(address).hostAddress.substringBefore('%')
                    result += GeoIpRecord(code, "$ip/$prefix", "v2fly-geoip")
                    require(result.size <= MAX_ENTRIES) { "GEO_RECORD_LIMIT" }
                }
            } else root.skip(wire)
        }
        require(result.isNotEmpty()) { "GEOIP_NO_RECORDS" }
        return result
    }

    fun decodeGeoSite(bytes: ByteArray): List<GeoSiteRecord> {
        require(bytes.isNotEmpty() && bytes.size <= MAX_FILE_BYTES) { "GEOSITE_FILE_SIZE" }
        val result = ArrayList<GeoSiteRecord>()
        val root = ProtoReader(bytes)
        while (root.hasRemaining()) {
            val (field, wire) = root.tag()
            if (field == 1 && wire == 2) {
                val entry = ProtoReader(root.bytes(MAX_FILE_BYTES))
                var tag: String? = null
                val domains = ArrayList<GeoSiteRecord>()
                while (entry.hasRemaining()) {
                    val (f, w) = entry.tag()
                    when {
                        f == 1 && w == 2 -> tag = entry.string()
                        f == 2 && w == 2 -> {
                            require(domains.size < MAX_ENTRIES) { "GEO_RECORD_LIMIT" }
                            domains += decodeDomain(entry.bytes(MAX_STRING_BYTES))
                        }
                        else -> entry.skip(w)
                    }
                }
                val category = tag?.takeIf { it.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")) }
                    ?: error("GEOSITE_TAG_INVALID")
                domains.forEach { domainsRecord ->
                    result += domainsRecord.copy(tag = category, sourceId = "v2fly-geosite")
                    require(result.size <= MAX_ENTRIES) { "GEO_RECORD_LIMIT" }
                }
            } else root.skip(wire)
        }
        require(result.isNotEmpty()) { "GEOSITE_NO_RECORDS" }
        return result
    }

    private fun decodeCidr(bytes: ByteArray): Pair<ByteArray, Int> {
        val reader = ProtoReader(bytes)
        var ip: ByteArray? = null
        var prefix: Int? = null
        while (reader.hasRemaining()) {
            val (field, wire) = reader.tag()
            when {
                field == 1 && wire == 2 -> ip = reader.bytes(16)
                field == 2 && wire == 0 -> prefix = reader.varint().also {
                    require(it <= 128) { "GEOIP_PREFIX_INVALID" }
                }.toInt()
                else -> reader.skip(wire)
            }
        }
        return (ip ?: error("GEOIP_IP_MISSING")) to (prefix ?: error("GEOIP_PREFIX_MISSING"))
    }

    private fun decodeDomain(bytes: ByteArray): GeoSiteRecord {
        val reader = ProtoReader(bytes)
        var type = 0L
        var value: String? = null
        val attributes = linkedMapOf<String, String>()
        while (reader.hasRemaining()) {
            val (field, wire) = reader.tag()
            when {
                field == 1 && wire == 0 -> type = reader.varint()
                field == 2 && wire == 2 -> value = reader.string()
                field == 3 && wire == 2 -> {
                    val (key, typedValue) = decodeAttribute(reader.bytes(MAX_STRING_BYTES))
                    attributes[key] = typedValue
                }
                else -> reader.skip(wire)
            }
        }
        val match = when (type) {
            0L -> GeoSiteMatchType.KEYWORD       // Plain
            1L -> GeoSiteMatchType.REGEX         // Regex
            2L -> GeoSiteMatchType.DOMAIN        // RootDomain
            3L -> GeoSiteMatchType.FULL          // Full
            else -> error("GEOSITE_DOMAIN_TYPE_UNSUPPORTED")
        }
        return GeoSiteRecord(
            tag = "pending",
            domain = value?.takeIf { it.isNotEmpty() } ?: error("GEOSITE_DOMAIN_VALUE_MISSING"),
            matchType = match,
            sourceId = "v2fly-geosite",
            attributes = attributes,
        )
    }

    private fun decodeAttribute(bytes: ByteArray): Pair<String, String> {
        val reader = ProtoReader(bytes)
        var key: String? = null
        var value: String? = null
        while (reader.hasRemaining()) {
            val (field, wire) = reader.tag()
            when {
                field == 1 && wire == 2 -> key = reader.string()
                field == 2 && wire == 0 -> value = (reader.varint() != 0L).toString()
                field == 3 && wire == 0 -> value = reader.varint().toString()
                else -> reader.skip(wire)
            }
        }
        return (key?.takeIf { it.isNotBlank() } ?: error("GEOSITE_ATTRIBUTE_KEY_MISSING")) to
            (value ?: error("GEOSITE_ATTRIBUTE_VALUE_MISSING"))
    }

    private class ProtoReader(private val data: ByteArray) {
        private var position = 0
        fun hasRemaining() = position < data.size

        fun varint(): Long {
            var result = 0L
            for (index in 0 until 10) {
                require(position < data.size) { "PROTO_TRUNCATED_VARINT" }
                val b = data[position++].toInt() and 0xff
                // A protobuf uint64 varint has only one payload bit in byte ten.
                if (index == 9) require(b and 0xfe == 0) { "PROTO_VARINT_OVERFLOW" }
                result = result or ((b and 0x7f).toLong() shl (index * 7))
                if (b and 0x80 == 0) return result
            }
            error("PROTO_VARINT_OVERFLOW")
        }

        fun tag(): Pair<Int, Int> {
            val raw = varint()
            val fieldValue = raw ushr 3
            require(fieldValue in 1L..536_870_911L) { "PROTO_INVALID_FIELD" }
            val field = fieldValue.toInt()
            val wire = (raw and 7).toInt()
            require(wire == 0 || wire == 1 || wire == 2 || wire == 5) { "PROTO_WIRE_UNSUPPORTED" }
            return field to wire
        }

        fun bytes(max: Int): ByteArray {
            val length = varint()
            require(length in 0..max.toLong() && length <= (data.size - position).toLong()) {
                "PROTO_LENGTH_INVALID"
            }
            val end = position + length.toInt()
            return data.copyOfRange(position, end).also { position = end }
        }

        fun string(): String {
            val raw = bytes(MAX_STRING_BYTES)
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw)).toString()
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> advance(8)
                2 -> {
                    val length = varint()
                    require(length <= (data.size - position).toLong()) { "PROTO_LENGTH_INVALID" }
                    advance(length.toInt())
                }
                5 -> advance(4)
                else -> error("PROTO_WIRE_UNSUPPORTED")
            }
        }

        private fun advance(count: Int) {
            require(count >= 0 && count <= data.size - position) { "PROTO_TRUNCATED_FIELD" }
            position += count
        }
    }
}
