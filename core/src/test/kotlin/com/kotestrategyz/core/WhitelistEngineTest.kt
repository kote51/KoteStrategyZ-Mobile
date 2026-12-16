package com.kotestrategyz.core

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WhitelistEngineTest {
    private fun source(
        id: String = "community-feed",
        tier: WhitelistSourceTier = WhitelistSourceTier.COMMUNITY,
        enabled: Boolean = true,
        pin: String? = null,
        purpose: WhitelistPurpose = WhitelistPurpose.DIRECT_BYPASS,
    ) = WhitelistSource(
        id = id,
        name = "Community feed",
        manifestUrl = "https://example.org/whitelist.json",
        maintainer = "KSZ test fixture",
        license = "CC0-1.0",
        tier = tier,
        enabled = enabled,
        expectedSha256 = pin,
        purpose = purpose,
    )

    private fun manifest(
        sourceId: String = "community-feed",
        entries: String = """{"type":"DOMAIN","value":"Example.COM."},{"type":"IP_CIDR","value":"192.0.2.1/24"}""",
        revision: String = "r1",
    ) = """{"schemaVersion":1,"sourceId":"$sourceId","revision":"$revision","updatedAt":"2026-12-14","entries":[$entries]}"""

    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun registryRequiresProvenanceHttpsAndUniqueIds() {
        assertEquals(1, WhitelistSourceRegistry(listOf(source())).enabled().size)
        assertEquals(0, WhitelistSourceRegistry(listOf(source(enabled = false))).enabled().size)
        assertTrue(runCatching {
            WhitelistSourceRegistry(listOf(source(), source()))
        }.isFailure)
        assertTrue(runCatching {
            WhitelistSourceRegistry(listOf(source().copy(manifestUrl = "http://example.org/feed")))
        }.isFailure)
        assertTrue(runCatching {
            WhitelistSourceRegistry(listOf(source().copy(license = "")))
        }.isFailure)
    }

    @Test fun importsAmneziaJsonAndSkipsLocalReverseZones() {
        val src = source().copy(format = WhitelistSourceFormat.AMNEZIA_JSON)
        val payload = """[
            {"hostname":"example.ru","ip":""},
            {"hostname":"203.0.113.8/32","ip":""},
            {"hostname":"10.in-addr.arpa","ip":""},
            {"hostname":"printer.local","ip":""}
        ]"""
        val decoded = WhitelistManifestDecoder.decodeSourcePayload(payload, src, "digest").getOrThrow()
        assertEquals(2, decoded.entries.size)
        assertEquals(2, decoded.ignoredEntriesCount)
        val validated = WhitelistValidator.validate(src, decoded)
        assertTrue(validated.isValid)
        assertEquals(listOf(WhitelistRuleType.DOMAIN, WhitelistRuleType.IP_CIDR), validated.accepted.map { it.type })
    }

    @Test fun importsPlainDomainAndCidrFeedsWithComments() {
        val domainSource = source().copy(format = WhitelistSourceFormat.DOMAIN_TEXT)
        val domains = WhitelistManifestDecoder.decodeSourcePayload(
            "# domains\nExample.RU.\nsub.example.ru # note\n",
            domainSource,
            "rev-1",
        ).getOrThrow()
        assertEquals(listOf("Example.RU.", "sub.example.ru"), domains.entries.map { it.value })

        val cidrSource = source().copy(format = WhitelistSourceFormat.CIDR_TEXT)
        val cidrs = WhitelistManifestDecoder.decodeSourcePayload(
            "# networks\n192.0.2.0/24\n198.51.100.0/24 # sample\n",
            cidrSource,
            "rev-1",
        ).getOrThrow()
        assertEquals(2, cidrs.entries.size)
        assertTrue(WhitelistValidator.validate(cidrSource, cidrs).isValid)
    }

    @Test fun validatorRejectsAnEmptyFeedInsteadOfClearingActiveRules() {
        val src = source()
        val empty = WhitelistManifest(src.id, "r-empty", null, emptyList())
        val result = WhitelistValidator.validate(src, empty)
        assertFalse(result.isValid)
        assertTrue(result.accepted.isEmpty())
    }

    @Test fun decoderRejectsMalformedSchemaAndOversizedManifest() {
        assertTrue(WhitelistManifestDecoder.decode("{").isFailure)
        assertTrue(WhitelistManifestDecoder.decode("""{"schemaVersion":2}""").isFailure)
        assertTrue(WhitelistManifestDecoder.decode(" ".repeat(WhitelistManifestDecoder.MAX_MANIFEST_BYTES + 1)).isFailure)
    }

    @Test fun normalizesDomainsAndCanonicalizesIpv4Cidr() {
        assertEquals("example.com", WhitelistNormalizer.normalizeDomain(" Example.COM. "))
        assertEquals("192.0.2.0/24", WhitelistNormalizer.normalizeCidr("192.0.2.1/24"))
        assertEquals("2001:db8:0:0:0:0:0:0/32", WhitelistNormalizer.normalizeCidr("2001:db8::1/32"))
    }

    @Test fun rejectsUnsafeDomainsAndMalformedCidrs() {
        listOf("not a domain", "*.example.com", "example..com", "https://example.com", "127.0.0.1")
            .forEach { assertNull(WhitelistNormalizer.normalizeDomain(it), it) }
        listOf("999.1.1.1/24", "192.0.2.1/33", "192.0.2.1", "example.com/24", "2001:db8::1/129", "0.0.0.0/0", "::/0")
            .forEach { assertNull(WhitelistNormalizer.normalizeCidr(it), it) }
    }

    @Test fun validatorRejectsWholeManifestOnInvalidOrDuplicateRules() {
        val src = source()
        val decoded = WhitelistManifestDecoder.decode(manifest(entries =
            """{"type":"DOMAIN","value":"example.com"},{"type":"DOMAIN","value":"EXAMPLE.COM."}"""
        )).getOrThrow()
        val result = WhitelistValidator.validate(src, decoded)
        assertFalse(result.isValid)
        assertTrue(result.accepted.isEmpty())
        assertEquals(1, result.rejected.size)
    }

    @Test fun rejectsManifestFromDifferentSource() {
        val result = WhitelistValidator.validate(
            source(),
            WhitelistManifestDecoder.decode(manifest(sourceId = "other")).getOrThrow(),
        )
        assertFalse(result.isValid)
        assertTrue(result.accepted.isEmpty())
    }

    @Test fun repositoryVerifiesDigestAndReturnsTieredSnapshot() {
        val body = manifest().toByteArray()
        val src = source(tier = WhitelistSourceTier.KSZ_VERIFIED, pin = digest(body))
        val repository = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> body },
        )
        val result = repository.load(src.id, 1234)
        assertTrue(result.isSuccess, result.error.orEmpty())
        assertEquals(WhitelistSourceTier.KSZ_VERIFIED, result.snapshot?.sourceTier)
        assertEquals(2, result.snapshot?.rules?.size)
        assertEquals("192.0.2.0/24", result.snapshot?.rules?.last()?.value)
    }

    @Test fun repositoryRejectsDigestMismatchAndDisabledSources() {
        val body = manifest().toByteArray()
        val pinned = source(pin = "0".repeat(64))
        val mismatch = WhitelistRepository(
            WhitelistSourceRegistry(listOf(pinned)),
            VpnCatalogTransport { _, _ -> body },
        ).load(pinned.id, 1234)
        assertFalse(mismatch.isSuccess)
        assertTrue(mismatch.error.orEmpty().contains("SHA-256"))

        val disabled = source(enabled = false)
        val notLoaded = WhitelistRepository(
            WhitelistSourceRegistry(listOf(disabled)),
            VpnCatalogTransport { _, _ -> error("must not request disabled source") },
        ).load(disabled.id, 1234)
        assertFalse(notLoaded.isSuccess)
    }

    @Test fun engineKeepsLastKnownGoodSnapshotWhenNewLoadFails() {
        val bytes = manifest().toByteArray()
        val src = source()
        val loaded = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> bytes },
        ).load(src.id, 1000).snapshot
        assertNotNull(loaded)
        val engine = WhitelistEngine()
        assertTrue(engine.install(loaded))

        val failedUpdate = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> error("temporary source outage") },
        ).load(src.id, 2000)
        assertFalse(failedUpdate.isSuccess)
        assertEquals("r1", engine.snapshot(src.id)?.revision)
        assertEquals(2, engine.allRules().size)
        assertFalse(engine.install(loaded.copy(loadedAtEpochMs = 500)))
        assertEquals("r1", engine.snapshot(src.id)?.revision)
    }

    @Test fun communityRulesAreNotUsedForRoutingUntilOptedIn() {
        val body = manifest().toByteArray()
        val src = source(tier = WhitelistSourceTier.COMMUNITY)
        val snapshot = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> body },
        ).load(src.id, 1000).snapshot
        assertNotNull(snapshot)
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot))
        assertEquals(2, engine.allRules().size)
        assertTrue(engine.routingRules().isEmpty())
        assertEquals(2, engine.routingRules(includeCommunity = true).size)
    }


    @Test fun unclassifiedAllowOnlyAndDpiBlocklistFeedsNeverEnterBypassRoutes() {
        val body = manifest().toByteArray()
        val purposes = listOf(
            WhitelistPurpose.UNCLASSIFIED,
            WhitelistPurpose.ALLOW_ONLY,
            WhitelistPurpose.DPI_BLOCKLIST,
        )
        purposes.forEachIndexed { index, purpose ->
            val src = source(id = "purpose-$index", purpose = purpose)
            val payload = manifest(sourceId = src.id).toByteArray()
            val snapshot = WhitelistRepository(
                WhitelistSourceRegistry(listOf(src)),
                VpnCatalogTransport { _, _ -> payload },
            ).load(src.id, 1000).snapshot
            assertNotNull(snapshot)
            assertEquals(purpose, snapshot.purpose)
            assertTrue(snapshot.rules.all { it.purpose == purpose })
            val engine = WhitelistEngine()
            assertTrue(engine.install(snapshot))
            assertTrue(engine.routingRules(includeCommunity = true).isEmpty(), "$purpose must not be a bypass route")
            assertEquals(2, engine.rulesForPurpose(purpose).size)
        }
    }

    @Test fun onlyExplicitDirectBypassPurposeCanEnterRouting() {
        val src = source(purpose = WhitelistPurpose.DIRECT_BYPASS)
        val payload = manifest().toByteArray()
        val snapshot = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> payload },
        ).load(src.id, 1000).snapshot
        assertNotNull(snapshot)
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot))
        assertEquals(0, engine.routingRules().size, "Community feeds still require opt-in")
        assertEquals(2, engine.routingRules(includeCommunity = true).size)
    }

    @Test fun sourceTierCannotBePromotedByReplacingItsSnapshot() {
        val snapshot = WhitelistSnapshot(
            sourceId = "community-feed",
            sourceTier = WhitelistSourceTier.COMMUNITY,
            revision = "r1",
            contentSha256 = "a".repeat(64),
            loadedAtEpochMs = 1000,
            rules = listOf(WhitelistRule(
                WhitelistRuleType.DOMAIN, "example.com", "community-feed",
                WhitelistSourceTier.COMMUNITY, "",
            )),
        )
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot))
        assertFalse(engine.install(snapshot.copy(sourceTier = WhitelistSourceTier.KSZ_VERIFIED, revision = "r2")))
        assertEquals(WhitelistSourceTier.COMMUNITY, engine.snapshot(snapshot.sourceId)?.sourceTier)
    }


    @Test fun sourcePurposeCannotBeChangedByReplacingItsSnapshot() {
        val src = source(purpose = WhitelistPurpose.UNCLASSIFIED)
        val payload = manifest().toByteArray()
        val snapshot = WhitelistRepository(
            WhitelistSourceRegistry(listOf(src)),
            VpnCatalogTransport { _, _ -> payload },
        ).load(src.id, 1000).snapshot
        assertNotNull(snapshot)
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot))
        val promoted = snapshot.copy(
            revision = "r2",
            loadedAtEpochMs = 2000,
            purpose = WhitelistPurpose.DIRECT_BYPASS,
            rules = snapshot.rules.map { it.copy(purpose = WhitelistPurpose.DIRECT_BYPASS) },
        )
        assertFalse(engine.install(promoted))
        assertEquals(WhitelistPurpose.UNCLASSIFIED, engine.snapshot(src.id)?.purpose)
    }

    @Test fun engineRejectsExactDuplicateSnapshotAndCanRemoveSource() {
        val snapshot = WhitelistSnapshot(
            sourceId = "community-feed",
            sourceTier = WhitelistSourceTier.COMMUNITY,
            revision = "r1",
            contentSha256 = "a".repeat(64),
            loadedAtEpochMs = 1000,
            rules = listOf(WhitelistRule(
                WhitelistRuleType.DOMAIN, "example.com", "community-feed",
                WhitelistSourceTier.COMMUNITY, "",
            )),
        )
        val engine = WhitelistEngine()
        assertTrue(engine.install(snapshot))
        assertFalse(engine.install(snapshot))
        assertTrue(engine.remove(snapshot.sourceId))
        assertNull(engine.snapshot(snapshot.sourceId))
    }
    @Test fun engineSnapshotValidationRejectsDuplicateRulesWithoutIntermediateCollections() {
        val validRule = WhitelistRule(
            WhitelistRuleType.DOMAIN, "example.com", "community-feed",
            WhitelistSourceTier.COMMUNITY, "",
        )
        val snapshot = WhitelistSnapshot(
            sourceId = "community-feed",
            sourceTier = WhitelistSourceTier.COMMUNITY,
            revision = "r1",
            contentSha256 = "a".repeat(64),
            loadedAtEpochMs = 1000,
            rules = listOf(validRule),
        )
        val engine = WhitelistEngine()
        assertTrue(engine.isValidSnapshot(snapshot))
        assertFalse(engine.isValidSnapshot(snapshot.copy(rules = listOf(validRule, validRule))))
    }


}
