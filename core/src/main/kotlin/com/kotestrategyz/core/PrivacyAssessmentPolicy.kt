package com.kotestrategyz.core

/** Connection path reported by a platform/network adapter. */
enum class PrivacyTransport {
    DIRECT,
    HTTPS_APPLICATION,
    WIREGUARD_VPN,
    AMNEZIA_WG_VPN,
    TLS_PROXY,
}

/** Conservative facts about what the local access network can normally observe. */
data class PrivacyAssessment(
    val transport: PrivacyTransport,
    val payloadProtectedFromAccessNetwork: Boolean,
    val accessNetworkSeesRemoteDestination: Boolean,
    val accessNetworkSeesTunnelEndpoint: Boolean,
    val notes: List<String>,
)

/**
 * Explanatory model only. This is not an anonymity score and does not claim to defeat
 * traffic analysis, endpoint tracking, account tracking or provider logging.
 * The caller must report the actually active transport, not the user's desired transport.
 */
object PrivacyAssessmentPolicy {
    fun assess(transport: PrivacyTransport): PrivacyAssessment = when (transport) {
        PrivacyTransport.DIRECT -> PrivacyAssessment(
            transport, false, true, false,
            listOf("The access network can observe destination IPs and traffic metadata.")
        )
        PrivacyTransport.HTTPS_APPLICATION -> PrivacyAssessment(
            transport, true, true, false,
            listOf("HTTPS protects application content in transit.", "The access network can still observe destination IPs and connection metadata; DNS and hostname visibility depend on resolver and TLS features.")
        )
        PrivacyTransport.WIREGUARD_VPN -> PrivacyAssessment(
            transport, true, false, true,
            listOf("The access network sees the VPN server endpoint and traffic metadata.", "The VPN provider may be able to observe destinations after traffic exits the tunnel.")
        )
        PrivacyTransport.AMNEZIA_WG_VPN -> PrivacyAssessment(
            transport, true, false, true,
            listOf("The access network sees the VPN server endpoint and traffic metadata; AmneziaWG obfuscation is not anonymity.", "The VPN provider may be able to observe destinations after traffic exits the tunnel.")
        )
        PrivacyTransport.TLS_PROXY -> PrivacyAssessment(
            transport, true, false, true,
            listOf("The access network sees the proxy endpoint and traffic metadata.", "The proxy operator may observe destination metadata; protection beyond the proxy depends on the application protocol.")
        )
    }
}