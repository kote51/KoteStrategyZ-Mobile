package com.kotestrategyz.core

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Locale
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class WhitelistSourceTier { OFFICIAL, COMMUNITY, KSZ_VERIFIED }
enum class WhitelistRuleType { DOMAIN, IP_CIDR }
enum class WhitelistSourceFormat { KSZ_MANIFEST, AMNEZIA_JSON, DOMAIN_TEXT, CIDR_TEXT }

/** A feed's meaning is independent of its syntax and trust tier. */
enum class WhitelistPurpose {
    /** Addresses/domains intentionally routed through a bypass tunnel. */
    DIRECT_BYPASS,
    /** Destinations permitted by a restrictive allow-only policy; never a bypass feed. */
    ALLOW_ONLY,
    /** DPI block indicators used by strategy selection; never route destinations. */
    DPI_BLOCKLIST,
    /** Meaning has not been reviewed. Fail closed: never eligible for routing. */
    UNCLASSIFIED,
}

data class WhitelistSource(
    val id: String,
    val name: String,
    val manifestUrl: String,
    val maintainer: String,
    val license: String,
    val tier: WhitelistSourceTier,
    val format: WhitelistSourceFormat = WhitelistSourceFormat.KSZ_MANIFEST,
    val enabled: Boolean = true,
    /** Optional pin for immutable feeds. Mutable feeds should rely on HTTPS + recorded content digest. */
    val expectedSha256: String? = null,
    /** Explicit semantic classification; unreviewed sources are inert. */
    val purpose: WhitelistPurpose = WhitelistPurpose.UNCLASSIFIED,
)

data class WhitelistManifestEntry(
    val type: WhitelistRuleType,
    val value: String,
    val reason: String = "",
)

data class WhitelistManifest(
    val sourceId: String,
    val revision: String,
    val updatedAt: String?,
    val entries: List<WhitelistManifestEntry>,
    val ignoredEntriesCount: Int = 0,
)

data class WhitelistRule(
    val type: WhitelistRuleType,
    val value: String,
    val sourceId: String,
    val sourceTier: WhitelistSourceTier,
    val reason: String,
    val purpose: WhitelistPurpose = WhitelistPurpose.UNCLASSIFIED,
)

data class WhitelistSnapshot(
    val sourceId: String,
    val sourceTier: WhitelistSourceTier,
    val revision: String,
    val contentSha256: String,
    val loadedAtEpochMs: Long,
    val rules: List<WhitelistRule>,
    val purpose: WhitelistPurpose = WhitelistPurpose.UNCLASSIFIED,
)

data class WhitelistValidationResult(
    val accepted: List<WhitelistRule>,
    val rejected: List<String>,
) {
    val isValid: Boolean get() = rejected.isEmpty()
}

data class WhitelistLoadResult(
    val snapshot: WhitelistSnapshot? = null,
    val error: String? = null,
) {
    val isSuccess: Boolean get() = snapshot != null && error == null
}

/** Registry is explicit: adding a URL never silently promotes a community source to trusted. */
class WhitelistSourceRegistry(sources: Collection<WhitelistSource>) {
    private val byId: Map<String, WhitelistSource>

    init {
        require(sources.size <= MAX_SOURCES) { "Too many whitelist sources." }
        val validated = sources.toList()
        validated.forEach { source ->
            require(ID_PATTERN.matches(source.id)) { "Invalid whitelist source ID." }
            require(source.name.isNotBlank() && source.name.length <= 100) { "Invalid source name." }
            require(source.maintainer.isNotBlank() && source.maintainer.length <= 100) { "Source maintainer is required." }
            require(source.license.isNotBlank() && source.license.length <= 80) { "Source license is required." }
            require(isSafeHttpsUrl(source.manifestUrl)) { "Whitelist manifests must use HTTPS." }
            require(source.expectedSha256 == null || SHA_PATTERN.matches(source.expectedSha256)) { "Invalid pinned SHA-256." }
        }
        require(validated.map { it.id }.distinct().size == validated.size) { "Duplicate whitelist source ID." }
        byId = validated.associateBy { it.id }
    }

