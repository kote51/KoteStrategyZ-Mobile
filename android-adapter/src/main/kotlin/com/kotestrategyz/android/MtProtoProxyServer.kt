package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.MtProtoCircuitBreaker
import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoEndpointFailureKind
import com.kotestrategyz.core.MtProtoEndpointHealthPolicy
import com.kotestrategyz.core.MtProtoEndpointKey
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoPacketSplitter
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoTransport
import com.kotestrategyz.core.MtProxyCryptoSession
import com.kotestrategyz.core.TelegramTransportId
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Optional loopback MTProto proxy. Telegram must be configured once with the
 * generated tg://proxy link. The socket-preparation callback decides whether an
 * upstream socket bypasses KSZ's own TUN or is left to route through AmneziaWG.
 */
class MtProtoProxyServer(
    private val settings: MtProtoProxySettings,
    private val prepareSocket: (Socket) -> Boolean,
    private val connectTimeoutMillis: Int = 10_000,
    maxConcurrentClients: Int = 64,
    private val eventContext: Context? = null,
    private val verifyConnected: ((Socket) -> Boolean)? = null,
    private val resolveHost: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    private val mtProxyEndpoint: MtProxyEndpoint? = null,
    private val awaitUpstreamReady: (() -> Boolean)? = null,
    /** Native Telegram TCP is opt-in; WSS remains the default transport. */
    private val allowDirectTcpFallback: Boolean = false,
    private val routeLabel: String = "unspecified",
    /** IPv6 is deliberately restricted to the verified physical DIRECT route. */
    private val allowIpv6DirectRoute: Boolean = false,
    private val cacheNetworkHandle: Long? = null,
) : Closeable {
    private val maxSessionWorkers = maxConcurrentClients.also { require(it in 1..256) }
    private val clientSlots = Semaphore(maxSessionWorkers * 3)
    private val running = AtomicBoolean(false)
    @Volatile private var waitingForNetwork = false
    @Volatile private var handlers: ExecutorService = newHandlerPool(maxConcurrentClients)
    private val clients = ConcurrentHashMap<Socket, Boolean>()
    private data class ClientRateWindow(var startedAtMs: Long, var count: Int)
    private val clientRateWindows = ConcurrentHashMap<String, ClientRateWindow>()
    private val acceptedSinceStats = AtomicLong(0L)
    private val lastStatsAtMs = AtomicLong(0L)
    private val directTcpTimeoutCycles = AtomicLong(0L)
    private val tcpEndpointHealth = MtProtoEndpointHealthPolicy(
        nowMs = { android.os.SystemClock.elapsedRealtime() },
        defaultConnectTimeoutMs = connectTimeoutMillis.coerceIn(3_000, 8_000),
        minConnectTimeoutMs = 3_000,
        maxConnectTimeoutMs = 8_000,
    )
    private val directUnavailableUntilMs = AtomicLong(0L)
    private var lastPreUpstreamCloseLogAtMs = 0L
    private var suppressedPreUpstreamCloses = 0L
    private var totalPreUpstreamWaitMs = 0L
    private var lastHandshakeRejectAggregateAtMs = 0L
    private var pendingHandshakeRejectCount = 0L
    private val pendingHandshakeRejectReasons = linkedMapOf<String, Long>()
    private val lastWebSocketRaceAllTcpTimeoutsByDc = ConcurrentHashMap<Int, Boolean>()
    private val lastWebSocketRaceFailureStageByDc = ConcurrentHashMap<Int, String>()
    private val sessionSequence = AtomicLong(0L)
    // Route selection is single-flight per Telegram DC. Different DCs must not
    // block each other while one endpoint is slow or unreachable.
    private val relaySelectionLocks = ConcurrentHashMap<Int, java.util.concurrent.locks.ReentrantLock>()
    private val relaySelectionLocksMonitor = Any()
    // Failed single-flight outcomes are shared with callers that were already
    // waiting; they must not immediately launch a second identical DC race.
    private val lastSelectionFailureAtMs = ConcurrentHashMap<Int, Long>()
    // Coalesce the complete background init/req_pq/resPQ probe per DC.
    private val backgroundProbeFlights = ConcurrentHashMap<Int, java.util.concurrent.CompletableFuture<MtProtoRelayProbeResult>>()
    // Incremented before handover waits for route selection; in-flight connects
    // must not publish routes selected on the previous underlay.
    private val upstreamGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val upstreamInvalidated = AtomicBoolean(false)
    private val circuitBreakers = ConcurrentHashMap<Int, MtProtoCircuitBreaker>()
    private fun circuitBreakerFor(dcId: Int): MtProtoCircuitBreaker =
        circuitBreakers.getOrPut(dcId) {
            MtProtoCircuitBreaker(nowMs = { android.os.SystemClock.elapsedRealtime() })
        }
    private fun selectionLockFor(dcId: Int): java.util.concurrent.locks.ReentrantLock =
        synchronized(relaySelectionLocksMonitor) {
            if (upstreamInvalidated.get()) throw IOException("MTPROTO_UNDERLAY_RECOVERY_IN_PROGRESS")
            relaySelectionLocks.getOrPut(dcId) { java.util.concurrent.locks.ReentrantLock(true) }
        }
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    private val lastKnownGoodByDc = ConcurrentHashMap<Int, TelegramTransportId>()
    private val lastKnownGoodWebSocketByDc = ConcurrentHashMap<Int, String>()
    private val lastWebSocketRaceSkippedNegativeCacheByDc = ConcurrentHashMap<Int, Boolean>()
    private var lastSessionFailureLogAtMs = 0L
    private var suppressedSessionFailures = 0L

    fun start() {
        synchronized(listenerLifecycleLock) {
            check(!running.get()) { "MTProto proxy already started" }

            // A previous service instance may still own the fixed loopback port.
            // Close it fully before binding a replacement listener.
            val previousOwner = listenerOwners[settings.port]
            if (previousOwner != null && previousOwner !== this) {
                record("mtproto_listener_owner_replaced", details = mapOf(
                    "port" to settings.port.toString(),
                ))
                previousOwner.closeInternal("replaced_by_new_owner")
            }
            if (listener != null || acceptThread != null) {
                closeInternal("stale_listener_before_restart")
            }
            if (handlers.isShutdown) handlers = newHandlerPool(maxSessionWorkers)

            check(running.compareAndSet(false, true)) { "MTProto proxy already started" }
            var server: ServerSocket? = null
            try {
                val boundServer = ServerSocket()
                server = boundServer
                boundServer.reuseAddress = true
                boundServer.bind(InetSocketAddress(InetAddress.getByName(settings.host), settings.port))
                listener = boundServer
                val workerPool = handlers
                listenerOwners[settings.port] = this
                record("mtproto_listener_bound", details = mapOf("port" to settings.port.toString()))
                val thread = Thread({
                    while (running.get()) {
                        try {
                            val client = boundServer.accept()
                            if (!clientSlots.tryAcquire()) {
                                // Keep excess connections in the kernel accept backlog briefly.
                                runCatching { Thread.sleep(3_500L) }
                                runCatching { client.close() }
                                continue
                            }
                            clients[client] = true
                            val sessionId = "mt${sessionSequence.incrementAndGet()}"
                            acceptedSinceStats.incrementAndGet()
                            val rateLimited = !allowClientSession(client.inetAddress?.hostAddress ?: "unknown")
                            recordSessionRateIfDue()
                            try {
                                workerPool.execute {
                                    try {
                                        handleClient(client, sessionId, rateLimited)
                                    } finally {
                                        clients.remove(client)
                                        clientSlots.release()
                                        runCatching { client.close() }
                                    }
                                }
                            } catch (rejected: RejectedExecutionException) {
                                clients.remove(client)
                                clientSlots.release()
                                runCatching { Thread.sleep(3_500L) }
                                runCatching { client.close() }
                            }
                        } catch (error: IOException) {
                            if (running.get()) android.util.Log.w(TAG, "MTProto accept failed", error)
                            if (boundServer.isClosed) break
                        }
                    }
                }, "KSZ-MTProto-Accept").apply {
                    isDaemon = true
                }
                acceptThread = thread
                thread.start()
            } catch (error: Exception) {
                running.set(false)
                runCatching { server?.close() }
                listener = null
                if (listenerOwners[settings.port] === this) listenerOwners.remove(settings.port)
                acceptThread = null
                record("mtproto_listener_start_failed", "ERROR", mapOf(
                    "port" to settings.port.toString(),
                    "reason" to error.javaClass.simpleName,
                    "detail" to (error.message ?: "no_message").take(120),
                ))
                throw error
            }
        }
    }

    /** Keep the loopback listener bound while DIRECT has no suitable physical Network. */
    fun setWaitingForNetwork(waiting: Boolean) {
        waitingForNetwork = waiting
        record(
            "mtproto_listener_network_wait_state",
            if (waiting) "WARN" else "INFO",
            mapOf("waiting" to waiting.toString(), "client_wait_limit_ms" to "3000"),
        )
    }

    /** True only while the loopback socket is bound and its accept loop is alive. */
    fun isRunning(): Boolean {
        val server = listener ?: return false
        val thread = acceptThread ?: return false
        return running.get() && server.isBound && !server.isClosed && thread.isAlive
    }

    /**
     * Background-only Telegram protocol health check. It uses the same upstream
     * route cache as clients, but sends its own init + req_pq and never creates a
     * synthetic loopback Telegram client session.
     */
    fun probeUpstream(dcId: Int, timeoutMillis: Int = 8_000): MtProtoRelayProbeResult {
        require(dcId > 0 && timeoutMillis > 0)
        val started = android.os.SystemClock.elapsedRealtime()
        val owner = java.util.concurrent.CompletableFuture<MtProtoRelayProbeResult>()
        val active = backgroundProbeFlights.putIfAbsent(dcId, owner)
        if (active != null) {
            record("mtproto_dc_probe_waiter_coalesced", details = mapOf("dc" to dcId.toString(), "owner" to "existing_probe"))
            return try {
                active.get(timeoutMillis.toLong() + PROBE_WAITER_GRACE_MS, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                MtProtoRelayProbeResult(false, android.os.SystemClock.elapsedRealtime() - started, "MTPROTO_DC_PROBE_WAIT_TIMEOUT")
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                MtProtoRelayProbeResult(false, android.os.SystemClock.elapsedRealtime() - started, "MTPROTO_DC_PROBE_WAIT_INTERRUPTED")
            } catch (error: java.util.concurrent.ExecutionException) {
                MtProtoRelayProbeResult(false, android.os.SystemClock.elapsedRealtime() - started, "MTPROTO_DC_PROBE_OWNER_FAILED:" + (error.cause?.javaClass?.simpleName ?: error.javaClass.simpleName))
            }
        }
        try {
            val result = probeUpstreamOnce(dcId, timeoutMillis)
            owner.complete(result)
            return result
        } catch (error: Exception) {
            val result = MtProtoRelayProbeResult(false, android.os.SystemClock.elapsedRealtime() - started, error.javaClass.simpleName)
            owner.complete(result)
            return result
        } finally {
            backgroundProbeFlights.remove(dcId, owner)
        }
    }

    private fun probeUpstreamOnce(dcId: Int, timeoutMillis: Int): MtProtoRelayProbeResult {
        // Hold the same per-DC coordinator for the complete req_pq/resPQ probe,
        // not just TCP/WSS setup. Client admission and background probes therefore
        // cannot overlap work or race the HALF_OPEN circuit state for one DC.
        val coordinator = selectionLockFor(dcId)
        val waitStarted = android.os.SystemClock.elapsedRealtime()
        val waitBudgetMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, timeoutMillis.toLong() + 4_000L)
        val lockAcquired = try {
            coordinator.tryLock(waitBudgetMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            return MtProtoRelayProbeResult(
                false,
                android.os.SystemClock.elapsedRealtime() - waitStarted,
                "MTPROTO_DC_PROBE_WAIT_INTERRUPTED",
            )
        }
        if (!lockAcquired) {
            record("mtproto_dc_skipped", "WARN", mapOf(
                "dc" to dcId.toString(),
                "reason" to "dc_probe_in_flight_wait_timeout",
                "wait_ms" to waitBudgetMs.toString(),
            ))
            return MtProtoRelayProbeResult(
                false,
                android.os.SystemClock.elapsedRealtime() - waitStarted,
                "MTPROTO_DC_PROBE_WAIT_TIMEOUT",
            )
        }
        return try {
            probeUpstreamOnceUnderCoordinator(dcId, timeoutMillis)
        } finally {
            coordinator.unlock()
        }
    }

    private fun probeUpstreamOnceUnderCoordinator(dcId: Int, timeoutMillis: Int): MtProtoRelayProbeResult {
        val expectedGeneration = upstreamGeneration.get()
        fun ensureProbeGeneration() {
            if (upstreamInvalidated.get() || upstreamGeneration.get() != expectedGeneration) {
                throw IOException("MTPROTO_DC_PROBE_SUPERSEDED_BY_UNDERLAY")
            }
        }
        require(dcId > 0 && timeoutMillis > 0)
        val started = android.os.SystemClock.elapsedRealtime()
        var selected: SelectedRelayTransport? = null
        return try {
            val route = MtProtoDcRouteCatalog.route(dcId, false)
                ?: throw IOException("UNSUPPORTED_TELEGRAM_DC")
            val endpoint = mtProxyEndpoint
            val transport = if (endpoint?.forcesPaddedIntermediate == true) {
                MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE
            } else {
                MtProtoTransport.INTERMEDIATE
            }
            val init = MtProtoProbeHandshake.create(settings.secretBytes(), dcId, transport, false)
            val upstream = connectRelay(route, init, deferCircuitSuccessUntilProbe = true)
            selected = upstream
            upstream.transport.setReadTimeout(timeoutMillis)
            val nonce = MtProtoPlainProbe.newNonce()
            val plainReqPq = MtProtoPlainProbe.buildReqPq(transport, nonce)
            val encryptedReqPq = upstream.mtProxySession?.encryptToProxy(plainReqPq)
                ?: upstream.session.encryptToTelegram(plainReqPq)
            val packets = if (upstream.transport.isWebSocket) {
                MtProtoPacketSplitter(transport).split(encryptedReqPq, plainReqPq)
            } else {
                listOf(encryptedReqPq)
            }
            packets.forEach(upstream.transport::send)
            val encryptedReply = upstream.transport.receiveExactly(MtProtoPlainProbe.minReplySize(transport))
            val decoded = upstream.mtProxySession?.decryptFromProxy(encryptedReply)
                ?: upstream.session.decryptFromTelegram(encryptedReply)
            ensureProbeGeneration()
            if (!MtProtoPlainProbe.isResPq(decoded, transport, nonce)) {
                throw IOException("INVALID_TELEGRAM_MTPROTO_RESPPQ")
            }
            // A transport upgrade is not proof that the Telegram DC is healthy.
            // Release HALF_OPEN only after the encrypted resPQ nonce is verified.
            circuitBreakerFor(dcId).onSuccess()
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            record("mtproto_candidate_probe_succeeded", details = mapOf(
                "dc" to dcId.toString(),
                "transport" to upstream.transport.transportId.name.lowercase(),
                "result" to "resPQ_nonce_matched",
                "stage" to "resPQ_nonce_matched",
                "duration_ms" to elapsed.toString(),
            ))
            MtProtoRelayProbeResult(true, elapsed, "MTPROTO_BACKGROUND_RESPQ_OK_DC$dcId")
        } catch (error: Exception) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            // Once connectRelay returned, the remaining probe work is the
            // encrypted req_pq/resPQ exchange, not a TCP/TLS connection attempt.
            val failedStage = if (selected != null) "mtproto_handshake" else failureStage(error)
            // A superseded probe must not repopulate route/circuit state after
            // underlay invalidation has already cleared the previous generation.
            val probeGenerationCurrent = !upstreamInvalidated.get() &&
                upstreamGeneration.get() == expectedGeneration
            if (selected != null && probeGenerationCurrent) {
                MtProtoLastGoodRouteStore.remove(eventContext, dcId)
                lastKnownGoodByDc.remove(dcId)
                lastKnownGoodWebSocketByDc.remove(dcId)
                circuitBreakerFor(dcId).onFailure()
            }
            val negativeCacheSkip = error.message == "MTPROTO_DC_SKIPPED_NEGATIVE_CACHE" ||
                error.message == "MTPROTO_TCP_ENDPOINT_COOLDOWN"
            if (negativeCacheSkip) {
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to dcId.toString(),
                    "reason" to "negative_cache",
                    "duration_ms" to elapsed.toString(),
                ))
            } else {
                record("mtproto_candidate_probe_failed", "WARN", mapOf(
                    "dc" to dcId.toString(),
                    "stage" to failedStage,
                    "reason" to error.javaClass.simpleName,
                    "detail" to (error.message ?: "no_message").take(100),
                    "duration_ms" to elapsed.toString(),
                ))
            }
            MtProtoRelayProbeResult(false, elapsed, error.javaClass.simpleName + (error.message?.let { ":$it" } ?: ""))
        } finally {
            runCatching { selected?.transport?.close() }
        }
    }

    /** Number of currently accepted local Telegram clients (not upstream health). */
    fun activeClientCount(): Int = clients.size

    /**
     * Drop accepted Telegram sessions after an underlay handover while keeping
     * the loopback listener and accept executor bound to the same local port.
     * Closing each client socket unblocks both relay directions, which close
     * their associated upstream transports in handleClient().
     */
    fun resetUpstreamCircuitBreaker(reason: String) {
        circuitBreakers.values.forEach { it.reset() }
        circuitBreakers.clear()
        lastSelectionFailureAtMs.clear()
        lastKnownGoodByDc.clear()
        lastKnownGoodWebSocketByDc.clear()
        lastWebSocketRaceAllTcpTimeoutsByDc.clear()
        lastWebSocketRaceFailureStageByDc.clear()
        lastWebSocketRaceSkippedNegativeCacheByDc.clear()
        MtProtoWsFailureCache.clearAll()
        // DIRECT-unavailable is scoped to an underlay change, not to an
        // ordinary listener start/reconfigure. In particular, starting a
        // WAITING_FOR_NETWORK listener must not erase the cooldown it just
        // consulted, or AUTO will immediately probe the same dead path again.
        if (reason == "underlay_network_changed") {
            directTcpTimeoutCycles.set(0L)
            directUnavailableUntilMs.set(0L)
            clearDirectUnavailable()
            record("mtproto_direct_cooldown_reset", details = mapOf("reason" to reason))
        }
        record("mtproto_relay_circuit_reset", details = mapOf("reason" to reason))
    }

    fun invalidateUpstreamSessions(): Int {
        // Publish the generation change before waiting for a potentially slow
        // in-flight connectRelay(). That attempt will close its winner and refuse
        // to save last-good state when it eventually returns.
        upstreamInvalidated.set(true)
        upstreamGeneration.incrementAndGet()
        backgroundProbeFlights.values.forEach { flight ->
            flight.complete(MtProtoRelayProbeResult(false, 0L, "MTPROTO_DC_PROBE_SUPERSEDED_BY_UNDERLAY"))
        }
        // Prevent new per-DC lock creation after the generation fence, then wait
        // for every already-running DC selection before clearing shared route state.
        val selectionLocks = synchronized(relaySelectionLocksMonitor) {
            relaySelectionLocks.values.toList()
        }
        selectionLocks.forEach { it.lock() }
        try {
            val active = clients.keys.toList()
            active.forEach { client -> runCatching { client.close() } }
            lastKnownGoodByDc.clear()
            lastKnownGoodWebSocketByDc.clear()
            lastWebSocketRaceAllTcpTimeoutsByDc.clear()
            lastWebSocketRaceFailureStageByDc.clear()
            lastWebSocketRaceSkippedNegativeCacheByDc.clear()
            MtProtoLastGoodRouteStore.clearAll(eventContext)
            circuitBreakers.values.forEach { it.reset() }
            circuitBreakers.clear()
            lastSelectionFailureAtMs.clear()
            MtProtoWsFailureCache.clearAll()
            record("mtproto_upstream_sessions_invalidated", details = mapOf(
                "sessions" to active.size.toString(),
                "listener_preserved" to "true",
                "generation" to upstreamGeneration.get().toString(),
                "dc_selection_locks" to selectionLocks.size.toString(),
            ))
            return active.size
        } finally {
            selectionLocks.asReversed().forEach { it.unlock() }
        }
    }

    /**
     * Read exactly one bounded Obfuscated2 init, but preserve partial input
     * when the client closes early so diagnostics can distinguish truncation
     * from a complete header rejected by secret/header validation.
     */
    private fun readClientHandshake(input: java.io.InputStream): Pair<ByteArray, Boolean> {
        val buffer = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
        var offset = 0
        var timedOut = false
        while (offset < buffer.size) {
            val count = try {
                input.read(buffer, offset, buffer.size - offset)
            } catch (_: java.net.SocketTimeoutException) {
                timedOut = true
                break
            }
            if (count < 0) break
            if (count == 0) continue
            offset += count
        }
        val bytes = if (offset == buffer.size) buffer else buffer.copyOf(offset)
        return bytes to timedOut
    }

    private fun handleClient(client: Socket, sessionId: String, rateLimited: Boolean = false) {
        if (rateLimited) {
            runCatching { Thread.sleep(3_500L) }
            return
        }
        var transport: RelayTransport? = null
        var closeSession: (() -> Unit)? = null
        var clientDcId: Int? = null
        var clientConnectedAtMs = 0L
        var sessionStartedAtMs = 0L
        var upstreamReady = false
        try {
            client.soTimeout = 10_000
            val handshakeRead = readClientHandshake(client.getInputStream())
            val handshake = handshakeRead.first
            val handshakeTimedOut = handshakeRead.second
            val localSecret = settings.secretBytes()
            if (handshake.size != MtProtoHandshakeInspector.HANDSHAKE_SIZE) {
                val failureReason = if (handshakeTimedOut) "timeout_partial" else "invalid_length"
                val firstBytesClass = classifyFirstBytes(handshake)
                if (firstBytesClass == "tls_clienthello") {
                    val message = "Telegram настроен с секретом FakeTLS (ee...). Пересоздайте прокси по ссылке из KSZ."
                    eventContext?.let { context ->
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                            .putString("ksz_mtproto_client_config_error", message)
                            .putBoolean("ksz_mtproto_client_config_error_active", true)
                            .apply()
                    }
                    record("mtproto_client_config_warning", "WARN", mapOf(
                        "reason" to "fake_tls_secret_on_obfuscated2_listener",
                        "client_port" to client.port.toString(),
                        "upstream_failure" to "false",
                    ))
                }
                recordHandshakeRejected(mapOf(
                    "reason" to failureReason,
                    "received_bytes" to handshake.size.toString(),
                    "expected_bytes" to MtProtoHandshakeInspector.HANDSHAKE_SIZE.toString(),
                    "secret_configured" to (localSecret.size == MtProtoHandshakeInspector.SECRET_SIZE).toString(),
                    "client_port" to client.port.toString(),
                    "first_bytes_class" to firstBytesClass,
                    "transport_tag_guess" to "unknown",
                ))
                throw IOException("INVALID_MTPROTO_HANDSHAKE:$failureReason")
            }
            val parsed = MtProtoHandshakeInspector.inspect(handshake, localSecret)
            if (parsed == null) {
                val diagnosis = MtProtoHandshakeInspector.diagnose(handshake, localSecret)
                val failureReason = diagnosis.reason
                val firstBytesClass = classifyFirstBytes(handshake)
                if (firstBytesClass == "tls_clienthello") {
                    val message = "Telegram настроен с секретом FakeTLS (ee...). Пересоздайте прокси по ссылке из KSZ."
                    eventContext?.let { context ->
                        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                            .putString("ksz_mtproto_client_config_error", message)
                            .putBoolean("ksz_mtproto_client_config_error_active", true)
                            .apply()
                    }
                    record("mtproto_client_config_warning", "WARN", mapOf(
                        "reason" to "fake_tls_secret_on_obfuscated2_listener",
                        "client_port" to client.port.toString(),
                        "upstream_failure" to "false",
                    ))
                }
                // Emit only boolean marker checks; never log decrypted bytes,
                // the configured secret, derived AES material, or the raw header.
                recordHandshakeRejected(mapOf(
                    "reason" to failureReason,
                    "abridged_marker_valid" to diagnosis.abridgedMarkerValid.toString(),
                    "intermediate_marker_valid" to diagnosis.intermediateMarkerValid.toString(),
                    "padded_intermediate_marker_valid" to diagnosis.paddedIntermediateMarkerValid.toString(),
                    "supported_dc" to diagnosis.supportedDc.toString(),
                    "received_bytes" to handshake.size.toString(),
                    "expected_bytes" to MtProtoHandshakeInspector.HANDSHAKE_SIZE.toString(),
                    "secret_configured" to (localSecret.size == MtProtoHandshakeInspector.SECRET_SIZE).toString(),
                    "client_port" to client.port.toString(),
                    "first_bytes_class" to firstBytesClass,
                    "transport_tag_guess" to transportTagGuess(diagnosis),
                ))
                throw IOException("INVALID_MTPROTO_HANDSHAKE:$failureReason")
            }
            eventContext?.let { context ->
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putBoolean("ksz_mtproto_client_config_error_active", false)
                    .remove("ksz_mtproto_client_config_error")
                    .apply()
            }
            clientDcId = parsed.dcId
            clientConnectedAtMs = android.os.SystemClock.elapsedRealtime()
            record("mtproto_client_handshake_accepted", details = mapOf(
                "session_id" to sessionId,
                "dc" to parsed.dcId.toString(),
                "transport" to parsed.transport.name.lowercase(),
                "media" to parsed.isMedia.toString(),
            ))
            record("mtproto_client_connected", details = mapOf(
                "session_id" to sessionId,
                "dc" to parsed.dcId.toString(),
            ))
            // Once the 64-byte client init is read, keep the loopback socket open
            // while the upstream is prepared. A slow upstream must not evict Telegram.
            client.soTimeout = 0
            if (waitingForNetwork) {
                val waitDeadline = android.os.SystemClock.elapsedRealtime() + 3_000L
                while (waitingForNetwork && android.os.SystemClock.elapsedRealtime() < waitDeadline) {
                    try {
                        Thread.sleep(25L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("MTPROTO_NETWORK_WAIT_INTERRUPTED")
                    }
                }
                if (waitingForNetwork) {
                    record("mtproto_client_waiting_for_network_expired", "WARN", mapOf(
                        "dc" to parsed.dcId.toString(),
                        "wait_ms" to "3000",
                    ))
                    throw IOException("MTPROTO_WAITING_FOR_NETWORK")
                }
            }
            val route = MtProtoDcRouteCatalog.route(parsed.dcId, parsed.isMedia)
                ?: throw IOException("UNSUPPORTED_TELEGRAM_DC")
            // Circuit admission is performed inside connectRelay under the per-DC coordinator.
            val selected = connectRelay(route, handshake)
            upstreamReady = true
            sessionStartedAtMs = android.os.SystemClock.elapsedRealtime()
            val upstreamWaitMs = sessionStartedAtMs - clientConnectedAtMs
            if (upstreamWaitMs > 3_000L) {
                record("mtproto_client_wait_exceeded", "WARN", mapOf(
                    "session_id" to sessionId,
                    "dc" to parsed.dcId.toString(),
                    "wait_ms" to upstreamWaitMs.toString(),
                    "limit_ms" to "3000",
                ))
            }
            record("mtproto_client_upstream_ready", details = mapOf(
                "session_id" to sessionId,
                "dc" to parsed.dcId.toString(),
                "transport" to if (selected.transport.isWebSocket) "wss" else "native_tcp",
                "wait_ms" to upstreamWaitMs.toString(),
            ))
            val relayTransport = selected.transport
            val session = selected.session
            val mtProxySession = selected.mtProxySession
            transport = relayTransport
            val sessionClosed = AtomicBoolean(false)
            val closeOnce = {
                if (sessionClosed.compareAndSet(false, true)) {
                    runCatching { relayTransport.close() }
                    runCatching { client.close() }
                }
            }
            closeSession = closeOnce
            record("mtproto_client_session_started", details = mapOf(
                "session_id" to sessionId,
                "dc" to parsed.dcId.toString(),
                "transport" to parsed.transport.name,
            ))
            // The 64-byte Obfuscated2 init is client-to-server only. Do not
            // wait for or synthesize a server handshake: the client's first
            // MTProto frame is forwarded immediately by the relay thread.
            client.soTimeout = 0

            val splitter = if (relayTransport.isWebSocket) MtProtoPacketSplitter(parsed.transport) else null
            val clientToRelay = Thread({
                try {
                    val input = client.getInputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (running.get() && !client.isClosed) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        val encrypted = buffer.copyOf(count)
                        val plain = session.decryptFromClient(encrypted)
                        val relayEncrypted = mtProxySession?.encryptToProxy(plain) ?: session.encryptToTelegram(plain)
                        val packets = splitter?.split(relayEncrypted, plain) ?: listOf(relayEncrypted)
                        packets.forEach(relayTransport::send)
                    }
                    splitter?.flush()?.forEach(relayTransport::send)
                } catch (error: Exception) {
                    if (running.get() && !sessionClosed.get()) {
                        record("mtproto_relay_direction_failed", "WARN", mapOf(
                            "session_id" to sessionId,
                            "direction" to "client_to_upstream",
                            "reason" to error.javaClass.simpleName,
                        ))
                        android.util.Log.d(TAG, "MTProto client stream ended", error)
                    }
                } finally {
                    record("mtproto_relay_direction_ended", details = mapOf(
                        "session_id" to sessionId,
                        "direction" to "client_to_upstream",
                    ))
                    closeOnce()
                }
            }, "KSZ-MTProto-Up")

            val relayToClient = Thread({
                try {
                    val output = client.getOutputStream()
                    while (running.get() && !client.isClosed) {
                        val encrypted = relayTransport.receive() ?: break
                        val plain = mtProxySession?.decryptFromProxy(encrypted) ?: session.decryptFromTelegram(encrypted)
                        val toClient = session.encryptToClient(plain)
                        output.write(toClient)
                        output.flush()
                    }
                } catch (error: Exception) {
                    if (running.get() && !sessionClosed.get()) {
                        record("mtproto_relay_direction_failed", "WARN", mapOf(
                            "session_id" to sessionId,
                            "direction" to "upstream_to_client",
                            "reason" to error.javaClass.simpleName,
                        ))
                        android.util.Log.d(TAG, "MTProto relay stream ended", error)
                    }
                } finally {
                    record("mtproto_relay_direction_ended", details = mapOf(
                        "session_id" to sessionId,
                        "direction" to "upstream_to_client",
                    ))
                    closeOnce()
                }
            }, "KSZ-MTProto-Down")

            clientToRelay.isDaemon = true
            relayToClient.isDaemon = true
            clientToRelay.start()
            relayToClient.start()
            record("mtproto_relay_started", details = mapOf(
                "session_id" to sessionId,
                "dc" to parsed.dcId.toString(),
            ))
            clientToRelay.join()
            relayToClient.join()
        } catch (error: Exception) {
            val reason = error.message.orEmpty()
            if (reason in setOf(
                    "MTPROTO_DIRECT_UNAVAILABLE_COOLDOWN",
                    "MTPROTO_ROUTE_SELECTION_BUSY",
                    "MTPROTO_CIRCUIT_OPEN",
                    "MTPROTO_TUNNEL_DOWN",
                )
            ) runCatching { Thread.sleep(3_500L) }
            // Session failures are emitted by the five-second aggregator below;
            // never write one journal/logcat line for every rejected client.
            recordSessionFailure(error)
        } finally {
            closeSession?.invoke() ?: run {
                runCatching { transport?.close() }
                runCatching { client.close() }
            }
            // A failed pre-relay attempt is already represented by the aggregated
            // failure event. Emit "closed" only for a session that reached a relay.
            if (!upstreamReady && clientDcId != null) {
                val waited = if (clientConnectedAtMs > 0L) android.os.SystemClock.elapsedRealtime() - clientConnectedAtMs else 0L
                recordPreUpstreamClose(clientDcId ?: 0, waited)
            }
            if (transport != null) record("mtproto_client_session_closed", details = mapOf(
                "session_id" to sessionId,
                "dc" to (clientDcId?.toString() ?: "unknown"),
                "duration_ms" to (android.os.SystemClock.elapsedRealtime() - sessionStartedAtMs).coerceAtLeast(0L).toString(),
            ))
        }
    }

    @Synchronized
    private fun recordHandshakeRejected(details: Map<String, String>) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastHandshakeRejectAggregateAtMs == 0L) lastHandshakeRejectAggregateAtMs = now
        pendingHandshakeRejectCount++
        val reason = details["reason"] ?: "unknown"
        pendingHandshakeRejectReasons[reason] = (pendingHandshakeRejectReasons[reason] ?: 0L) + 1L
        val elapsed = now - lastHandshakeRejectAggregateAtMs
        if (elapsed < 5_000L) return
        val count = pendingHandshakeRejectCount
        val reasonSummary = pendingHandshakeRejectReasons.entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}:${it.value}" }
        pendingHandshakeRejectCount = 0L
        pendingHandshakeRejectReasons.clear()
        lastHandshakeRejectAggregateAtMs = now
        record("mtproto_client_handshake_rejected", "WARN", mapOf(
            "rejected_count" to count.toString(),
            "window_ms" to elapsed.toString(),
            "reason_counts" to reasonSummary.take(240),
        ))
    }

    @Synchronized
    private fun recordPreUpstreamClose(dcId: Int, waitedMs: Long) {
        suppressedPreUpstreamCloses++
        totalPreUpstreamWaitMs += waitedMs.coerceAtLeast(0L)
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPreUpstreamCloseLogAtMs < 5_000L) return
        val count = suppressedPreUpstreamCloses
        val averageWait = if (count == 0L) 0L else totalPreUpstreamWaitMs / count
        suppressedPreUpstreamCloses = 0L
        totalPreUpstreamWaitMs = 0L
        lastPreUpstreamCloseLogAtMs = now
        record("mtproto_client_closed_before_upstream", "WARN", mapOf(
            "dc" to dcId.toString(), "suppressed" to count.toString(), "avg_wait_ms" to averageWait.toString(),
        ))
    }

    @Synchronized
    private fun recordSessionFailure(error: Exception) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSessionFailureLogAtMs < 5_000L) {
            suppressedSessionFailures++
            return
        }
        val suppressed = suppressedSessionFailures
        suppressedSessionFailures = 0L
        lastSessionFailureLogAtMs = now
        record("mtproto_client_session_failed", "WARN", mapOf(
            "reason" to error.javaClass.simpleName,
            "detail" to (error.message ?: "no_message").take(120),
            "suppressed" to suppressed.toString()
        ))
    }


    /**
     * Client path is deliberately upgrade-only: req_pq/resPQ verification is
     * performed by the serialized background health probe, never per Telegram
     * connection. A warm lastGood route is attempted before any candidate race.
     */
    private fun connectRelay(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
        deferCircuitSuccessUntilProbe: Boolean = false,
    ): SelectedRelayTransport {
        if (upstreamInvalidated.get()) throw IOException("MTPROTO_UNDERLAY_RECOVERY_IN_PROGRESS")
        val expectedGeneration = upstreamGeneration.get()
        fun ensureCurrentGeneration() {
            if (upstreamGeneration.get() != expectedGeneration) {
                throw IOException("MTPROTO_UNDERLAY_CHANGED_DURING_CONNECT")
            }
        }
        if (routeLabel.contains("direct", ignoreCase = true)) {
            val now = android.os.SystemClock.elapsedRealtime()
            val remaining = directUnavailableRemainingMs(now)
            if (remaining > 0L) {
                record("mtproto_direct_probe_suppressed", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "retry_in_ms" to remaining.toString(),
                ))
                throw IOException("MTPROTO_DIRECT_UNAVAILABLE_COOLDOWN")
            } else if (directUnavailableUntilMs.get() != 0L) {
                directUnavailableUntilMs.set(0L)
                directTcpTimeoutCycles.set(0L)
                clearDirectUnavailable()
            }
        }
        val circuitBreaker = circuitBreakerFor(route.dcId)

        fun openLastGood(cached: MtProtoLastGoodRoute): SelectedRelayTransport {
            if (cached.transport != TelegramTransportId.WSS.name.lowercase()) {
                throw IOException("MTPROTO_LAST_GOOD_TRANSPORT_UNSUPPORTED")
            }
            val cachedRoute = route.copy(websocketHosts = listOf(cached.host))
            val selected = openCandidateSession(
                TelegramTransportId.WSS, cachedRoute, clientHandshake, cached.ip,
            )
            try { ensureCurrentGeneration() } catch (stale: Exception) {
                runCatching { selected.transport.close() }
                throw stale
            }
            lastKnownGoodByDc[route.dcId] = TelegramTransportId.WSS
            lastKnownGoodWebSocketByDc[route.dcId] = cached.host
            if (!deferCircuitSuccessUntilProbe) circuitBreaker.onSuccess()
            MtProtoLastGoodRouteStore.save(
                eventContext, route.dcId, cached.host, cached.ip, cached.transport,
            )
            record("mtproto_relay_transport_selected", details = mapOf(
                "transport" to "wss", "dc" to route.dcId.toString(),
                "candidate_host" to cached.host, "candidate_ip" to cached.ip,
                "stage" to "last_good_cache",
            ))
            return selected
        }

        // One caller owns route discovery for this DC. Same-DC callers wait for
        // that bounded attempt and then consume its last-good/circuit result;
        // unrelated DCs proceed independently. The waiter budget must outlive
        // the bounded WSS/TCP candidate race (observed up to ~6.8s), otherwise
        // healthy single-flight work is discarded by a shorter 3.5s client wait.
        // Keep the wait bounded and derive it from the configured socket timeout.
        val selectionLock = selectionLockFor(route.dcId)
        val selectionWaitStarted = android.os.SystemClock.elapsedRealtime()
        val selectionLockWaitMs = maxOf(MIN_ROUTE_SELECTION_WAIT_MS, connectTimeoutMillis.toLong() + 4_000L)
        val lockAcquired = try {
            selectionLock.tryLock(selectionLockWaitMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("MTPROTO_ROUTE_SELECTION_INTERRUPTED", interrupted)
        }
        if (!lockAcquired) {
            record("mtproto_dc_skipped", "WARN", mapOf(
                "dc" to route.dcId.toString(),
                "reason" to "dc_probe_in_flight_wait_timeout",
                "wait_ms" to selectionLockWaitMs.toString(),
            ))
            throw IOException("MTPROTO_DC_PROBE_WAIT_TIMEOUT")
        }
        val selectionWaitedMs = android.os.SystemClock.elapsedRealtime() - selectionWaitStarted
        if (selectionWaitedMs >= 100L) {
            record("mtproto_dc_probe_waiter_resumed", details = mapOf(
                "dc" to route.dcId.toString(),
                "wait_ms" to selectionWaitedMs.toString(),
                "coalescing" to "per_dc_single_flight",
            ))
        }
        var upstreamAttemptStarted = false
        var selectionSucceeded = false
        var observedRemoteFailureStage: String? = null
        var circuitOutcomeRecorded = false
        fun noteRemoteFailure(stage: String) {
            if (isRemoteCircuitFailureStage(stage) &&
                failureStageRank(stage) > failureStageRank(observedRemoteFailureStage)
            ) observedRemoteFailureStage = stage
        }
        try {
            ensureCurrentGeneration()
            val coalescedFailureAt = lastSelectionFailureAtMs[route.dcId] ?: 0L
            if (selectionWaitedMs >= 100L && coalescedFailureAt >= selectionWaitStarted) {
                record("mtproto_dc_probe_coalesced_failure", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "wait_ms" to selectionWaitedMs.toString(),
                    "result_age_ms" to (android.os.SystemClock.elapsedRealtime() - coalescedFailureAt).coerceAtLeast(0L).toString(),
                ))
                throw IOException("MTPROTO_DC_PROBE_COALESCED_FAILURE")
            }
            val admission = circuitBreaker.acquire()
            if (!admission.allowed) {
                // An OPEN circuit must suppress all network work, including
                // cached-route connects, until its one bounded half-open probe.
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "reason" to (admission.reason ?: "circuit_open"),
                    "remaining_ms" to admission.remainingMs.toString(),
                ))
                throw IOException("MTPROTO_CIRCUIT_OPEN")
            }
            // Mark the admission immediately: even diagnostic/logging exceptions
            // must release a HALF_OPEN reservation through onSkipped() in finally.
            upstreamAttemptStarted = true
            if (admission.halfOpen) {
                val snapshot = circuitBreaker.snapshot()
                record("mtproto_relay_circuit_half_open_probe", details = mapOf(
                    "dc" to route.dcId.toString(),
                    "wait_ms" to snapshot.waitMs.toString(),
                    "failures" to snapshot.failures.toString(),
                ))
            }

            // Route readiness is advisory only. The first real upstream socket
            // attempt below is authoritative; synthetic DNS failure cannot reject
            // an otherwise valid Obfuscated2 client session.

            // Reuse a known-good route only after circuit admission. A half-open
            // admission grants exactly one cached-route attempt or WSS candidate race.
            var lastError: Throwable? = null

            // An explicitly configured classic MTProxy is the preferred upstream.
            // Its socket still uses the selected route binding: physical Network in
            // DIRECT_ONLY, AWG Network in AWG_ONLY, and AUTO's verified selection.
            if (mtProxyEndpoint != null) {
                try {
                    val selected = openCandidateSession(
                        TelegramTransportId.MTPROXY,
                        route,
                        clientHandshake,
                    )
                    ensureCurrentGeneration()
                    val recovered = if (!deferCircuitSuccessUntilProbe) circuitBreaker.onSuccess() else 0
                    record("mtproto_relay_transport_selected", details = mapOf(
                        "transport" to "mtproxy",
                        "dc" to route.dcId.toString(),
                        "endpoint" to mtProxyEndpoint.normalizedHost,
                        "stage" to "mtproxy_tcp_connected",
                    ))
                    if (recovered > 0) record("mtproto_relay_circuit_recovered", details = mapOf(
                        "transport" to "mtproxy",
                        "dc" to route.dcId.toString(),
                        "endpoint" to mtProxyEndpoint.normalizedHost,
                        "failures" to recovered.toString(),
                    ))
                    selectionSucceeded = true
                    lastSelectionFailureAtMs.remove(route.dcId)
                    recordDcDiagnosticSummary(route.dcId, "selected", "transport_connected", selected.transport.transportId.name.lowercase())
                    return selected
                } catch (error: Exception) {
                    ensureCurrentGeneration()
                    if (isRouteBindingFailure(error)) {
                        throw IOException("MTPROTO_ROUTE_BIND_FAILED", error)
                    }
                    noteRemoteFailure(failureStage(error))
                    lastError = error
                    record("mtproto_mtproxy_endpoint_failed", "WARN", mapOf(
                        "dc" to route.dcId.toString(),
                        "endpoint" to mtProxyEndpoint.normalizedHost,
                        "reason" to error.javaClass.simpleName,
                        "detail" to (error.message ?: "no_message").take(100),
                        "fallback" to "telegram_wss",
                    ))
                }
            }

            val cached = MtProtoLastGoodRouteStore.load(eventContext, route.dcId)
            if (cached != null) {
                try {
                    val selected = openLastGood(cached)
                    selectionSucceeded = true
                    lastSelectionFailureAtMs.remove(route.dcId)
                    recordDcDiagnosticSummary(route.dcId, "selected", "transport_connected", selected.transport.transportId.name.lowercase())
                    return selected
                } catch (error: Exception) {
                    ensureCurrentGeneration()
                    noteRemoteFailure(failureStage(error))
                    MtProtoLastGoodRouteStore.remove(eventContext, route.dcId)
                    record("mtproto_last_good_route_failed", "WARN", mapOf(
                        "dc" to route.dcId.toString(), "candidate_host" to cached.host,
                        "candidate_ip" to cached.ip, "reason" to error.javaClass.simpleName,
                    ))
                }
            }

            var targetResolutionFailureStage: String? = null
            val targets = buildList {
                route.websocketHosts.forEachIndexed { hostIndex, host ->
                    // Keep the curated DC2 IPv4 candidates, but always add addresses
                    // from the selected Android Network DNS result. IPv6 is admitted
                    // only for DIRECT; AWG source verification is still IPv4-only.
                    val pinnedIpv4 = if (hostIndex == 0) route.websocketIpv4Candidates else emptyList()
                    val resolved = try {
                        val allResolved = resolveHost(host)
                        val permitted = allResolved.filter {
                            it is java.net.Inet4Address ||
                                (allowIpv6DirectRoute && routeLabel.startsWith("direct") && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it))
                        }
                        if (allResolved.isNotEmpty() && permitted.isEmpty() && targetResolutionFailureStage == null) {
                            targetResolutionFailureStage = "candidate_policy"
                        }
                        permitted
                    } catch (error: Exception) {
                        // This catch surrounds DNS only; a resolver timeout is
                        // DNS, not a TCP connect timeout. Preserve explicit local
                        // route-binding failures separately.
                        val stage = if (
                            error.message.orEmpty().contains("VPN_SOCKET_ROUTE_BIND_FAILED") ||
                            error.message.orEmpty().contains("MTPROTO_ROUTE_BIND_FAILED")
                        ) "route_binding" else "dns"
                        if (failureStageRank(stage) > failureStageRank(targetResolutionFailureStage) ||
                            targetResolutionFailureStage == null
                        ) targetResolutionFailureStage = stage
                        emptyList()
                    }
                    val ipv4 = (pinnedIpv4 + resolved.filterIsInstance<java.net.Inet4Address>()
                        .mapNotNull { it.hostAddress }).distinct()
                    val ipv6 = resolved.filterIsInstance<java.net.Inet6Address>()
                        .mapNotNull { it.hostAddress }.distinct()
                    // Interleave families so a slow IPv4 path cannot postpone the
                    // first IPv6 attempt behind several three-second timeouts.
                    repeat(maxOf(ipv4.size, ipv6.size)) { index ->
                        if (index < ipv4.size) add(ProbeTarget(host, ipv4[index]))
                        if (index < ipv6.size) add(ProbeTarget(host, ipv6[index]))
                    }
                }
            }.distinctBy { "${it.host}|${it.address}" }

            if (targets.isNotEmpty()) {
                record("mtproto_transport_attempt_started", details = mapOf(
                    "transport" to "wss", "dc" to route.dcId.toString(),
                    "stage" to "websocket_upgrade_race",
                ))
                val winner = raceWebSocketCandidates(
                    route,
                    targets,
                    bypassNegativeCache = admission.halfOpen,
                )
                if (winner != null) {
                    lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] = false
                    lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId] = false
                    try {
                        // Reuse the exact socket that won HTTP 101. Do not close it
                        // and reconnect, otherwise the race would not reduce latency.
                        val selected = openCandidateSession(
                            TelegramTransportId.WSS,
                            route.copy(websocketHosts = listOf(winner.target.host)),
                            clientHandshake,
                            winner.target.address,
                            preconnectedTransport = winner.transport,
                        )
                        ensureCurrentGeneration()
                        MtProtoLastGoodRouteStore.save(
                            eventContext, route.dcId, winner.target.host, winner.target.address,
                            TelegramTransportId.WSS.name.lowercase(),
                        )
                        lastKnownGoodByDc[route.dcId] = TelegramTransportId.WSS
                        lastKnownGoodWebSocketByDc[route.dcId] = winner.target.host
                        val recovered = if (!deferCircuitSuccessUntilProbe) circuitBreaker.onSuccess() else 0
                        record("mtproto_relay_transport_selected", details = mapOf(
                            "transport" to "wss", "dc" to route.dcId.toString(),
                            "candidate_host" to winner.target.host, "candidate_ip" to winner.target.address,
                            "stage" to "websocket_upgrade",
                        ))
                        if (recovered > 0) record("mtproto_relay_circuit_recovered", details = mapOf(
                            "transport" to "wss", "dc" to route.dcId.toString(),
                            "candidate_host" to winner.target.host, "failures" to recovered.toString(),
                        ))
                        selectionSucceeded = true
                        lastSelectionFailureAtMs.remove(route.dcId)
                        recordDcDiagnosticSummary(route.dcId, "selected", "websocket_upgrade", "wss", winner.target.host)
                        return selected
                    } catch (error: Exception) {
                        runCatching { winner.transport.close() }
                        ensureCurrentGeneration()
                        // TCP/TLS/HTTP-101 already succeeded; failure while sending
                        // the MTProto init is a post-upgrade transport failure.
                        noteRemoteFailure("mtproto_handshake")
                        lastError = IOException("MTPROTO_HANDSHAKE_FAILED", error)
                    }
                } else {
                    val raceStage = lastWebSocketRaceFailureStageByDc[route.dcId] ?: "unknown"
                    lastError = if (lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] == true) {
                        IOException("MTPROTO_NEGATIVE_CACHE_ONLY")
                    } else {
                        IOException("MTPROTO_WSS_CANDIDATES_FAILED:$raceStage")
                    }
                    noteRemoteFailure(raceStage)
                    if (routeLabel.contains("direct", ignoreCase = true) &&
                        lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId] == true
                    ) {
                        val cycles = directTcpTimeoutCycles.incrementAndGet()
                        record("mtproto_direct_tcp_timeout_cycle", "WARN", mapOf(
                            "dc" to route.dcId.toString(), "consecutive_cycles" to cycles.toString(),
                            "all_addresses_timed_out" to "true",
                        ))
                        if (cycles >= 3L) {
                            directUnavailableUntilMs.set(android.os.SystemClock.elapsedRealtime() + 60_000L)
                            publishDirectUnavailable()
                            record("mtproto_direct_unavailable", "ERROR", mapOf(
                                "dc" to route.dcId.toString(), "retry_in_ms" to "60000",
                                "recommendation" to if (mtProxyEndpoint != null) "check_mtproxy_endpoint" else "configure_mtproxy_endpoint",
                            ))
                            // This was a real all-address TCP failure even though the
                            // network-wide DIRECT cooldown stops the remaining fallbacks.
                            noteRemoteFailure("tcp_connect")
                            val backoff = circuitBreaker.onFailure()
                            circuitOutcomeRecorded = true
                            record("mtproto_relay_circuit_opened", "WARN", mapOf(
                                "dc" to route.dcId.toString(),
                                "failures" to backoff.failures.toString(),
                                "retry_in_ms" to backoff.waitMs.toString(),
                                "stage" to "tcp_connect",
                                "reason" to "direct_unavailable_cooldown",
                            ))
                            // Stop this attempt as well: the cooldown covers every
                            // direct transport, including an optional native-TCP fallback.
                            throw IOException("MTPROTO_DIRECT_UNAVAILABLE_COOLDOWN")
                        }
                    } else if (routeLabel.contains("direct", ignoreCase = true)) {
                        directTcpTimeoutCycles.set(0L)
                    }
                }
            } else {
                val stage = targetResolutionFailureStage ?: "dns"
                lastWebSocketRaceFailureStageByDc[route.dcId] = stage
                lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId] = false
                lastError = IOException("MTPROTO_WSS_NO_CANDIDATES:$stage")
            }

            // A handover invalidates this entire attempt; do not continue into
            // another transport or mutate the freshly reset circuit breaker.
            ensureCurrentGeneration()

            // Native TCP is an explicit opt-in. A physical-network fallback must
            // never inherit an unbound direct route merely because WSS failed.
            if (allowDirectTcpFallback) {
                try {
                    val selected = openCandidateSession(
                        TelegramTransportId.NATIVE_TCP, route, clientHandshake,
                    )
                    try { ensureCurrentGeneration() } catch (stale: Exception) {
                        runCatching { selected.transport.close() }
                        throw stale
                    }
                    if (!deferCircuitSuccessUntilProbe) circuitBreaker.onSuccess()
                    record("mtproto_relay_transport_selected", details = mapOf(
                        "transport" to "native_tcp", "dc" to route.dcId.toString(),
                        "candidate_ip" to route.fallbackIpv4, "stage" to "tcp_connected",
                    ))
                    selectionSucceeded = true
                    lastSelectionFailureAtMs.remove(route.dcId)
                    recordDcDiagnosticSummary(route.dcId, "selected", "transport_connected", selected.transport.transportId.name.lowercase())
                    return selected
                } catch (error: Exception) {
                    noteRemoteFailure(failureStage(error))
                    lastError = error
                }
            } else {
                record("mtproto_direct_tcp_fallback_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "reason" to "explicit_opt_in_required",
                ))
            }

            if (lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] == true &&
                (lastError?.message == "MTPROTO_NEGATIVE_CACHE_ONLY" || lastError?.message == "MTPROTO_TCP_ENDPOINT_COOLDOWN")
            ) {
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "reason" to "negative_cache",
                ))
                if (observedRemoteFailureStage == null) {
                    throw IOException("MTPROTO_DC_SKIPPED_NEGATIVE_CACHE", lastError)
                }
                // A cached-route/MTProxy attempt may already have reached the
                // remote endpoint before the remaining WSS targets were skipped.
                // Preserve that real failure instead of erasing it as a cache skip.
                lastError = IOException(
                    "MTPROTO_WSS_CANDIDATES_FAILED:$observedRemoteFailureStage",
                    lastError,
                )
            }

            if (observedRemoteFailureStage != null) {
                val stage = observedRemoteFailureStage ?: failureStage(lastError)
                val backoff = circuitBreaker.onFailure()
                circuitOutcomeRecorded = true
                record("mtproto_relay_all_transports_failed", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "retry_in_ms" to backoff.waitMs.toString(),
                    "stage" to stage,
                    "last_error" to (lastError?.javaClass?.simpleName ?: "unknown"),
                ))
                record("mtproto_relay_circuit_opened", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "failures" to backoff.failures.toString(),
                    "retry_in_ms" to backoff.waitMs.toString(),
                    "stage" to stage,
                    "reason" to (lastError?.javaClass?.simpleName ?: "unknown"),
                ))
                recordDcDiagnosticSummary(
                    route.dcId, "failed", stage,
                    lastError?.javaClass?.simpleName ?: "unknown",
                )
            } else {
                val skipped = circuitBreaker.onSkipped()
                circuitOutcomeRecorded = true
                record("mtproto_relay_circuit_probe_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "stage" to failureStage(lastError),
                    "reason" to "no_remote_transport_failure",
                    "state" to skipped.state.name.lowercase(),
                    "failures" to skipped.failures.toString(),
                ))
                recordDcDiagnosticSummary(
                    route.dcId, "skipped", failureStage(lastError),
                    lastError?.javaClass?.simpleName ?: "unknown",
                )
            }
            throw IOException("MTPROTO_ALL_UPSTREAM_TRANSPORTS_FAILED", lastError)
        } finally {
            if (upstreamAttemptStarted && !selectionSucceeded) {
                if (!circuitOutcomeRecorded) {
                    val skipped = circuitBreaker.onSkipped()
                    record("mtproto_relay_circuit_probe_skipped", "WARN", mapOf(
                        "dc" to route.dcId.toString(),
                        "reason" to "attempt_aborted_before_remote_verdict",
                        "state" to skipped.state.name.lowercase(),
                        "failures" to skipped.failures.toString(),
                    ))
                }
                lastSelectionFailureAtMs[route.dcId] = android.os.SystemClock.elapsedRealtime()
            }
            selectionLock.unlock()
        }
    }

    private data class ConnectedWebSocketCandidate(
        val target: ProbeTarget,
        val transport: RelayTransport,
    )

    /** Race at most three live TCP+TLS+HTTP-101 connections, staggered by 250 ms. */
    private fun raceWebSocketCandidates(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        targets: List<ProbeTarget>,
        bypassNegativeCache: Boolean = false,
    ): ConnectedWebSocketCandidate? {
        // The single half-open attempt is allowed to re-check candidates that
        // were cached during the previous outage; otherwise a negative cache
        // can outlive the circuit and prevent recovery.
        lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] = false
        lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId] = false
        lastWebSocketRaceFailureStageByDc.remove(route.dcId)
        val eligible = targets.filterNot { target ->
            val failed = !bypassNegativeCache &&
                MtProtoWsFailureCache.isFailed(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)
            if (failed) record("mtproto_ws_candidate_skipped_negative_cache", "WARN", mapOf(
                "endpoint" to target.host, "address" to target.address,
                "retry_in_ms" to MtProtoWsFailureCache.remainingMillis(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle).toString(),
            ))
            failed
        }.take(3)
        if (eligible.isEmpty()) {
            lastWebSocketRaceSkippedNegativeCacheByDc[route.dcId] = targets.isNotEmpty()
            lastWebSocketRaceFailureStageByDc[route.dcId] =
                if (targets.isNotEmpty()) "negative_cache" else "dns"
            return null
        }

        val pool = Executors.newFixedThreadPool(eligible.size)
        val completion = java.util.concurrent.ExecutorCompletionService<ConnectedWebSocketCandidate?>(pool)
        val claimed = AtomicBoolean(false)
        val failedCandidates = java.util.concurrent.atomic.AtomicInteger(0)
        val tcpTimeoutCandidates = java.util.concurrent.atomic.AtomicInteger(0)
        val highestFailureStage = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val futures = mutableListOf<java.util.concurrent.Future<ConnectedWebSocketCandidate?>>()
        try {
            eligible.forEachIndexed { index, target ->
                futures += completion.submit(java.util.concurrent.Callable {
                    if (index > 0) Thread.sleep(index * 250L)
                    val ipv6Target = target.address.contains(":")
                    val ipv6Permitted = allowIpv6DirectRoute && routeLabel.startsWith("direct")
                    if (ipv6Target && !ipv6Permitted) {
                        highestFailureStage.compareAndSet(null, "candidate_policy")
                        record("mtproto_ws_candidate_skipped_ipv6_policy", "WARN", mapOf(
                            "dc" to route.dcId.toString(),
                            "candidate_host" to target.host,
                            "reason" to "ipv6_not_permitted_for_route",
                        ))
                        return@Callable null
                    }
                    val connector = MtProtoTlsWebSocketConnector(
                        prepareSocket = prepareSocket,
                        connectTimeoutMillis = 3_000,
                        eventContext = eventContext,
                        verifyConnected = verifyConnected,
                        resolveHost = resolveHost,
                        useNegativeCache = !bypassNegativeCache,
                        tlsHandshakeTimeoutMillis = 2_000,
                        dcId = route.dcId,
                        // The target was admitted by connectRelay's selected-physical-
                        // Network IPv6 policy. Re-apply that decision when the
                        // connector resolves the literal candidate address.
                        allowIpv6 = ipv6Target && ipv6Permitted,
                        cacheNetworkHandle = cacheNetworkHandle,
                    )
                    try {
                        val connection = connector.connect(host = target.host, path = route.websocketPath, connectAddress = target.address)
                        val opened = WebSocketRelayTransport(connection)
                        if (claimed.compareAndSet(false, true)) {
                            ConnectedWebSocketCandidate(target, opened)
                        } else {
                            runCatching { opened.close() }
                            null
                        }
                    } catch (error: Exception) {
                        failedCandidates.incrementAndGet()
                        val failedStage = failureStage(error)
                        highestFailureStage.updateAndGet { previous ->
                            if (failureStageRank(failedStage) > failureStageRank(previous)) failedStage
                            else previous ?: failedStage
                        }
                        if (failedStage == "tcp_connect" && hasSocketTimeoutCause(error)) tcpTimeoutCandidates.incrementAndGet()
                        record("mtproto_ws_candidate_failed", "WARN", mapOf(
                            "dc" to route.dcId.toString(), "candidate_host" to target.host,
                            "candidate_ip" to target.address, "stage" to failedStage,
                            "reason" to error.javaClass.simpleName,
                        ))
                        null
                    }
                })
            }
            repeat(futures.size) {
                val result = try {
                    completion.take().get()
                } catch (_: java.util.concurrent.ExecutionException) {
                    null
                }
                if (result != null) return result
            }
            lastWebSocketRaceAllTcpTimeoutsByDc[route.dcId] = eligible.size == 3 &&
                failedCandidates.get() == eligible.size && tcpTimeoutCandidates.get() == eligible.size
            lastWebSocketRaceFailureStageByDc[route.dcId] = highestFailureStage.get() ?: "candidate_policy"
            return null
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("MTPROTO_WSS_RACE_INTERRUPTED", interrupted)
        } finally {
            futures.forEach { it.cancel(true) }
            pool.shutdownNow()
        }
    }

    private fun openCandidateSession(
        candidate: TelegramTransportId,
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
        connectAddress: String = "",
        preconnectedTransport: RelayTransport? = null,
    ): SelectedRelayTransport {
        val session = MtProtoCryptoSession.create(clientHandshake, settings.secretBytes())
            ?: throw IOException("MTPROTO_SESSION_INIT_FAILED")
        var transport: RelayTransport? = null
        var proxySession: MtProxyCryptoSession? = null
        try {
            when (candidate) {
                TelegramTransportId.WSS,
                TelegramTransportId.NATIVE_TCP -> {
                    val openedTransport = preconnectedTransport ?: if (candidate == TelegramTransportId.WSS) {
                        connectWebSocket(route, connectAddress)
                    } else {
                        connectTcpFallback(route)
                    }
                    transport = openedTransport
                    record("mtproto_relay_transport_connected", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "stage" to "socket_or_websocket_connected",
                    ))
                    openedTransport.send(session.relayInit)
                    record("mtproto_obfuscated2_client_init_sent", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to session.relayInit.size.toString(),
                        "stage" to "obfuscated2_client_init",
                    ))
                }
                TelegramTransportId.MTPROXY -> {
                    val endpoint = mtProxyEndpoint ?: throw IOException("MTPROXY_NOT_CONFIGURED")
                    val openedProxySession = MtProxyCryptoSession.create(session.clientInit, endpoint.secretBytes())
                    proxySession = openedProxySession
                    if (openedProxySession.transport != session.clientInit.transport) {
                        throw IOException("MTPROXY_TRANSPORT_MISMATCH")
                    }
                    val openedTransport = connectMtProxy(endpoint, route)
                    transport = openedTransport
                    record("mtproto_relay_transport_connected", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "stage" to "mtproxy_tcp_connected",
                        "endpoint" to endpoint.normalizedHost,
                    ))
                    openedTransport.send(openedProxySession.proxyInit)
                    record("mtproto_obfuscated2_client_init_sent", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to openedProxySession.proxyInit.size.toString(),
                        "stage" to "mtproxy_obfuscated2_client_init",
                    ))
                }
            }
            val selectedTransport = transport ?: throw IOException("MTPROTO_TRANSPORT_NOT_OPEN")
            return SelectedRelayTransport(selectedTransport, session, proxySession)
        } catch (error: Exception) {
            runCatching { transport?.close() }
            throw error
        }
    }

    private fun connectWebSocket(route: com.kotestrategyz.core.MtProtoDcRoute, connectAddress: String = ""): RelayTransport {
        val connector = MtProtoTlsWebSocketConnector(
            prepareSocket = prepareSocket,
            connectTimeoutMillis = 3_000,
            eventContext = eventContext,
            verifyConnected = verifyConnected,
            resolveHost = resolveHost,
            useNegativeCache = true,
            tlsHandshakeTimeoutMillis = 2_000,
            dcId = route.dcId,
            allowIpv6 = allowIpv6DirectRoute && routeLabel.startsWith("direct"),
            cacheNetworkHandle = cacheNetworkHandle,
        )
        val preferredHost = lastKnownGoodWebSocketByDc[route.dcId]
        val orderedHosts = buildList {
            if (preferredHost != null && preferredHost in route.websocketHosts) add(preferredHost)
            route.websocketHosts.filterNot { it == preferredHost }.forEach(::add)
        }
        var lastError: Exception? = null
        for (host in orderedHosts) {
            try { return WebSocketRelayTransport(connector.connect(host, route.websocketPath, if (host == route.websocketHosts.firstOrNull()) connectAddress.ifBlank { host } else host)) }
            catch (error: Exception) { lastError = error; android.util.Log.i(TAG, "Telegram WS endpoint failed: $host", error) }
        }
        throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED", lastError)
    }

    private data class ProbeTarget(val host: String, val address: String)
    private data class ProbeOutcome(val target: ProbeTarget, val passed: Boolean, val error: Throwable?)

    /** Sequential WSS probing; no parallel races or transport cooling in simple mode. */
    private fun probeWebSocketTargetsSequential(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        targets: List<ProbeTarget>,
        diagnostics: MutableList<String>,
        probeTransport: MtProtoTransport,
        isMedia: Boolean,
        onAttemptStarted: () -> Unit,
    ): ProbeTarget? {
        for (target in targets) {
            if (!settings.simpleUpstreamMode && MtProtoWsFailureCache.isFailed(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)) {
                val remaining = MtProtoWsFailureCache.remainingMillis(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)
                diagnostics += "wss@${target.address}:NEGATIVE_CACHE"
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "reason" to "negative_cache", "remaining_ms" to remaining.toString(),
                ))
                continue
            }
            onAttemptStarted()
            val attempt = runCatching { probeCandidate(TelegramTransportId.WSS, route, target, probeTransport, isMedia) }
            if (attempt.getOrDefault(false)) {
                diagnostics += "wss@${target.address}:OK"
                return target
            }
            val error = attempt.exceptionOrNull()
            diagnostics += "wss@${target.address}:FAIL"
            record("mtproto_ws_candidate_failed", "WARN", mapOf(
                "dc" to route.dcId.toString(),
                "candidate_host" to target.host,
                "candidate_ip" to target.address,
                "stage" to failureStage(error),
                "reason" to (error?.javaClass?.simpleName ?: "unknown"),
            ))
            if (isRouteBindingFailure(error)) throw IOException("MTPROTO_ROUTE_BIND_FAILED", error)
        }
        return null
    }

    /**
     * Bounded staggered WSS probing is reserved for advanced mode. Simple upstream
     * mode must never enter this path: it uses the deterministic sequential probe.
     */
    private fun probeWebSocketTargetsStaggered(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        targets: List<ProbeTarget>,
        diagnostics: MutableList<String>,
        probeTransport: MtProtoTransport,
        isMedia: Boolean,
        onAttemptStarted: () -> Unit,
    ): ProbeTarget? {
        if (settings.simpleUpstreamMode) throw IOException("MTPROTO_STAGGERED_DISABLED_IN_SIMPLE_MODE")
        val eligible = targets.filter { target ->
            if (!MtProtoWsFailureCache.isFailed(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)) {
                true
            } else {
                val remaining = MtProtoWsFailureCache.remainingMillis(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)
                diagnostics += "wss@${target.address}:NEGATIVE_CACHE"
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "reason" to "negative_cache", "remaining_ms" to remaining.toString(),
                ))
                false
            }
        }
        if (eligible.isEmpty()) return null

        val pool = Executors.newFixedThreadPool(minOf(eligible.size, 4))
        val completion = java.util.concurrent.ExecutorCompletionService<ProbeOutcome>(pool)
        val futures = mutableListOf<java.util.concurrent.Future<ProbeOutcome>>()
        try {
            eligible.forEachIndexed { index, target ->
                futures += completion.submit(java.util.concurrent.Callable {
                    if (index > 0) Thread.sleep(index * 300L)
                    onAttemptStarted()
                    try {
                        ProbeOutcome(target, probeCandidate(TelegramTransportId.WSS, route, target, probeTransport, isMedia), null)
                    } catch (error: Throwable) {
                        ProbeOutcome(target, false, error)
                    }
                })
            }
            repeat(futures.size) {
                val outcome = completion.take().get()
                if (outcome.passed) {
                    diagnostics += "wss@${outcome.target.address}:OK"
                    record("mtproto_wss_staggered_winner", details = mapOf(
                        "dc" to route.dcId.toString(), "host" to outcome.target.host,
                        "address" to outcome.target.address, "stagger_ms" to "300",
                    ))
                    return outcome.target
                }
                diagnostics += "wss@${outcome.target.address}:FAIL"
                record("mtproto_ws_candidate_failed", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "candidate_host" to outcome.target.host,
                    "candidate_ip" to outcome.target.address,
                    "stage" to failureStage(outcome.error),
                    "reason" to (outcome.error?.javaClass?.simpleName ?: "unknown"),
                ))
                if (isRouteBindingFailure(outcome.error)) {
                    throw IOException("MTPROTO_ROUTE_BIND_FAILED", outcome.error)
                }
            }
            return null
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("MTPROTO_WSS_PROBE_INTERRUPTED", interrupted)
        } finally {
            futures.forEach { it.cancel(true) }
            pool.shutdownNow()
            pool.awaitTermination(250, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    /** Health means an encrypted req_pq received resPQ with the exact same nonce. */
    private fun probeCandidate(
        candidate: TelegramTransportId,
        route: com.kotestrategyz.core.MtProtoDcRoute,
        target: ProbeTarget,
        transport: MtProtoTransport,
        isMedia: Boolean,
    ): Boolean {
        if (!settings.simpleUpstreamMode && MtProtoWsFailureCache.isFailed(eventContext, route.dcId, target.host, target.address, networkHandle = cacheNetworkHandle)) {
            throw IOException("MTPROTO_CANDIDATE_NEGATIVE_CACHED")
        }
        val upstream = when (candidate) {
            TelegramTransportId.WSS ->
                connectWebSocket(route.copy(websocketHosts = listOf(target.host)), target.address)
            TelegramTransportId.NATIVE_TCP -> connectTcpFallback(route)
            TelegramTransportId.MTPROXY -> return false
        }
        try {
            val secret = settings.secretBytes()
            // The local client init is secret-based only for Telegram -> KSZ.
            // Rebuild a separate no-secret obfuscated2 session for the real DC.
            val clientInit = MtProtoProbeHandshake.create(secret, route.dcId, transport, isMedia)
            val session = MtProtoCryptoSession.create(clientInit, secret)
                ?: throw IOException("MTPROTO_CANDIDATE_SESSION_INIT_FAILED")
            val nonce = MtProtoPlainProbe.newNonce()
            val plainReqPq = MtProtoPlainProbe.buildReqPq(transport, nonce)
            val reqPq = session.encryptToTelegram(plainReqPq)
            upstream.setReadTimeout(if (settings.simpleUpstreamMode) 3_000 else 7_000)
            com.kotestrategyz.core.MtProtoCandidateProbe.writeUpstream(
                session = session,
                transport = transport,
                encryptedReqPq = reqPq,
                plainReqPq = plainReqPq,
                websocket = candidate == TelegramTransportId.WSS,
                send = upstream::send,
            )
            val encryptedReply = upstream.receiveExactly(MtProtoPlainProbe.minReplySize(transport))
            val decoded = session.decryptFromTelegram(encryptedReply)
            if (!MtProtoPlainProbe.isResPq(decoded, transport, nonce)) {
                throw IOException("INVALID_TELEGRAM_MTPROTO_RESPPQ")
            }
            record("mtproto_candidate_probe_succeeded", details = mapOf(
                "transport" to candidate.name.lowercase(),
                "dc" to route.dcId.toString(),
                "address" to target.address,
                "result" to "resPQ_nonce_matched",
            ))
            return true
        } catch (error: Exception) {
            // The upstream transport is already connected here; any failure
            // in req_pq/resPQ send, read, decrypt or nonce validation is MTProto.
            val stage = "mtproto_handshake"
            record("mtproto_candidate_probe_failed", "WARN", mapOf(
                "transport" to candidate.name.lowercase(),
                "dc" to route.dcId.toString(),
                "address" to target.address,
                "stage" to stage,
                "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(100),
            ))
            if (error.message.orEmpty().contains("MTPROTO_HANDSHAKE_FAILED")) throw error
            throw IOException("MTPROTO_HANDSHAKE_FAILED", error)
        } finally {
            runCatching { upstream.close() }
        }
    }

    private fun connectMtProxy(endpoint: MtProxyEndpoint, route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val resolvedAddresses = try {
            resolveHost(endpoint.normalizedHost)
        } catch (error: Exception) {
            throw IOException("MTPROXY_DNS_FAILED", error)
        }
        val addresses = resolvedAddresses.filter {
            it is java.net.Inet4Address ||
                (allowIpv6DirectRoute && routeLabel.startsWith("direct") && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it))
        }
        if (addresses.isEmpty()) {
            val failure = if (resolvedAddresses.isEmpty()) "MTPROXY_NO_IP_ADDRESS" else "MTPROXY_NO_ALLOWED_ADDRESS"
            throw IOException(failure)
        }
        var lastError: Exception? = null
        var lastFailureStage = "dns"
        for (address in addresses) {
            val socket = Socket()
            var failureStage = "socket_prepare"
            try {
                if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
                socket.tcpNoDelay = true
                failureStage = "tcp_connect"
                socket.connect(InetSocketAddress(address, endpoint.port), connectTimeoutMillis)
                if (verifyConnected != null && !verifyConnected.invoke(socket)) {
                    failureStage = "route_binding"
                    throw IOException("VPN_SOCKET_LEAK_BLOCKED")
                }
                socket.soTimeout = 0
                record("mtproto_mtproxy_endpoint_connected", details = mapOf(
                    "endpoint" to endpoint.normalizedHost,
                    "address" to address.hostAddress.orEmpty(),
                    "port" to endpoint.port.toString(),
                    "dc" to route.dcId.toString(),
                ))
                return TcpRelayTransport(socket, { result ->
                    record("mtproto_mtproxy_first_byte", details = mapOf(
                        "endpoint" to endpoint.normalizedHost,
                        "dc" to route.dcId.toString(),
                        "result" to result,
                    ))
                }, TelegramTransportId.MTPROXY)
            } catch (error: Exception) {
                lastError = error
                lastFailureStage = failureStage
                record("mtproto_mtproxy_endpoint_failed", "WARN", mapOf(
                    "endpoint" to endpoint.normalizedHost,
                    "dc" to route.dcId.toString(),
                    "stage" to failureStage,
                    "reason" to error.javaClass.simpleName,
                ))
                runCatching { socket.close() }
            }
        }
        throw IOException("MTPROXY_CONNECT_FAILED:$lastFailureStage", lastError)
    }

    private fun connectTcpFallback(route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val endpointKey = MtProtoEndpointKey(
            networkGeneration = "$routeLabel:${upstreamGeneration.get()}",
            dcId = route.dcId,
            transport = TelegramTransportId.NATIVE_TCP,
            hostname = "telegram-dc${route.dcId}",
            address = route.fallbackIpv4,
            port = route.port,
        )
        val remainingCooldownMs = tcpEndpointHealth.remainingCooldownMs(endpointKey)
        if (remainingCooldownMs > 0L && !tcpEndpointHealth.shouldProbeDuringCooldown(endpointKey)) {
            record("mtproto_tcp_endpoint_skipped_negative_cache", "WARN", mapOf(
                "dc" to route.dcId.toString(),
                "endpoint" to route.fallbackIpv4,
                "retry_in_ms" to remainingCooldownMs.toString(),
                "network_generation" to upstreamGeneration.get().toString(),
                "reason" to "negative_cache",
            ))
            throw IOException("MTPROTO_TCP_ENDPOINT_COOLDOWN")
        }

        val timeoutMs = if (settings.simpleUpstreamMode) {
            3_000
        } else {
            tcpEndpointHealth.connectTimeoutMillis(endpointKey)
        }
        record("mtproto_tcp_fallback_started", "WARN", mapOf(
            "endpoint" to route.fallbackIpv4,
            "dc" to route.dcId.toString(),
            "timeout_ms" to timeoutMs.toString(),
            "network_generation" to upstreamGeneration.get().toString(),
        ))
        val socket = Socket()
        val connectStartedAtMs = android.os.SystemClock.elapsedRealtime()
        var failureStage = "socket_prepare"
        try {
            // Binding/source-verification errors are local route failures and must
            // never increment the remote endpoint's TCP failure threshold.
            if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
            socket.tcpNoDelay = true
            try {
                failureStage = "tcp_connect"
                socket.connect(InetSocketAddress(route.fallbackIpv4, route.port), timeoutMs)
            } catch (error: Exception) {
                val failureKind = when (error) {
                    is SocketTimeoutException -> MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT
                    is ConnectException -> if (error.message.orEmpty().contains("refused", ignoreCase = true)) {
                        MtProtoEndpointFailureKind.TCP_CONNECTION_REFUSED
                    } else null
                    else -> null
                }
                if (failureKind != null) {
                    val snapshot = tcpEndpointHealth.recordFailure(endpointKey, failureKind)
                    record("mtproto_tcp_endpoint_failure", "WARN", mapOf(
                        "dc" to route.dcId.toString(),
                        "endpoint" to route.fallbackIpv4,
                        "failure_kind" to failureKind.name.lowercase(),
                        "consecutive_failures" to snapshot.consecutiveFailures.toString(),
                        "retry_in_ms" to snapshot.remainingCooldownMs.toString(),
                        "network_generation" to upstreamGeneration.get().toString(),
                    ))
                }
                throw error
            }
            val connectElapsedMs = android.os.SystemClock.elapsedRealtime() - connectStartedAtMs
            if (verifyConnected != null) {
                failureStage = "route_binding"
                if (!verifyConnected.invoke(socket)) throw IOException("VPN_SOCKET_LEAK_BLOCKED")
                failureStage = "tcp_connect"
            }
            // Learn latency only after the selected route's source address is verified.
            val endpointSnapshot = tcpEndpointHealth.recordConnectSuccess(endpointKey, connectElapsedMs)
            socket.soTimeout = 0
            record("mtproto_tcp_fallback_connected", details = mapOf(
                "endpoint" to route.fallbackIpv4,
                "dc" to route.dcId.toString(),
                "stage" to "tcp_connect",
                "connect_elapsed_ms" to connectElapsedMs.toString(),
                "connect_timeout_ms" to timeoutMs.toString(),
                "next_connect_timeout_ms" to endpointSnapshot.connectTimeoutMillis.toString(),
                "connect_ewma_ms" to (endpointSnapshot.ewmaConnectLatencyMs?.toString() ?: "warming_up"),
            ))
            return TcpRelayTransport(socket, { result ->
                record("mtproto_tcp_fallback_data", details = mapOf(
                    "endpoint" to route.fallbackIpv4,
                    "dc" to route.dcId.toString(),
                    "stage" to "first_byte",
                    "result" to result,
                ))
            })
        } catch (error: Exception) {
            record("mtproto_tcp_fallback_failed", "WARN", mapOf(
                "endpoint" to route.fallbackIpv4,
                "dc" to route.dcId.toString(),
                "stage" to failureStage,
                "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(120),
            ))
            runCatching { socket.close() }
            throw error
        }
    }

    override fun close() {
        synchronized(listenerLifecycleLock) {
            closeInternal("requested")
        }
    }

    /**
     * Must be called under listenerLifecycleLock. Always closes the socket even
     * when running was already cleared by an earlier failure.
     */
    private fun closeInternal(reason: String) {
        val wasRunning = running.getAndSet(false)
        val server = listener
        listener = null
        runCatching { server?.close() }

        clients.keys.toList().forEach { client -> runCatching { client.close() } }
        clients.clear()

        val workerPool = handlers
        workerPool.shutdownNow()
        runCatching { workerPool.awaitTermination(2, TimeUnit.SECONDS) }

        val thread = acceptThread
        acceptThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            runCatching { thread.join(2_000) }
        }

        if (listenerOwners[settings.port] === this) {
            listenerOwners.remove(settings.port)
        }
        if (wasRunning || server != null || thread != null) {
            record("mtproto_listener_stopped", details = mapOf(
                "port" to settings.port.toString(),
                "reason" to reason,
            ))
        }
    }

    private data class SelectedRelayTransport(
        val transport: RelayTransport,
        val session: MtProtoCryptoSession,
        val mtProxySession: MtProxyCryptoSession?,
    )

    private interface RelayTransport : Closeable {
        val isWebSocket: Boolean
        val transportId: TelegramTransportId
        fun setReadTimeout(timeoutMillis: Int)
        fun send(data: ByteArray)
        fun receiveExactly(count: Int): ByteArray
        fun receive(): ByteArray?
    }

    private class WebSocketRelayTransport(
        private val socket: MtProtoWebSocketConnection,
    ) : RelayTransport {
        private var pending = ByteArray(0)
        override val isWebSocket = true
        override val transportId = TelegramTransportId.WSS
        override fun setReadTimeout(timeoutMillis: Int) = socket.setReadTimeout(timeoutMillis)
        override fun send(data: ByteArray) = socket.sendBinary(data)
        override fun receiveExactly(count: Int): ByteArray {
            require(count > 0)
            val collected = java.io.ByteArrayOutputStream(count)
            while (collected.size() < count) {
                val chunk = receive() ?: throw IOException("MTPROTO_RELAY_EOF")
                val needed = count - collected.size()
                collected.write(chunk, 0, minOf(needed, chunk.size))
                if (chunk.size > needed) pending = chunk.copyOfRange(needed, chunk.size)
            }
            return collected.toByteArray()
        }
        override fun receive(): ByteArray? {
            if (pending.isNotEmpty()) {
                val chunk = pending
                pending = ByteArray(0)
                return chunk
            }
            return socket.receiveMessage()
        }
        override fun close() = socket.close()
    }

    private class TcpRelayTransport(
        private val socket: Socket,
        private val onFirstByte: (String) -> Unit,
        override val transportId: TelegramTransportId = TelegramTransportId.NATIVE_TCP,
    ) : RelayTransport {
        private val firstByteReported = AtomicBoolean(false)
        override val isWebSocket = false
        override fun setReadTimeout(timeoutMillis: Int) {
            socket.soTimeout = timeoutMillis
        }
        override fun send(data: ByteArray) {
            socket.getOutputStream().write(data)
            socket.getOutputStream().flush()
        }
        override fun receiveExactly(count: Int): ByteArray {
            val result = ByteArray(count)
            val input = socket.getInputStream()
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var offset = 0
            try {
                while (offset < count) {
                    val read = input.read(result, offset, count - offset)
                    if (read < 0) throw IOException("MTPROTO_RELAY_EOF")
                    if (read == 0) continue
                    offset += read
                    if (firstByteReported.compareAndSet(false, true)) {
                        onFirstByte("first_byte_received_${offset}_of_${count}")
                    }
                }
            } catch (error: java.net.SocketTimeoutException) {
                onFirstByte("timeout_${offset}_of_${count}_after_${android.os.SystemClock.elapsedRealtime() - startedAt}ms")
                throw error
            }
            return result
        }
        override fun receive(): ByteArray? {
            val buffer = ByteArray(16 * 1024)
            val count = socket.getInputStream().read(buffer)
            if (firstByteReported.compareAndSet(false, true)) onFirstByte(if (count < 0) "eof" else if (count == 0) "empty" else "received")
            return if (count < 0) null else buffer.copyOf(count)
        }
        override fun close() = socket.close()
    }

    /** DNS, TCP connect, TLS, and later protocol failures are separate verdict classes (ADR-0003). */
    private fun isRemoteCircuitFailureStage(stage: String?): Boolean =
        stage in setOf("tcp_connect", "transport_io", "tls_handshake", "websocket_upgrade", "mtproto_handshake")

    private fun failureStageRank(stage: String?): Int = when (stage) {
        "mtproto_handshake" -> 6
        "websocket_upgrade" -> 5
        "tls_handshake" -> 4
        "transport_io" -> 3
        "tcp_connect" -> 2
        "dns" -> 1
        else -> 0
    }

    private fun failureStage(error: Throwable?): String {
        var current = error
        while (current != null) {
            val message = current.message.orEmpty()
            if (message.contains("MTPROTO_TCP_ENDPOINT_COOLDOWN") ||
                message.contains("MTPROTO_DIRECT_UNAVAILABLE_COOLDOWN")
            ) return "endpoint_cooldown"
            if (message.contains("MTPROTO_DC_SKIPPED_NEGATIVE_CACHE") ||
                message.contains("MTPROTO_NEGATIVE_CACHE_ONLY")
            ) return "negative_cache"
            if (message.contains("MTPROTO_CIRCUIT_OPEN")) return "circuit_open"
            if (message.contains("MTPROTO_NO_VERIFIED_ROUTE_AVAILABLE")) return "route_unavailable"
            if (message.contains("MTPROTO_WS_NO_ALLOWED_ADDRESS") ||
                message.contains("MTPROXY_NO_ALLOWED_ADDRESS")
            ) return "candidate_policy"
            if (message.contains("MTPROTO_WS_DNS_FAILED") ||
                message.contains("MTPROXY_DNS_FAILED") ||
                message.contains("MTPROXY_NO_IP_ADDRESS") ||
                message.contains("MTPROTO_WS_NO_IP_ADDRESS") ||
                message.contains("MTPROTO_WS_NO_IPV4_ADDRESS") ||
                current is java.net.UnknownHostException
            ) return "dns"
            val encoded = Regex("(?:MTPROTO_WEBSOCKET_ROUTE_FAILED|MTPROTO_WSS_CANDIDATES_FAILED|MTPROTO_WSS_NO_CANDIDATES):([a-z_]+)")
                .find(message)?.groupValues?.getOrNull(1)
            if (encoded != null) return encoded
            if (message.contains("VPN_SOCKET_ROUTE_BIND_FAILED") ||
                message.contains("AWG_VPN_NETWORK_UNAVAILABLE") ||
                message.contains("AWG_ROUTE_NOT_READY") ||
                message.contains("MTPROTO_ROUTE_BIND_FAILED")
            ) return "route_binding"
            if (message.contains("MTPROTO_HANDSHAKE_FAILED")) return "mtproto_handshake"
            // SSL socket handshakes can surface read timeouts as SocketTimeoutException;
            // classify the enclosing TLS operation before generic socket failures.
            if (current is javax.net.ssl.SSLException) return "tls_handshake"
            // EOF after a transport was established is a failed MTProto exchange,
            // not an unclassified I/O error. Preserve connect-stage errors before the
            // broader SocketException check because ConnectException inherits it.
            if (current is EOFException) return "mtproto_handshake"
            val proxyStage = Regex("MTPROXY_CONNECT_FAILED:([a-z_]+)")
                .find(message)?.groupValues?.getOrNull(1)
            if (proxyStage != null) return proxyStage
            if (message.contains("MTPROXY_CONNECT_FAILED") ||
                message.contains("MTPROTO_TCP_ENDPOINT") ||
                current is SocketTimeoutException ||
                current is ConnectException
            ) return "tcp_connect"
            // Connection reset/broken pipe and similar established-socket failures
            // are remote transport verdicts for circuit-breaker policy.
            if (current is SocketException) return "transport_io"
            current = current.cause
        }
        return "unknown"
    }

    private fun hasSocketTimeoutCause(error: Throwable?): Boolean {
        var current = error
        while (current != null) {
            if (current is java.net.SocketTimeoutException) return true
            current = current.cause
        }
        return false
    }

    private fun directUnavailableRemainingMs(nowElapsedMs: Long): Long {
        val inMemoryUntil = directUnavailableUntilMs.get()
        if (inMemoryUntil > nowElapsedMs) return inMemoryUntil - nowElapsedMs
        val context = eventContext ?: return 0L
        val wallUntil = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
            .getLong("ksz_mtproto_direct_unavailable_until_wall", 0L)
        val remaining = (wallUntil - System.currentTimeMillis()).coerceAtLeast(0L)
        if (remaining > 0L) {
            directUnavailableUntilMs.set(nowElapsedMs + remaining)
            return remaining
        }
        if (wallUntil != 0L) clearDirectUnavailable()
        return 0L
    }

    private fun publishDirectUnavailable() {
        val context = eventContext ?: return
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("ksz_mtproto_direct_unavailable", true)
            .putLong("ksz_mtproto_direct_unavailable_until_wall", System.currentTimeMillis() + 60_000L)
            .apply()
    }

    private fun clearDirectUnavailable() {
        val context = eventContext ?: return
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("ksz_mtproto_direct_unavailable", false)
            .remove("ksz_mtproto_direct_unavailable_until_wall")
            .apply()
    }

    private fun isRouteBindingFailure(error: Throwable?): Boolean {
        var current = error
        while (current != null) {
            val message = current.message.orEmpty()
            if (message.contains("VPN_SOCKET_ROUTE_BIND_FAILED") ||
                message.contains("AWG_VPN_NETWORK_UNAVAILABLE") ||
                message.contains("AWG_ROUTE_NOT_READY")) return true
            current = current.cause
        }
        return false
    }

    private fun allowClientSession(address: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        var allowed = true
        clientRateWindows.compute(address) { _, previous ->
            val window = previous ?: ClientRateWindow(now, 0)
            synchronized(window) {
                if (now - window.startedAtMs >= 1_000L) { window.startedAtMs = now; window.count = 0 }
                window.count++
                allowed = window.count <= 5
            }
            window
        }
        if (clientRateWindows.size > 2_048) clientRateWindows.entries.removeIf { now - it.value.startedAtMs > 60_000L }
        return allowed
    }

    private fun recordSessionRateIfDue() {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = lastStatsAtMs.get()
        if (now - previous < 5_000L || !lastStatsAtMs.compareAndSet(previous, now)) return
        val count = acceptedSinceStats.getAndSet(0L)
        val elapsed = if (previous == 0L) 5_000L else (now - previous).coerceAtLeast(1L)
        record("mtproto_sessions_per_sec", details = mapOf(
            "sessions_per_sec" to String.format(java.util.Locale.US, "%.2f", count * 1_000.0 / elapsed),
            "window_ms" to elapsed.toString(), "active_sessions" to clients.size.toString(),
        ))
    }

    private fun classifyFirstBytes(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0x16.toByte() && bytes[1] == 0x03.toByte()) return "tls_clienthello"
        val prefix = bytes.take(8).toByteArray().toString(Charsets.US_ASCII)
        if (listOf("GET ", "POST ", "HEAD ", "PUT ", "OPTIONS", "CONNECT ").any { prefix.startsWith(it) }) return "http"
        return "obfuscated_random"
    }

    private fun transportTagGuess(diagnosis: com.kotestrategyz.core.MtProtoHandshakeDiagnosis): String = when {
        diagnosis.abridgedMarkerValid -> "abridged"
        diagnosis.intermediateMarkerValid -> "intermediate"
        diagnosis.paddedIntermediateMarkerValid -> "padded_intermediate"
        else -> "unknown"
    }

    private fun recordDcDiagnosticSummary(
        dcId: Int,
        outcome: String,
        stage: String,
        transportOrReason: String,
        candidateHost: String = "",
    ) {
        val details = mutableMapOf(
            "dc" to dcId.toString(),
            "outcome" to outcome,
            "stage" to stage,
        )
        if (outcome == "selected") details["transport"] = transportOrReason
        else details["reason"] = transportOrReason
        if (candidateHost.isNotBlank()) details["candidate_host"] = candidateHost
        record("mtproto_dc_diagnostic_summary", if (outcome == "selected") "INFO" else "WARN", details)
    }

    private fun record(event: String, level: String = "INFO", details: Map<String, String> = emptyMap()) {
        eventContext?.let { KszEventLog.record(it, event, level, mapOf("route" to routeLabel) + details) }
    }

    companion object {
        private fun newHandlerPool(maxWorkers: Int): ExecutorService = ThreadPoolExecutor(
            maxWorkers, maxWorkers, 0L, TimeUnit.MILLISECONDS,
            ArrayBlockingQueue<Runnable>((maxWorkers * 2).coerceAtLeast(16)),
            { runnable -> Thread(runnable, "KSZ-MTProto-Session").apply { isDaemon = true } },
            ThreadPoolExecutor.AbortPolicy(),
        )
        private const val TAG = "KSZ-MTProto"
        private const val TCP_FALLBACK_DELAY_MS = 2_000L
        private const val MIN_ROUTE_SELECTION_WAIT_MS = 12_000L
        // Extra allowance for route selection/cleanup beyond the owner's probe budget.
        private const val PROBE_WAITER_GRACE_MS = 10_000L
        private val listenerLifecycleLock = Any()
        private val listenerOwners = mutableMapOf<Int, MtProtoProxyServer>()
    }
}
