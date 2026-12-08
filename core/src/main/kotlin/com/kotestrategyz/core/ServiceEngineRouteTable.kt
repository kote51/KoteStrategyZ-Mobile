package com.kotestrategyz.core

/**
 * A loopback SOCKS endpoint owned by one isolated native engine instance.
 * The endpoint is published only after the engine lifecycle reaches RUNNING.
 */
data class ServiceEngineEndpoint(
    val service: ServiceId,
    val host: String,
    val port: Int,
    val profileId: String,
    val generation: Long,
) {
    init {
        require(host == "127.0.0.1" || host == "::1") {
            "Service engines must expose loopback-only SOCKS endpoints"
        }
        require(port in 1..65535)
        require(profileId.isNotBlank())
        require(generation > 0)
    }
}

enum class EngineRouteStatus {
    SERVICE_ENGINE,
    SAFE_DEFAULT_UNKNOWN_SERVICE,
    SAFE_DEFAULT_ENGINE_NOT_READY,
    NO_ROUTE_AVAILABLE,
}

data class EngineRouteDecision(
    val status: EngineRouteStatus,
    val requestedService: ServiceId?,
    val endpoint: ServiceEngineEndpoint?,
)

/**
 * Maps packet-classification results to the correct per-service local proxy.
 *
 * This is a portable routing table, not a TUN/SOCKS data-plane implementation.
 * The Android packet loop must call resolve() and relay the flow to the returned
 * endpoint before independent service engines are operational.
 */
class ServiceEngineRouteTable {
    private val endpoints = ServiceId.values().associateWith {
        null as ServiceEngineEndpoint?
    }.toMutableMap()
    private var safeDefault: ServiceEngineEndpoint? = null

    @Synchronized
    fun publish(state: ServiceEngineState, host: String, port: Int): Boolean {
        if (state.lifecycle != EngineLifecycle.RUNNING) return false
        val profileId = state.profileId ?: return false
        val endpoint = runCatching {
            ServiceEngineEndpoint(
                service = state.service,
                host = host,
                port = port,
                profileId = profileId,
                generation = state.generation,
            )
        }.getOrNull() ?: return false

        val current = endpoints[state.service]
        if (current != null && current.generation > state.generation) return false
        endpoints[state.service] = endpoint
        return true
    }

    /** Publishes the existing shared proxy as a compatibility/safe-default route. */
    @Synchronized
    fun publishSafeDefault(host: String, port: Int, profileId: String, generation: Long): Boolean {
        val endpoint = runCatching {
            ServiceEngineEndpoint(ServiceId.OTHER, host, port, profileId, generation)
        }.getOrNull() ?: return false
        if (safeDefault != null && safeDefault!!.generation > generation) return false
        safeDefault = endpoint
        return true
    }

    @Synchronized
    fun remove(service: ServiceId, generation: Long): Boolean {
        val current = endpoints[service] ?: return false
        if (current.generation != generation) return false
        endpoints[service] = null
        return true
    }

    @Synchronized
    fun removeSafeDefault(generation: Long): Boolean {
        val current = safeDefault ?: return false
        if (current.generation != generation) return false
        safeDefault = null
        return true
    }

    @Synchronized
    fun resolve(classification: PacketClassification): EngineRouteDecision {
        val service = classification.service
        if (service != null) {
            val endpoint = endpoints[service]
            if (endpoint != null) {
                return EngineRouteDecision(EngineRouteStatus.SERVICE_ENGINE, service, endpoint)
            }
            val fallback = safeDefault
            return if (fallback != null) {
                EngineRouteDecision(EngineRouteStatus.SAFE_DEFAULT_ENGINE_NOT_READY, service, fallback)
            } else {
                EngineRouteDecision(EngineRouteStatus.NO_ROUTE_AVAILABLE, service, null)
            }
        }

        val fallback = safeDefault
        return if (fallback != null) {
            EngineRouteDecision(EngineRouteStatus.SAFE_DEFAULT_UNKNOWN_SERVICE, null, fallback)
        } else {
            EngineRouteDecision(EngineRouteStatus.NO_ROUTE_AVAILABLE, null, null)
        }
    }

    @Synchronized
    fun snapshot(): Map<ServiceId, ServiceEngineEndpoint> =
        endpoints.mapNotNull { (service, endpoint) -> endpoint?.let { service to it } }.toMap()

    @Synchronized
    fun clear() {
        endpoints.keys.toList().forEach { endpoints[it] = null }
        safeDefault = null
    }
}