    fun get(id: String): WhitelistSource? = byId[id]
    fun all(): List<WhitelistSource> = byId.values.sortedWith(compareBy<WhitelistSource> { it.tier.ordinal }.thenBy { it.name })
    fun enabled(): List<WhitelistSource> = all().filter { it.enabled }
    fun byTier(tier: WhitelistSourceTier): List<WhitelistSource> = all().filter { it.tier == tier }

    companion object {
        const val MAX_SOURCES = 100
        private val ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
        private val SHA_PATTERN = Regex("^[a-fA-F0-9]{64}$")
        fun isSafeHttpsUrl(value: String): Boolean = try {
            val uri = URI(value)
            uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                uri.userInfo == null && uri.fragment == null
        } catch (_: Exception) { false }
    }
}

/** Strict bounded JSON manifest decoder. A malformed manifest is rejected as a whole. */
object WhitelistManifestDecoder {
    const val MAX_MANIFEST_BYTES = 2 * 1024 * 1024
    const val MAX_ENTRIES = 50_000
    private const val SCHEMA_VERSION = 1

    fun decode(json: String): Result<WhitelistManifest> {
        if (json.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
            return Result.failure(IllegalArgumentException("Whitelist manifest exceeds size limit."))
        }
        val root = try { JsonParser.parseString(json) } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Whitelist manifest is not valid JSON."))
        }
        if (!root.isJsonObject) return Result.failure(IllegalArgumentException("Manifest root must be an object."))
        val obj = root.asJsonObject
        if (obj.intValue("schemaVersion") != SCHEMA_VERSION) {
            return Result.failure(IllegalArgumentException("Unsupported whitelist manifest schema."))
        }
        val sourceId = obj.stringValue("sourceId")
            ?: return Result.failure(IllegalArgumentException("Manifest sourceId is missing."))
        val revision = obj.stringValue("revision")
            ?: return Result.failure(IllegalArgumentException("Manifest revision is missing."))
        if (revision.length > 128) return Result.failure(IllegalArgumentException("Manifest revision is too long."))
        val array = obj.get("entries")
        if (array == null || !array.isJsonArray) {
            return Result.failure(IllegalArgumentException("Manifest entries must be an array."))
        }
        if (array.asJsonArray.size() > MAX_ENTRIES) {
            return Result.failure(IllegalArgumentException("Whitelist manifest has too many entries."))
        }
        val entries = mutableListOf<WhitelistManifestEntry>()
        array.asJsonArray.forEachIndexed { index, element ->
            if (!element.isJsonObject) return Result.failure(IllegalArgumentException("Entry ${index + 1} must be an object."))
            val item = element.asJsonObject
            val type = when (item.stringValue("type")?.uppercase(Locale.ROOT)) {
                "DOMAIN" -> WhitelistRuleType.DOMAIN
                "IP_CIDR", "CIDR" -> WhitelistRuleType.IP_CIDR
                else -> return Result.failure(IllegalArgumentException("Entry ${index + 1} has unsupported type."))
            }
            val value = item.stringValue("value")
                ?: return Result.failure(IllegalArgumentException("Entry ${index + 1} has no value."))
            val reason = item.stringValue("reason") ?: ""
            if (reason.length > 240) return Result.failure(IllegalArgumentException("Entry ${index + 1} reason is too long."))
            entries += WhitelistManifestEntry(type, value, reason)
        }
        return Result.success(
            WhitelistManifest(sourceId, revision, obj.stringValue("updatedAt"), entries)
        )
    }

    fun decodeSourcePayload(
        payload: String,
        source: WhitelistSource,
        contentRevision: String,
    ): Result<WhitelistManifest> = when (source.format) {
        WhitelistSourceFormat.KSZ_MANIFEST -> decode(payload)
        WhitelistSourceFormat.AMNEZIA_JSON -> decodeAmneziaJson(payload, source.id, contentRevision)
        WhitelistSourceFormat.DOMAIN_TEXT -> decodeText(payload, source.id, contentRevision, WhitelistRuleType.DOMAIN)
        WhitelistSourceFormat.CIDR_TEXT -> decodeText(payload, source.id, contentRevision, WhitelistRuleType.IP_CIDR)
    }

    private fun decodeAmneziaJson(payload: String, sourceId: String, revision: String): Result<WhitelistManifest> {
        if (payload.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
            return Result.failure(IllegalArgumentException("Whitelist manifest exceeds size limit."))
        }
        val root = runCatching { JsonParser.parseString(payload) }.getOrElse {
            return Result.failure(IllegalArgumentException("Amnezia list is not valid JSON."))
        }
        if (!root.isJsonArray || root.asJsonArray.size() > MAX_ENTRIES) {
            return Result.failure(IllegalArgumentException("Amnezia list must be a bounded JSON array."))
        }
        val entries = mutableListOf<WhitelistManifestEntry>()
        var ignored = 0
        root.asJsonArray.forEachIndexed { index, element ->
            if (!element.isJsonObject) return Result.failure(IllegalArgumentException("Amnezia entry ${index + 1} must be an object."))
            val hostname = element.asJsonObject.stringValue("hostname")
                ?: return Result.failure(IllegalArgumentException("Amnezia entry ${index + 1} has no hostname."))
            if (isLocalOrReverseZone(hostname)) {
                ignored++
            } else {
                val type = if (hostname.contains('/')) WhitelistRuleType.IP_CIDR else WhitelistRuleType.DOMAIN
                entries += WhitelistManifestEntry(type, hostname)
            }
        }
        return Result.success(WhitelistManifest(sourceId, revision, null, entries, ignored))
    }

    private fun decodeText(
        payload: String,
        sourceId: String,
        revision: String,
        type: WhitelistRuleType,
    ): Result<WhitelistManifest> {
        if (payload.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
            return Result.failure(IllegalArgumentException("Whitelist text feed exceeds size limit."))
        }
        val entries = mutableListOf<WhitelistManifestEntry>()
        payload.lineSequence().forEachIndexed { index, raw ->
            val value = raw.substringBefore('#').trim()
            if (value.isNotEmpty()) {
                if (entries.size >= MAX_ENTRIES) {
                    return Result.failure(IllegalArgumentException("Whitelist text feed has too many entries."))
                }
                entries += WhitelistManifestEntry(type, value)
            }
        }
        return Result.success(WhitelistManifest(sourceId, revision, null, entries))
    }

    private fun isLocalOrReverseZone(host: String): Boolean {
        val value = host.trim().trimEnd('.').lowercase(Locale.ROOT)
        return value == "localhost" || value == "lan" || value == "home.arpa" ||
            value.endsWith(".localhost") || value.endsWith(".local") ||
            value.endsWith(".lan") || value.endsWith(".home.arpa") ||
            value.endsWith(".in-addr.arpa") || value.endsWith(".ip6.arpa")
    }

    private fun JsonObject.stringValue(name: String): String? {
        val value: JsonElement = get(name) ?: return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return null
        return value.asString.takeIf { it.isNotBlank() }
    }

    private fun JsonObject.intValue(name: String): Int? {
        val value = get(name) ?: return null
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) return null
        return runCatching { value.asInt }.getOrNull()
    }
}

