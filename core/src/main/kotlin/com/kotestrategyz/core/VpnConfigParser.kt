package com.kotestrategyz.core

import java.util.Base64

enum class VpnProtocol { WIREGUARD, AMNEZIA_WG }

data class VpnConfigSummary(
    val protocol: VpnProtocol,
    val addresses: List<String>,
    val dnsServers: List<String>,
    val mtu: Int?,
    val peerCount: Int,
    val endpoints: List<String>,
    val allowedIps: List<String>,
    val hasPrivateKey: Boolean,
    val amneziaParameters: Set<String>,
    val warnings: List<String>,
)

data class VpnConfigParseResult(val summary: VpnConfigSummary?, val errors: List<String>, val warnings: List<String>) {
    val isValid: Boolean get() = summary != null && errors.isEmpty()
}

/** Secret-safe metadata parser. It never returns key material or executes wg-quick hooks. */
object VpnConfigParser {
    private data class Section(val name: String, val values: LinkedHashMap<String, String> = linkedMapOf())
    private val repeatableKeys = setOf("Address", "DNS", "AllowedIPs")
    private val amneziaKeys = buildSet {
        addAll(listOf("Jc", "Jmin", "Jmax"))
        (1..4).forEach { add("S$it"); add("H$it") }
        (1..5).forEach { add("I$it") }
    }
    private val interfaceKeys = setOf("PrivateKey", "Address", "DNS", "MTU", "ListenPort", "FwMark", "Table", "SaveConfig")
    private val peerKeys = setOf("PublicKey", "PresharedKey", "AllowedIPs", "Endpoint", "PersistentKeepalive")

