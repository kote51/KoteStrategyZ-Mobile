package com.kotestrategyz.core

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VpnCatalogRepositoryTest {
    private val validConfig = """
        [Interface]
        PrivateKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
        Address = 10.0.0.2/32
        [Peer]
        PublicKey = AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
        AllowedIPs = 0.0.0.0/0
        Endpoint = vpn.example.org:51820
    """.trimIndent()

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun entry(config: String = validConfig, protocol: VpnProtocol = VpnProtocol.WIREGUARD) =
        VpnCatalogEntry(
            id = "wg-test", name = "Test", protocol = protocol,
            configUrl = "https://example.org/client.conf",
            repositoryUrl = "https://github.com/example/vpn",
            maintainer = "Test", license = "MIT", sha256 = digest(config),
        )

    @Test fun downloadsOnlyWhenDigestMatchesAndConfigParses() {
        val config = validConfig
        val repository = VpnCatalogRepository { _, _ -> config.toByteArray() }
        val result = repository.download(entry(config))
        assertTrue(result.isSuccess, result.error.orEmpty())
        assertEquals(config, result.configText)
        assertNotNull(result.summary)
    }

    @Test fun rejectsDigestMismatch() {
        val repository = VpnCatalogRepository { _, _ -> validConfig.toByteArray() }
        val result = repository.download(entry().copy(sha256 = "b".repeat(64)))
        assertFalse(result.isSuccess)
        assertTrue(result.error.orEmpty().contains("SHA-256"))
    }

    @Test fun rejectsProtocolMismatchAndUnparseableConfig() {
        val repository = VpnCatalogRepository { _, _ -> validConfig.toByteArray() }
        assertFalse(repository.download(entry(protocol = VpnProtocol.AMNEZIA_WG)).isSuccess)
        val bad = VpnCatalogRepository { _, _ -> "not a VPN config".toByteArray() }
        assertFalse(bad.download(entry()).isSuccess)
    }

    @Test fun loadsValidatedManifestFromTransport() {
        val manifest = """
          {"schemaVersion":1,"entries":[{
            "id":"wg-test","name":"Test","protocol":"WG",
            "configUrl":"https://example.org/client.conf",
            "repositoryUrl":"https://github.com/example/vpn",
            "maintainer":"Test","license":"MIT","sha256":"${"a".repeat(64)}"
          }]}
        """.trimIndent()
        val repository = VpnCatalogRepository { _, _ -> manifest.toByteArray() }
        val result = repository.load(VpnCatalogSource("test", "Test source", "https://example.org/index.json", "Test", "MIT"))
        assertTrue(result.isSuccess, result.error.orEmpty())
        assertEquals(1, result.entries.size)
    }

    @Test fun rejectsInsecureSourceBeforeTransport() {
        var requested = false
        val repository = VpnCatalogRepository { _, _ -> requested = true; byteArrayOf() }
        val result = repository.load(VpnCatalogSource("test", "Test", "http://example.org/index.json", "Test", "MIT"))
        assertFalse(result.isSuccess)
        assertFalse(requested)
    }
}