/** Normalizes domain names and CIDRs without resolving hostnames or accepting partial data. */
object WhitelistNormalizer {
    private val ipv4Pattern = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    fun normalize(entry: WhitelistManifestEntry): String? = when (entry.type) {
        WhitelistRuleType.DOMAIN -> normalizeDomain(entry.value)
        WhitelistRuleType.IP_CIDR -> normalizeCidr(entry.value)
    }

    fun normalizeDomain(raw: String): String? {
        val value = raw.trim().trimEnd('.').lowercase(Locale.ROOT)
        if (value.isBlank() || value.length > 253 || value.startsWith("*.") ||
            value.any { it.isWhitespace() || it == '/' || it == ':' || it == '@' }) return null
        if (ipv4Pattern.matches(value) || value.contains(':')) return null
        val ascii = runCatching { IDN.toASCII(value, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }.getOrNull()
            ?: return null
        val labels = ascii.split('.')
        if (labels.size < 2 || labels.any { it.isBlank() || it.length > 63 ||
                it.startsWith('-') || it.endsWith('-') }) return null
        return ascii
    }

    private fun canonicalNetwork(address: ByteArray, prefix: Int): String {
        val network = address.copyOf()
        var remaining = prefix
        for (index in network.indices) {
            val bits = remaining.coerceIn(0, 8)
            val mask = if (bits == 0) 0 else (0xff shl (8 - bits)) and 0xff
            network[index] = (network[index].toInt() and mask).toByte()
            remaining -= bits
        }
        return InetAddress.getByAddress(network).hostAddress.substringBefore('%').lowercase(Locale.ROOT)
    }

    fun normalizeCidr(raw: String): String? {
        val value = raw.trim()
        if (value.isBlank() || value.any { it.isWhitespace() } || value.contains('%')) return null
        val slash = value.lastIndexOf('/')
        if (slash <= 0 || slash == value.lastIndex) return null
        val address = value.substring(0, slash)
        val prefix = value.substring(slash + 1).toIntOrNull() ?: return null
        return when {
            ipv4Pattern.matches(address) -> {
                val octets = address.split('.').map { it.toIntOrNull() ?: return null }
                if (octets.any { it !in 0..255 } || prefix !in 1..32) return null
                val bytes = octets.map { it.toByte() }.toByteArray()
                "${canonicalNetwork(bytes, prefix)}/$prefix"
            }
            address.contains(':') -> {
                val parsed = runCatching { InetAddress.getByName(address) }.getOrNull()
                if (parsed !is Inet6Address || prefix !in 1..128) return null
                val canonical = canonicalNetwork(parsed.address, prefix)
                "$canonical/$prefix"
            }
            else -> null
        }
    }
}

object WhitelistValidator {
    fun validate(
        source: WhitelistSource,
        manifest: WhitelistManifest,
    ): WhitelistValidationResult {
        if (manifest.sourceId != source.id) {
            return WhitelistValidationResult(emptyList(), listOf("Manifest source ID does not match registered source."))
        }
        if (manifest.revision.isBlank() || manifest.revision.length > 128 ||
            manifest.entries.isEmpty() || manifest.entries.size > WhitelistManifestDecoder.MAX_ENTRIES
        ) return WhitelistValidationResult(emptyList(), listOf("Manifest metadata is invalid."))

        val accepted = mutableListOf<WhitelistRule>()
        val rejected = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        manifest.entries.forEachIndexed { index, entry ->
            val normalized = WhitelistNormalizer.normalize(entry)
            if (normalized == null) {
                rejected += "Entry ${index + 1}: invalid ${entry.type.name.lowercase(Locale.ROOT)}."
            } else if (!seen.add("${entry.type}:$normalized")) {
                rejected += "Entry ${index + 1}: duplicate rule."
            } else {
                accepted += WhitelistRule(entry.type, normalized, source.id, source.tier, entry.reason, source.purpose)
            }
        }
        return if (rejected.isEmpty()) {
            WhitelistValidationResult(accepted, emptyList())
        } else {
            // Do not partially apply a corrupt feed; keep the previous snapshot instead.
            WhitelistValidationResult(emptyList(), rejected)
        }
    }
}

/** Per-source atomic snapshots: invalid updates never replace the last known-good data. */
class WhitelistEngine {
    private val snapshots = linkedMapOf<String, WhitelistSnapshot>()

