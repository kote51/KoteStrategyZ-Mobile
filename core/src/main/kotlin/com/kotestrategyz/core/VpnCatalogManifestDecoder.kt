package com.kotestrategyz.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class VpnCatalogManifestResult(
    val entries: List<VpnCatalogEntry>,
    val errors: List<String>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/**
 * Strict, bounded decoder for the remote catalog manifest.
 * It only reads metadata; it never fetches URLs or interprets remote data as code.
 */
object VpnCatalogManifestDecoder {
    const val MAX_MANIFEST_CHARS = 512 * 1024
    const val MAX_ENTRIES = 500
    private const val SUPPORTED_SCHEMA = 1

    fun decode(json: String): VpnCatalogManifestResult {
        if (json.length > MAX_MANIFEST_CHARS) {
            return VpnCatalogManifestResult(emptyList(), listOf("Manifest exceeds the size limit."))
        }

        val root = try {
            JsonParser.parseString(json)
        } catch (_: Exception) {
            return VpnCatalogManifestResult(emptyList(), listOf("Manifest is not valid JSON."))
        }
        if (!root.isJsonObject) {
            return VpnCatalogManifestResult(emptyList(), listOf("Manifest root must be an object."))
        }

        val obj = root.asJsonObject
        val schema = obj.intValue("schemaVersion")
            ?: return VpnCatalogManifestResult(emptyList(), listOf("Missing or invalid schemaVersion."))
        if (schema != SUPPORTED_SCHEMA) {
            return VpnCatalogManifestResult(emptyList(), listOf("Unsupported manifest schema version."))
        }
        val array = obj.get("entries")
        if (array == null || !array.isJsonArray) {
            return VpnCatalogManifestResult(emptyList(), listOf("Manifest entries must be an array."))
        }
        if (array.asJsonArray.size() > MAX_ENTRIES) {
            return VpnCatalogManifestResult(emptyList(), listOf("Manifest contains too many entries."))
        }

        val parsed = mutableListOf<VpnCatalogEntry>()
        val errors = mutableListOf<String>()
        array.asJsonArray.forEachIndexed { index, element ->
            val label = "Entry ${index + 1}"
            if (!element.isJsonObject) {
                errors += "$label must be an object."
                return@forEachIndexed
            }
            val item = element.asJsonObject
            val protocol = item.stringValue("protocol")?.let {
                when (it.uppercase()) {
                    "WIREGUARD", "WG" -> VpnProtocol.WIREGUARD
                    "AMNEZIA_WG", "AMNEZIAWG", "AWG" -> VpnProtocol.AMNEZIA_WG
                    else -> null
                }
            }
            if (protocol == null) {
                errors += "$label has an unsupported protocol."
                return@forEachIndexed
            }
            val required = listOf("id", "name", "configUrl", "repositoryUrl", "maintainer", "license")
            val missing = required.filter { item.stringValue(it) == null }
            if (missing.isNotEmpty()) {
                errors += "$label is missing required string fields."
                return@forEachIndexed
            }
            parsed += VpnCatalogEntry(
                id = item.stringValue("id")!!,
                name = item.stringValue("name")!!,
                protocol = protocol,
                configUrl = item.stringValue("configUrl")!!,
                repositoryUrl = item.stringValue("repositoryUrl")!!,
                maintainer = item.stringValue("maintainer")!!,
                license = item.stringValue("license")!!,
                revision = item.stringValue("revision"),
                sha256 = item.stringValue("sha256"),
                updatedAt = item.stringValue("updatedAt"),
                description = item.stringValue("description") ?: "",
            )
        }

        val validation = VpnCatalogValidator.validate(parsed)
        errors += validation.rejected
        return VpnCatalogManifestResult(validation.accepted, errors)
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