    fun parse(config: String): VpnConfigParseResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val sections = mutableListOf<Section>()
        var current: Section? = null
        config.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, original ->
            val lineNo = index + 1
            val uncommented = original.substringBefore('#').trim()
            // wg-quick uses '#' for comments. A leading ';' is tolerated as a
            // whole-line comment, but semicolons inside Amnezia I* values are data.
            if (uncommented.isEmpty() || uncommented.startsWith(';')) return@forEachIndexed
            val line = uncommented
            if (line.startsWith("[") && line.endsWith("]")) {
                val name = line.substring(1, line.length - 1).trim()
                if (!name.equals("Interface", true) && !name.equals("Peer", true)) {
                    errors += "Line $lineNo: unsupported section."
                    current = null
                } else {
                    current = Section(if (name.equals("Interface", true)) "Interface" else "Peer")
                    sections += current!!
                }
                return@forEachIndexed
            }
            val section = current
            if (section == null) {
                errors += "Line $lineNo: setting outside a supported section."
                return@forEachIndexed
            }
            val separator = line.indexOf('=')
            if (separator <= 0) {
                errors += "Line $lineNo: expected Key = Value."
                return@forEachIndexed
            }
            val key = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim()
            if (key.isEmpty() || value.isEmpty()) {
                errors += "Line $lineNo: empty key or value."
                return@forEachIndexed
            }
            val previous = section.values[key]
            if (previous == null) section.values[key] = value
            else if (key in repeatableKeys) section.values[key] = "$previous, $value"
            else errors += "Line $lineNo: duplicate $key directive."
        }

        val interfaces = sections.filter { it.name == "Interface" }
        val peers = sections.filter { it.name == "Peer" }
        if (interfaces.size != 1) errors += "Exactly one [Interface] section is required."
        if (peers.isEmpty()) errors += "At least one [Peer] section is required."
        val iface = interfaces.singleOrNull()
        if (iface != null) {
            if (iface.values["PrivateKey"]?.let(::isValidKey) != true) errors += "[Interface] PrivateKey must be a valid 32-byte Base64 key."
            val addresses = splitList(iface.values["Address"]).map(::normalizeInterfaceAddress)
            if (addresses.isEmpty() || addresses.any { !isCidr(it) }) errors += "[Interface] Address must contain valid CIDR entries."
            iface.values.keys.filter { it !in interfaceKeys }.forEach { warnings += "Unsupported [Interface] directive '$it' will be ignored." }
            if ("MTU" in iface.values) {
                val mtu = iface.values["MTU"]?.toIntOrNull()
                if (mtu == null || mtu !in 576..9000) errors += "[Interface] MTU must be an integer between 576 and 9000."
            }
        }

        val endpoints = mutableListOf<String>()
        val allowedIps = mutableListOf<String>()
        peers.forEachIndexed { index, peer ->
            val label = "[Peer ${index + 1}]"
            if (peer.values["PublicKey"]?.let(::isValidKey) != true) errors += "$label PublicKey must be a valid 32-byte Base64 key."
            peer.values["PresharedKey"]?.let { if (!isValidKey(it)) errors += "$label PresharedKey must be a valid 32-byte Base64 key." }
            val allowed = splitList(peer.values["AllowedIPs"])
            if (allowed.isEmpty() || allowed.any { !isCidr(it) }) errors += "$label AllowedIPs must contain valid CIDR entries." else allowedIps += allowed
            peer.values["Endpoint"]?.let { if (!isEndpoint(it)) errors += "$label Endpoint must be host:port or [IPv6]:port." else endpoints += it }
            if ("PersistentKeepalive" in peer.values) {
                val rawKeepalive = peer.values["PersistentKeepalive"]
                val keepalive = if (rawKeepalive.equals("off", true)) 0 else rawKeepalive?.toIntOrNull()
                if (keepalive == null || keepalive !in 0..65535) errors += "$label PersistentKeepalive must be 'off' or an integer from 0 to 65535."
            }
            peer.values.keys.filter { it !in peerKeys && it !in amneziaKeys }.forEach { warnings += "Unsupported $label directive '$it' will be ignored." }
        }

        val awgParameters = sections.flatMap { it.values.keys }.filter { it in amneziaKeys }.toSet()
        sections.forEach { section ->
            section.values.filterKeys { it in amneziaKeys }.forEach { (key, value) ->
                when {
                    key.startsWith("I") -> if (value.isBlank()) errors += "AmneziaWG $key must not be empty."
                    key.startsWith("H") -> if (!isUInt32OrRange(value)) errors += "AmneziaWG $key must be an unsigned 32-bit value or range."
                    else -> if (value.toIntOrNull() == null) errors += "AmneziaWG $key must be an integer."
                }
            }
        }
        if (errors.isNotEmpty() || iface == null) return VpnConfigParseResult(null, errors.distinct(), warnings.distinct())
        val summary = VpnConfigSummary(
            protocol = if (awgParameters.isEmpty()) VpnProtocol.WIREGUARD else VpnProtocol.AMNEZIA_WG,
            addresses = splitList(iface.values["Address"]).map(::normalizeInterfaceAddress),
            dnsServers = splitList(iface.values["DNS"]),
            mtu = iface.values["MTU"]?.toIntOrNull(),
            peerCount = peers.size,
            endpoints = endpoints,
            allowedIps = allowedIps,
            hasPrivateKey = true,
            amneziaParameters = awgParameters,
            warnings = warnings.distinct(),
        )
        return VpnConfigParseResult(summary, emptyList(), warnings.distinct())
    }

    private fun isUInt32OrRange(value: String): Boolean {
        val parts = value.split('-')
        if (parts.size !in 1..2) return false
        return parts.all { part ->
            part.isNotEmpty() && part.all(Char::isDigit) &&
                part.toLongOrNull()?.let { it in 0L..4_294_967_295L } == true
        } && (parts.size == 1 || parts[0].toLong() <= parts[1].toLong())
    }

    private fun splitList(value: String?): List<String> = value?.split(',')?.map(String::trim)?.filter(String::isNotEmpty).orEmpty()
    private fun isValidKey(value: String): Boolean = try { Base64.getDecoder().decode(value).size == 32 } catch (_: IllegalArgumentException) { false }

    // WireGuard/AmneziaWG profiles may export interface host addresses without a prefix.
    // Treat a bare interface address as a host route, preserving explicit prefixes.
    private fun normalizeInterfaceAddress(value: String): String {
        if ('/' in value) return value
        return if (':' in value) "$value/128" else "$value/32"
    }

    private fun isCidr(value: String): Boolean {
        val parts = value.split('/')
        if (parts.size != 2) return false
        val prefix = parts[1].toIntOrNull() ?: return false
        val address = parts[0]
        return if (':' in address) prefix in 0..128 && address.matches(Regex("[0-9a-fA-F:.]+"))
        else prefix in 0..32 && address.split('.').let { octets ->
            octets.size == 4 && octets.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }
        }
    }

    private fun isEndpoint(value: String): Boolean {
        val ipv6 = Regex("^\\[([0-9a-fA-F:]+)]:(\\d{1,5})$")
        val host = Regex("^([A-Za-z0-9._-]+):(\\d{1,5})$")
        val match = ipv6.matchEntire(value) ?: host.matchEntire(value) ?: return false
        val port = match.groupValues[2].toIntOrNull() ?: return false
        return port in 1..65535
    }
}