    fun isValidSnapshot(snapshot: WhitelistSnapshot): Boolean {
        if (!SOURCE_ID_PATTERN.matches(snapshot.sourceId) ||
            snapshot.revision.isBlank() || snapshot.revision.length > 128 ||
            !CONTENT_SHA256_PATTERN.matches(snapshot.contentSha256) ||
            snapshot.rules.isEmpty()
        ) return false

        val ruleKeys = HashSet<Pair<WhitelistRuleType, String>>(snapshot.rules.size)
        for (rule in snapshot.rules) {
            if (rule.sourceId != snapshot.sourceId || rule.sourceTier != snapshot.sourceTier ||
                rule.purpose != snapshot.purpose || rule.reason.length > 240 ||
                WhitelistNormalizer.normalize(WhitelistManifestEntry(rule.type, rule.value, rule.reason)) != rule.value ||
                !ruleKeys.add(rule.type to rule.value)
            ) return false
        }
        return true
    }

    companion object {
        private val SOURCE_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
        private val CONTENT_SHA256_PATTERN = Regex("^[a-fA-F0-9]{64}$")
    }

    @Synchronized
    fun install(snapshot: WhitelistSnapshot): Boolean {
        if (!isValidSnapshot(snapshot)) return false
        val previous = snapshots[snapshot.sourceId]
        if (previous != null && snapshot.sourceTier != previous.sourceTier) return false
        if (previous != null && snapshot.purpose != previous.purpose) return false
        if (previous != null && snapshot.revision == previous.revision &&
            snapshot.contentSha256 == previous.contentSha256) return false
        if (previous != null && snapshot.loadedAtEpochMs < previous.loadedAtEpochMs) return false
        snapshots[snapshot.sourceId] = snapshot.copy(rules = snapshot.rules.toList())
        return true
    }

