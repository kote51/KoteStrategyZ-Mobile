package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VpnCatalogManifestDecoderTest {
    private fun manifest(entry: String = """
        {
          "id":"wg-eu",
          "name":"Example WG",
          "protocol":"WIREGUARD",
          "configUrl":"https://example.org/client.conf",
          "repositoryUrl":"https://github.com/example/vpn",
          "maintainer":"Example",
          "license":"MIT",
          "sha256":"${"a".repeat(64)}",
          "revision":"abc123"
        }
    """.trimIndent()) = """{"schemaVersion":1,"entries":[$entry]}"""

    @Test fun decodesValidWireGuardManifest() {
        val result = VpnCatalogManifestDecoder.decode(manifest())
        assertTrue(result.isValid, result.errors.joinToString())
        assertEquals(VpnProtocol.WIREGUARD, result.entries.single().protocol)
    }

    @Test fun decodesAmneziaWireGuardAlias() {
        val entry = manifest().replace("WIREGUARD", "AWG")
        val result = VpnCatalogManifestDecoder.decode(entry)
        assertTrue(result.isValid, result.errors.joinToString())
        assertEquals(VpnProtocol.AMNEZIA_WG, result.entries.single().protocol)
    }

    @Test fun rejectsUnsupportedSchemaAndMalformedJson() {
        assertFalse(VpnCatalogManifestDecoder.decode("""{"schemaVersion":2,"entries":[]}""").isValid)
        assertFalse(VpnCatalogManifestDecoder.decode("{").isValid)
    }

    @Test fun rejectsInvalidUrlsAndUnsupportedProtocols() {
        val invalidUrl = manifest().replace("https://example.org/client.conf", "http://example.org/client.conf")
        assertFalse(VpnCatalogManifestDecoder.decode(invalidUrl).isValid)
        val invalidProtocol = manifest().replace("WIREGUARD", "UNKNOWN")
        assertFalse(VpnCatalogManifestDecoder.decode(invalidProtocol).isValid)
    }

    @Test fun enforcesManifestSizeAndEntryCountLimits() {
        assertFalse(VpnCatalogManifestDecoder.decode(" ".repeat(VpnCatalogManifestDecoder.MAX_MANIFEST_CHARS + 1)).isValid)
        val tooMany = (1..(VpnCatalogManifestDecoder.MAX_ENTRIES + 1)).joinToString(",") { "{}" }
        assertFalse(VpnCatalogManifestDecoder.decode("""{"schemaVersion":1,"entries":[$tooMany]}""").isValid)
    }
}
