package com.kotestrategyz.core

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeoCatalogRepositoryTest {
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    private class MemoryStore : GeoCatalogSnapshotStore {
        var value: StoredGeoCatalog? = null
        var failWrites: Boolean = false

        override fun load(): StoredGeoCatalog? = value?.copy(
            payloadBytes = value!!.payloadBytes.copyOf(),
            detachedSignature = value!!.detachedSignature.copyOf(),
        )

        override fun writeAtomically(snapshot: StoredGeoCatalog) {
            check(!failWrites) { "TEST_STORAGE_FAILURE" }
            value = snapshot.copy(
                payloadBytes = snapshot.payloadBytes.copyOf(),
                detachedSignature = snapshot.detachedSignature.copyOf(),
            )
        }
    }

    private fun payload(revision: Long, serviceRoute: String = "AMNEZIA_WG"): ByteArray =
        """
        {
          "revision":"$revision",
          "geo_ip":[{"cidr":"203.0.113.0/24","country":"RU","priority":10}],
          "geo_site":[{"tag":"ru-media","domain":"example.ru","match_type":"DOMAIN","priority":5,"country":"RU"}],
          "route_policy":{
            "direct_countries":{"RU":true},
            "country_overrides":{},
            "geosite_overrides":{"ru-media":"DIRECT"},
            "service_overrides":{"YOUTUBE":"$serviceRoute"},
            "unknown_route":"AMNEZIA_WG"
          }
        }
        """.trimIndent().toByteArray(Charsets.UTF_8)

    private fun sign(bytes: ByteArray): ByteArray = Signature.getInstance("SHA256withRSA").run {
        initSign(keyPair.private)
        update("KSZ-GEO-CATALOG-V1\n".toByteArray(Charsets.US_ASCII))
        update(bytes)
        sign()
    }

    private fun repository(store: MemoryStore = MemoryStore()) =
        GeoCatalogRepository(keyPair.public, store) to store

    @Test
    fun validSignedCatalogIsVerifiedParsedAndPersisted() {
        val (repository, store) = repository()
        val bytes = payload(7)
        val result = repository.install(bytes, sign(bytes))

        val installed = assertIs<GeoCatalogInstallResult.Installed>(result).catalog
        assertEquals(7L, installed.revision)
        assertEquals(1, installed.geoIpRecords.size)
        assertEquals(1, installed.geoSiteRecords.size)
        assertEquals(64, installed.payloadSha256.length)
        assertNotNull(store.value)
        assertEquals(7L, store.value!!.revision)
        assertTrue(store.value!!.payloadBytes.contentEquals(bytes))
    }

    @Test
    fun tamperedPayloadIsRejectedBeforeStorageChanges() {
        val (repository, store) = repository()
        val bytes = payload(8)
        val signature = sign(bytes)
        val tampered = bytes.copyOf().also { it[it.lastIndex] = ' '.code.toByte() }

        val result = repository.install(tampered, signature)

        assertEquals("GEO_SIGNATURE_INVALID", assertIs<GeoCatalogInstallResult.Rejected>(result).reasonCode)
        assertNull(store.value)
    }

    @Test
    fun malformedButCorrectlySignedJsonIsRejectedWithoutPersistence() {
        val (repository, store) = repository()
        val malformed = "{not-json}".toByteArray(Charsets.UTF_8)

        val result = repository.install(malformed, sign(malformed))

        assertIs<GeoCatalogInstallResult.Rejected>(result)
        assertNull(store.value)
    }

    @Test
    fun olderOrSameRevisionCannotReplaceLastKnownGoodSnapshot() {
        val (repository, store) = repository()
        val revisionTen = payload(10)
        assertIs<GeoCatalogInstallResult.Installed>(repository.install(revisionTen, sign(revisionTen)))

        val revisionNine = payload(9)
        val rollback = repository.install(revisionNine, sign(revisionNine))
        val duplicate = repository.install(revisionTen, sign(revisionTen))

        assertEquals("GEO_REVISION_ROLLBACK", assertIs<GeoCatalogInstallResult.Rejected>(rollback).reasonCode)
        assertEquals("GEO_REVISION_ROLLBACK", assertIs<GeoCatalogInstallResult.Rejected>(duplicate).reasonCode)
        assertEquals(10L, store.value!!.revision)
        assertTrue(store.value!!.payloadBytes.contentEquals(revisionTen))
    }

    @Test
    fun corruptedPersistedSnapshotIsNotTrustedForRollbackOrReuse() {
        val (repository, store) = repository()
        val trusted = payload(12)
        assertIs<GeoCatalogInstallResult.Installed>(repository.install(trusted, sign(trusted)))
        store.value = store.value!!.copy(payloadBytes = store.value!!.payloadBytes.copyOf().also {
            it[it.lastIndex] = ' '.code.toByte()
        })

        assertNull(repository.current())
        val older = payload(1)
        val result = repository.install(older, sign(older))

        assertEquals(
            "GEO_STORED_SNAPSHOT_INVALID",
            assertIs<GeoCatalogInstallResult.Rejected>(result).reasonCode,
        )
        assertEquals(12L, store.value!!.revision)
    }

    @Test
    fun storageFailureDoesNotPublishCandidateAsInstalled() {
        val (repository, store) = repository()
        val initial = payload(1)
        assertIs<GeoCatalogInstallResult.Installed>(repository.install(initial, sign(initial)))
        store.failWrites = true
        val candidate = payload(2)

        val result = repository.install(candidate, sign(candidate))

        assertEquals("GEO_STORAGE_WRITE_FAILED", assertIs<GeoCatalogInstallResult.Rejected>(result).reasonCode)
        assertEquals(1L, store.value!!.revision)
        assertTrue(store.value!!.payloadBytes.contentEquals(initial))
    }

    @Test
    fun signedServiceOverridesAreConvertedToTypedPolicyAndApplied() {
        val (repository, _) = repository()
        val bytes = payload(3, serviceRoute = "BLOCK")
        val installed = assertIs<GeoCatalogInstallResult.Installed>(repository.install(bytes, sign(bytes))).catalog

        assertEquals(DestinationRoute.BLOCK, installed.routePolicy.serviceOverrides[ServiceId.YOUTUBE])
        val policy = DestinationRoutePolicy(
            directCountries = installed.routePolicy.directCountries,
            countryOverrides = installed.routePolicy.countryOverrides,
            geoSiteOverrides = installed.routePolicy.geoSiteOverrides,
            serviceOverrides = installed.routePolicy.serviceOverrides,
            unknownRoute = installed.routePolicy.unknownRoute,
        )
        val geo = GeoClassification("RU", setOf("ru-media"), null, listOf("example.ru"), true)
        val decision = policy.decide(geo, service = ServiceId.YOUTUBE)

        assertEquals(DestinationRoute.BLOCK, decision.route)
        assertEquals(DestinationRouteReason.SERVICE_OVERRIDE, decision.reason)
    }

    @Test
    fun unknownServiceIdIsRejected() {
        val (repository, store) = repository()
        val bytes = payload(4).toString(Charsets.UTF_8)
            .replace("\"YOUTUBE\"", "\"NOT_A_SERVICE\"")
            .toByteArray(Charsets.UTF_8)

        val result = repository.install(bytes, sign(bytes))

        assertEquals("GEO_SERVICE_ID_INVALID", assertIs<GeoCatalogInstallResult.Rejected>(result).reasonCode)
        assertNull(store.value)
    }

    @Test
    fun missingTrustAnchorFailsClosed() {
        val bytes = payload(5)
        val repository = GeoCatalogRepository(null, MemoryStore())

        val result = repository.install(bytes, sign(bytes))

        assertEquals("GEO_SIGNATURE_INVALID", assertIs<GeoCatalogInstallResult.Rejected>(result).reasonCode)
    }
}