    @Synchronized
    fun snapshot(sourceId: String): WhitelistSnapshot? = snapshots[sourceId]

    @Synchronized
    fun allRules(): List<WhitelistRule> = snapshots.values.flatMap { it.rules }

    /** Only explicitly classified direct-bypass data can ever enter the bypass route set. */
    @Synchronized
    fun routingRules(includeCommunity: Boolean = false): List<WhitelistRule> =
        snapshots.values.flatMap { it.rules }.filter {
            it.purpose == WhitelistPurpose.DIRECT_BYPASS &&
                (it.sourceTier != WhitelistSourceTier.COMMUNITY || includeCommunity)
        }

    /** Read-only view for previews and diagnostics; callers must still honor the purpose. */
    @Synchronized
    fun rulesForPurpose(purpose: WhitelistPurpose): List<WhitelistRule> =
        snapshots.values.flatMap { it.rules }.filter { it.purpose == purpose }

    @Synchronized
    fun remove(sourceId: String): Boolean = snapshots.remove(sourceId) != null

    @Synchronized
    fun clear() = snapshots.clear()
}

/** Reuses the bounded HTTPS transport boundary used by the VPN catalog. */
class WhitelistRepository(
    private val registry: WhitelistSourceRegistry,
    private val transport: VpnCatalogTransport = HttpsVpnCatalogTransport(),
) {
    fun load(sourceId: String, nowEpochMs: Long): WhitelistLoadResult = runCatching {
        val source = registry.get(sourceId) ?: throw IllegalArgumentException("Whitelist source is not registered.")
        require(source.enabled) { "Whitelist source is disabled." }
        val bytes = transport.get(source.manifestUrl, WhitelistManifestDecoder.MAX_MANIFEST_BYTES)
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        if (source.expectedSha256 != null && !digest.equals(source.expectedSha256, true)) {
            throw IllegalStateException("Whitelist manifest SHA-256 mismatch.")
        }
        val manifest = WhitelistManifestDecoder.decodeSourcePayload(text, source, digest).getOrElse { throw it }
        val validation = WhitelistValidator.validate(source, manifest)
        require(validation.isValid) { validation.rejected.take(5).joinToString("; ") }
        WhitelistSnapshot(
            sourceId = source.id,
            sourceTier = source.tier,
            revision = manifest.revision,
            contentSha256 = digest,
            loadedAtEpochMs = nowEpochMs,
            rules = validation.accepted,
            purpose = source.purpose,
        )
    }.fold(
        onSuccess = { WhitelistLoadResult(snapshot = it) },
        onFailure = { WhitelistLoadResult(error = it.message ?: "Whitelist source could not be loaded.") },
    )
}
