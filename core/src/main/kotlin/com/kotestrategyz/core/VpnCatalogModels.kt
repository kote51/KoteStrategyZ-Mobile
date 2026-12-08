package com.kotestrategyz.core

import java.net.URI

/** A user-approved, read-only source of VPN profile metadata. */
data class VpnCatalogSource(
    val id: String,
    val name: String,
    val manifestUrl: String,
    val maintainer: String,
    val license: String,
)

data class VpnCatalogEntry(
    val id: String,
    val name: String,
    val protocol: VpnProtocol,
    val configUrl: String,
    val repositoryUrl: String,
    val maintainer: String,
    val license: String,
    val revision: String? = null,
    val sha256: String? = null,
    val updatedAt: String? = null,
    val description: String = "",
)

data class VpnCatalogValidation(
    val accepted: List<VpnCatalogEntry>,
    val rejected: List<String>,
) {
    val isValid: Boolean get() = rejected.isEmpty()
}

/**
 * Validates catalog metadata before a caller fetches any configuration.
 * This class performs no network access and never interprets remote content as code.
 */
object VpnCatalogValidator {
    private val idPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val shaPattern = Regex("^[a-fA-F0-9]{64}$")

    fun validate(entries: List<VpnCatalogEntry>): VpnCatalogValidation {
        val accepted = mutableListOf<VpnCatalogEntry>()
        val rejected = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        entries.forEachIndexed { index, entry ->
            val label = "Entry ${index + 1}"
            val problems = mutableListOf<String>()
            if (!idPattern.matches(entry.id)) problems += "invalid id"
            if (!seen.add(entry.id)) problems += "duplicate id"
            if (entry.name.isBlank() || entry.name.length > 100) problems += "invalid display name"
            if (entry.maintainer.isBlank() || entry.maintainer.length > 100) problems += "missing maintainer"
            if (entry.license.isBlank() || entry.license.length > 80) problems += "missing license"
            if (!isHttpsUrl(entry.configUrl)) problems += "config URL must use HTTPS"
            if (!isHttpsUrl(entry.repositoryUrl)) problems += "repository URL must use HTTPS"
            if (entry.sha256 != null && !shaPattern.matches(entry.sha256)) problems += "invalid SHA-256"
            if (entry.revision != null && (entry.revision.isBlank() || entry.revision.length > 128)) problems += "invalid revision"
            if (entry.description.length > 500) problems += "description too long"

            if (problems.isEmpty()) accepted += entry
            else rejected += "$label: ${problems.joinToString()}"
        }
        return VpnCatalogValidation(accepted, rejected)
    }

    fun isHttpsUrl(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null &&
            uri.fragment == null
    } catch (_: Exception) {
        false
    }
}

/** Update is offered only when the remote content differs; it never replaces a profile silently. */
data class VpnCatalogUpdate(
    val profileId: String,
    val previousSha256: String?,
    val offeredSha256: String,
    val offeredRevision: String?,
) {
    val requiresUserApproval: Boolean = true
}
