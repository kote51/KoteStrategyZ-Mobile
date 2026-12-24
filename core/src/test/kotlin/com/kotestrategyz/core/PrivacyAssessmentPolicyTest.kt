package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivacyAssessmentPolicyTest {
    @Test fun directConnectionExposesDestinationAndDoesNotHidePayload() {
        val result = PrivacyAssessmentPolicy.assess(PrivacyTransport.DIRECT)
        assertFalse(result.payloadProtectedFromAccessNetwork)
        assertTrue(result.accessNetworkSeesRemoteDestination)
        assertFalse(result.accessNetworkSeesTunnelEndpoint)
    }

    @Test fun httpsProtectsContentButDoesNotHideDestinationIp() {
        val result = PrivacyAssessmentPolicy.assess(PrivacyTransport.HTTPS_APPLICATION)
        assertTrue(result.payloadProtectedFromAccessNetwork)
        assertTrue(result.accessNetworkSeesRemoteDestination)
        assertFalse(result.accessNetworkSeesTunnelEndpoint)
    }

    @Test fun vpnHidesDestinationsFromAccessNetworkButExposesTunnelEndpoint() {
        listOf(PrivacyTransport.WIREGUARD_VPN, PrivacyTransport.AMNEZIA_WG_VPN).forEach {
            val result = PrivacyAssessmentPolicy.assess(it)
            assertTrue(result.payloadProtectedFromAccessNetwork)
            assertFalse(result.accessNetworkSeesRemoteDestination)
            assertTrue(result.accessNetworkSeesTunnelEndpoint)
            assertTrue(result.notes.any { note -> note.contains("provider") || note.contains("VPN") })
        }
    }

    @Test fun tlsProxyIsNotReportedAsAnonymity() {
        val result = PrivacyAssessmentPolicy.assess(PrivacyTransport.TLS_PROXY)
        assertTrue(result.payloadProtectedFromAccessNetwork)
        assertFalse(result.accessNetworkSeesRemoteDestination)
        assertTrue(result.accessNetworkSeesTunnelEndpoint)
        assertTrue(result.notes.any { it.contains("operator") })
    }

    @Test fun assessmentPreservesActualTransport() {
        assertEquals(PrivacyTransport.AMNEZIA_WG_VPN, PrivacyAssessmentPolicy.assess(PrivacyTransport.AMNEZIA_WG_VPN).transport)
    }
}