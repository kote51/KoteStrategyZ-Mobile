package com.kotestrategyz.core

/**
 * Progress of one asynchronous operation. This is deliberately separate from
 * [ComponentHealth]: a failed refresh does not imply that a VPN component stopped.
 */
enum class OperationPhase {
    IDLE,
    LOADING,
    RETRYING,
    SUCCESS,
    OFFLINE,
    SERVICE_UNAVAILABLE,
    TIMEOUT,
    ERROR,
    CANCELLED,
    STALE,
    UNKNOWN,
}

/** Operational health reported by a subsystem independently of UI work. */
enum class ComponentHealth {
    CONNECTED,
    CONNECTING,
    DISCONNECTED,
    DEGRADED,
    FAILED,
    UNKNOWN,
}

/** Classified failure; raw exceptions and network identifiers must not enter UI state. */
enum class OperationFailureKind {
    OFFLINE,
    SERVICE_UNAVAILABLE,
    TIMEOUT,
    VALIDATION,
    INTEGRITY,
    INTERNAL,
}

data class OperationSnapshot<T>(
    val phase: OperationPhase = OperationPhase.IDLE,
    /** Monotonically increasing operation/network generation supplied by the owner. */
    val generation: Long = 0,
    val attempt: Int = 0,
    /** Last accepted value; retained across refresh failures. */
    val value: T? = null,
    val updatedAtEpochMs: Long = 0,
    /** Timestamp of the last verified success, not the last attempted refresh. */
    val lastSuccessAtEpochMs: Long? = null,
    val failureKind: OperationFailureKind? = null,
    /** Safe, localized resource key or short sanitized message; never a raw exception. */
    val messageKey: String? = null,
    val retryable: Boolean = false,
    val progressPercent: Int? = null,
) {
    init {
        require(generation >= 0)
        require(attempt >= 0)
        require(progressPercent == null || progressPercent in 0..100)
        require(messageKey == null || messageKey.length <= 160)
    }

    /** Ignore callbacks from an older operation or network generation. */
    fun acceptsCallback(callbackGeneration: Long): Boolean =
        callbackGeneration == generation &&
            phase in setOf(OperationPhase.LOADING, OperationPhase.RETRYING)

    fun begin(newGeneration: Long, nowEpochMs: Long): OperationSnapshot<T> {
        require(newGeneration > generation) { "A new operation must advance its generation." }
        return copy(
            phase = OperationPhase.LOADING,
            generation = newGeneration,
            attempt = 1,
            updatedAtEpochMs = nowEpochMs,
            failureKind = null,
            messageKey = null,
            retryable = false,
            progressPercent = null,
        )
    }

    fun retry(nowEpochMs: Long, maxAttempts: Int = DEFAULT_MAX_ATTEMPTS): OperationSnapshot<T> {
        require(maxAttempts >= 1)
        if (!retryable || attempt >= maxAttempts ||
            phase !in setOf(
                OperationPhase.OFFLINE,
                OperationPhase.SERVICE_UNAVAILABLE,
                OperationPhase.TIMEOUT,
                OperationPhase.ERROR,
                OperationPhase.STALE,
            )
        ) return this
        return copy(
            phase = OperationPhase.RETRYING,
            attempt = attempt + 1,
            updatedAtEpochMs = nowEpochMs,
            failureKind = null,
            messageKey = null,
            retryable = false,
            progressPercent = null,
        )
    }

    fun succeed(result: T, nowEpochMs: Long): OperationSnapshot<T> =
        copy(
            phase = OperationPhase.SUCCESS,
            value = result,
            updatedAtEpochMs = nowEpochMs,
            lastSuccessAtEpochMs = nowEpochMs,
            failureKind = null,
            messageKey = null,
            retryable = false,
            progressPercent = 100,
        )

    fun fail(
        kind: OperationFailureKind,
        safeMessageKey: String,
        canRetry: Boolean,
        nowEpochMs: Long,
    ): OperationSnapshot<T> {
        val failurePhase = when (kind) {
            OperationFailureKind.OFFLINE -> OperationPhase.OFFLINE
            OperationFailureKind.SERVICE_UNAVAILABLE -> OperationPhase.SERVICE_UNAVAILABLE
            OperationFailureKind.TIMEOUT -> OperationPhase.TIMEOUT
            OperationFailureKind.VALIDATION,
            OperationFailureKind.INTEGRITY,
            OperationFailureKind.INTERNAL -> OperationPhase.ERROR
        }
        // Keep last-known-good data visible, but mark it stale after a failed refresh.
        val visiblePhase = if (value != null) OperationPhase.STALE else failurePhase
        return copy(
            phase = visiblePhase,
            updatedAtEpochMs = nowEpochMs,
            failureKind = kind,
            messageKey = safeMessageKey,
            retryable = canRetry && kind !in setOf(
                OperationFailureKind.VALIDATION,
                OperationFailureKind.INTEGRITY,
            ),
            progressPercent = null,
        )
    }

    fun cancel(nowEpochMs: Long): OperationSnapshot<T> =
        copy(
            phase = OperationPhase.CANCELLED,
            updatedAtEpochMs = nowEpochMs,
            failureKind = null,
            messageKey = null,
            retryable = false,
            progressPercent = null,
        )

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
    }
}
