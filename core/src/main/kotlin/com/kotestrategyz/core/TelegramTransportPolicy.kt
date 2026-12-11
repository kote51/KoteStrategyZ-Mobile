package com.kotestrategyz.core

/**
 * Network paths that can carry the existing loopback MTProto relay.
 *
 * TDLib is intentionally not listed here: it is a complete Telegram client
 * backend with its own authorization/session lifecycle, not a socket transport.
 */
enum class TelegramTransportId {
    NATIVE_TCP,
    WSS,
    MTPROXY,
}

/** TDLib is an alternative client implementation, isolated from relay transports. */
enum class TelegramClientBackend {
    LOOPBACK_MTPROTO_RELAY,
    TDLIB,
}

enum class TelegramTransportStage {
    CONFIGURATION,
    DNS,
    VPN_SOCKET_BOUND,
    TCP_CONNECTED,
    TLS_HANDSHAKE,
    WEBSOCKET_UPGRADE,
    MTProto_RESPONSE,
    FAILED,
}

enum class TelegramTransportOutcome {
    NOT_ATTEMPTED,
    CONNECTED,
    HEALTHY,
    FAILED,
    COOLDOWN,
}

/**
 * Immutable attempt snapshot. A TCP connection or HTTP 101 alone is never
 * promoted to HEALTHY; the caller must validate a Telegram protocol response.
 */
data class TelegramTransportAttempt(
    val transport: TelegramTransportId,
    val stage: TelegramTransportStage,
    val outcome: TelegramTransportOutcome,
    val durationMs: Long = 0,
    val failureCode: String? = null,
) {
    init {
        require(durationMs >= 0)
        require(outcome != TelegramTransportOutcome.HEALTHY ||
            stage == TelegramTransportStage.MTProto_RESPONSE)
        require(outcome != TelegramTransportOutcome.HEALTHY || failureCode == null)
    }

    val isHealthy: Boolean
        get() = outcome == TelegramTransportOutcome.HEALTHY &&
            stage == TelegramTransportStage.MTProto_RESPONSE
}

/**
 * Pure deterministic fallback policy. It only orders transports that the user
 * explicitly configured and that are currently eligible (not cooling down).
 * The coordinator should execute candidates sequentially and update last-good
 * only after a nonce/protocol-validated Telegram response.
 */
object TelegramTransportPolicy {
    private val fallbackOrder = listOf(
        TelegramTransportId.WSS,
        TelegramTransportId.NATIVE_TCP,
        TelegramTransportId.MTPROXY,
    )

    fun orderedCandidates(
        configured: Set<TelegramTransportId>,
        coolingDown: Set<TelegramTransportId> = emptySet(),
        lastKnownGood: TelegramTransportId? = null,
    ): List<TelegramTransportId> {
        val eligible = configured - coolingDown
        if (eligible.isEmpty()) return emptyList()

        return buildList {
            if (lastKnownGood != null && lastKnownGood in eligible) add(lastKnownGood)
            fallbackOrder.forEach { if (it in eligible && it !in this) add(it) }
        }
    }

    fun isEndToEndHealthy(attempt: TelegramTransportAttempt): Boolean =
        attempt.isHealthy
}
