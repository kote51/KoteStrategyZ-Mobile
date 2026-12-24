package com.kotestrategyz.core

/** Lifecycle of one service-specific native engine instance. */
enum class EngineLifecycle { STOPPED, STARTING, RUNNING, STOPPING, FAILED }

/**
 * Immutable status for one service engine.
 *
 * generation is incremented whenever a new start attempt begins. Async callbacks
 * from an older attempt are ignored so a late stop/failure cannot corrupt a
 * replacement instance or another service's state.
 */
data class ServiceEngineState(
    val service: ServiceId,
    val lifecycle: EngineLifecycle = EngineLifecycle.STOPPED,
    val profileId: String? = null,
    val generation: Long = 0,
    val error: String? = null,
)

/**
 * Thread-safe lifecycle registry. It models independent engine slots but does
 * not create native engines itself; the Android adapter will own JNI handles.
 */
class ServiceEngineRegistry {
    private val states = ServiceId.values().associateWith { ServiceEngineState(it) }.toMutableMap()

    @Synchronized
    fun snapshot(service: ServiceId): ServiceEngineState = states.getValue(service)

    @Synchronized
    fun snapshotAll(): List<ServiceEngineState> = ServiceId.values().map { states.getValue(it) }

    @Synchronized
    fun beginStart(service: ServiceId, profileId: String): ServiceEngineState {
        require(profileId.isNotBlank())
        val previous = states.getValue(service)
        val next = ServiceEngineState(
            service = service,
            lifecycle = EngineLifecycle.STARTING,
            profileId = profileId,
            generation = previous.generation + 1,
        )
        states[service] = next
        return next
    }

    @Synchronized
    fun markRunning(service: ServiceId, generation: Long): Boolean =
        transition(service, generation, EngineLifecycle.STARTING) {
            it.copy(lifecycle = EngineLifecycle.RUNNING)
        }

    @Synchronized
    fun beginStop(service: ServiceId, generation: Long): Boolean =
        transition(service, generation, EngineLifecycle.RUNNING, EngineLifecycle.FAILED) {
            it.copy(lifecycle = EngineLifecycle.STOPPING)
        }

    @Synchronized
    fun markStopped(service: ServiceId, generation: Long): Boolean =
        transition(service, generation, EngineLifecycle.STOPPING, EngineLifecycle.STARTING) {
            it.copy(lifecycle = EngineLifecycle.STOPPED, profileId = null, error = null)
        }

    @Synchronized
    fun markFailed(service: ServiceId, generation: Long, reason: String): Boolean {
        require(reason.isNotBlank())
        val current = states.getValue(service)
        if (current.generation != generation || current.lifecycle == EngineLifecycle.STOPPED) return false
        states[service] = current.copy(lifecycle = EngineLifecycle.FAILED, error = reason)
        return true
    }

    private inline fun transition(
        service: ServiceId,
        generation: Long,
        first: EngineLifecycle,
        second: EngineLifecycle? = null,
        update: (ServiceEngineState) -> ServiceEngineState,
    ): Boolean {
        val current = states.getValue(service)
        if (current.generation != generation) return false
        if (current.lifecycle != first && current.lifecycle != second) return false
        states[service] = update(current)
        return true
    }
}
