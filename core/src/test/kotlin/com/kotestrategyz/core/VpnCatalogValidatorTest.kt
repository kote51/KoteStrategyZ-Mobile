package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VpnCatalogValidatorTest {
    private fun entry(
        id: String = "wg-eu-01",
        configUrl: String = "https://raw.githubusercontent.com/example/vpn/main/client.conf",
        sha256: String? = "a".repeat(64),
    ) = VpnCatalogEntry(
        id = id,
        name = "Example WireGuard",
        protocol = VpnProtocol.WIREGUARD,
        configUrl = configUrl,
        repositoryUrl = "https://github.com/example/vpn",
        maintainer = "Example Maintainer",
        license = "MIT",
        revision = "0123456789abcdef",
        sha256 = sha256,
    )

    @Test fun acceptsHttpsEntryWithDigestAndProvenance() {
        val result = VpnCatalogValidator.validate(listOf(entry()))
        assertTrue(result.isValid, result.rejected.joinToString())
        assertEquals(1, result.accepted.size)
    }

    @Test fun rejectsHttpAndCredentialBearingUrls() {
        val result = VpnCatalogValidator.validate(
            listOf(
                entry(id = "plain-http", configUrl = "http://example.org/client.conf"),
                entry(id = "userinfo", configUrl = "https://user:pass@example.org/client.conf"),
            )
        )
        assertEquals(0, result.accepted.size)
        assertEquals(2, result.rejected.size)
    }

    @Test fun rejectsMalformedDigestAndDuplicateIds() {
        val result = VpnCatalogValidator.validate(
            listOf(entry(sha256 = "not-a-hash"), entry())
        )
        assertFalse(result.isValid)
        assertTrue(result.rejected.any { "SHA-256" in it })
        assertTrue(result.rejected.any { "duplicate id" in it })
    }

    @Test fun updatesAlwaysRequireExplicitApproval() {
        val update = VpnCatalogUpdate("wg-eu-01", "a".repeat(64), "b".repeat(64), "new-revision")
        assertTrue(update.requiresUserApproval)
    }
}
