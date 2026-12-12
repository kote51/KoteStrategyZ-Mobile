package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.MtProtoCircuitBreaker
import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoPacketSplitter
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoTransport
import com.kotestrategyz.core.MtProxyCryptoSession
import com.kotestrategyz.core.TelegramTransportId
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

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
) : Closeable {
    private val clientSlots = Semaphore(maxConcurrentClients.also { require(it in 1..256) })
    private val running = AtomicBoolean(false)
    @Volatile private var handlers: ExecutorService = Executors.newCachedThreadPool()
    private val clients = ConcurrentHashMap<Socket, Boolean>()
    // Exactly one transport-selection chain may be in flight.
    private val relaySelectionLock = java.util.concurrent.locks.ReentrantLock(true)
    private val circuitBreakers = ConcurrentHashMap<Int, MtProtoCircuitBreaker>()
    private fun circuitBreakerFor(dcId: Int): MtProtoCircuitBreaker =
        circuitBreakers.getOrPut(dcId) {
            MtProtoCircuitBreaker(nowMs = { android.os.SystemClock.elapsedRealtime() })
        }
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    private val lastKnownGoodByDc = ConcurrentHashMap<Int, TelegramTransportId>()
    private val lastKnownGoodWebSocketByDc = ConcurrentHashMap<Int, String>()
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
            if (handlers.isShutdown) handlers = Executors.newCachedThreadPool()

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
                                runCatching { client.close() }
                                continue
                            }
                            clients[client] = true
                            try {
                                workerPool.execute {
                                    try {
                                        handleClient(client)
                                    } finally {
                                        clients.remove(client)
                                        clientSlots.release()
                                        runCatching { client.close() }
                                    }
                                }
                            } catch (rejected: RejectedExecutionException) {
                                clients.remove(client)
                                clientSlots.release()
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

    /** True only while the loopback socket is bound and its accept loop is alive. */
    fun isRunning(): Boolean {
        val server = listener ?: return false
        val thread = acceptThread ?: return false
        return running.get() && server.isBound && !server.isClosed && thread.isAlive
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
        lastKnownGoodByDc.clear()
        lastKnownGoodWebSocketByDc.clear()
        MtProtoWsFailureCache.clearAll()
        record("mtproto_relay_circuit_reset", details = mapOf("reason" to reason))
    }

    fun invalidateUpstreamSessions(): Int {
        val active = clients.keys.toList()
        active.forEach { client -> runCatching { client.close() } }
        record("mtproto_upstream_sessions_invalidated", details = mapOf(
            "sessions" to active.size.toString(),
            "listener_preserved" to "true",
        ))
        return active.size
    }

    private fun handleClient(client: Socket) {
        var transport: RelayTransport? = null
        val internalHealthProbe = MtProtoInternalProbeRegistry.consume(client.port)
        val sessionStartedAt = android.os.SystemClock.elapsedRealtime()
        val clientBytes = AtomicLong(0L)
        val upstreamBytes = AtomicLong(0L)
        val closeReason = AtomicReference("active")
        try {
            client.soTimeout = 10_000
            val handshake = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
            DataInputStream(client.getInputStream()).readFully(handshake)
            val parsed = MtProtoHandshakeInspector.inspect(handshake, settings.secretBytes())
                ?: throw IOException("INVALID_MTPROTO_HANDSHAKE")
            val route = MtProtoDcRouteCatalog.route(parsed.dcId, parsed.isMedia)
                ?: throw IOException("UNSUPPORTED_TELEGRAM_DC")
            val selected = connectRelay(route, handshake, parsed.transport, parsed.isMedia)
            val relayTransport = selected.transport
            val session = selected.session
            val mtProxySession = selected.mtProxySession
            transport = relayTransport
            record("mtproto_client_session_started", details = mapOf(
                "dc" to parsed.dcId.toString(),
                "transport" to parsed.transport.name,
                "client_type" to if (internalHealthProbe) "health_probe" else "telegram",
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
                        if (count < 0) {
                            closeReason.compareAndSet("active", "client_eof")
                            break
                        }
                        if (count == 0) continue
                        clientBytes.addAndGet(count.toLong())
                        val encrypted = buffer.copyOf(count)
                        val plain = session.decryptFromClient(encrypted)
                        val relayEncrypted = mtProxySession?.encryptToProxy(plain) ?: session.encryptToTelegram(plain)
                        val packets = splitter?.split(relayEncrypted, plain) ?: listOf(relayEncrypted)
                        packets.forEach(relayTransport::send)
                    }
                    splitter?.flush()?.forEach(relayTransport::send)
                } catch (error: Exception) {
                    closeReason.compareAndSet("active", "client_" + error.javaClass.simpleName)
                    if (running.get()) android.util.Log.d(TAG, "MTProto client stream ended", error)
                } finally {
                    runCatching { relayTransport.close() }
                    runCatching { client.close() }
                }
            }, "KSZ-MTProto-Up")

            val relayToClient = Thread({
                try {
                    val output = client.getOutputStream()
                    while (running.get() && !client.isClosed) {
                        val encrypted = relayTransport.receive()
                        if (encrypted == null) {
                            closeReason.compareAndSet("active", "upstream_eof")
                            break
                        }
                        upstreamBytes.addAndGet(encrypted.size.toLong())
                        val plain = mtProxySession?.decryptFromProxy(encrypted) ?: session.decryptFromTelegram(encrypted)
                        val toClient = session.encryptToClient(plain)
                        output.write(toClient)
                        output.flush()
                    }
                } catch (error: Exception) {
                    closeReason.compareAndSet("active", "upstream_" + error.javaClass.simpleName)
                    if (running.get()) android.util.Log.d(TAG, "MTProto relay stream ended", error)
                } finally {
                    runCatching { relayTransport.close() }
                    runCatching { client.close() }
                }
            }, "KSZ-MTProto-Down")

            clientToRelay.isDaemon = true
            relayToClient.isDaemon = true
            clientToRelay.start()
            relayToClient.start()
            clientToRelay.join()
            relayToClient.join()
        } catch (error: Exception) {
            recordSessionFailure(error)
            if (running.get()) android.util.Log.w(TAG, "MTProto session rejected", error)
        } finally {
            runCatching { transport?.close() }
            runCatching { client.close() }
            // A failed pre-relay attempt is already represented by the aggregated
            // failure event. Emit "closed" only for a session that reached a relay.
            if (transport != null) {
                val closeEvent = if (internalHealthProbe) {
                    "mtproto_health_probe_session_closed"
                } else {
                    "mtproto_client_session_closed"
                }
                record(closeEvent, details = mapOf(
                    "client_type" to if (internalHealthProbe) "health_probe" else "telegram",
                    "close_reason" to closeReason.get(),
                    "session_ms" to (android.os.SystemClock.elapsedRealtime() - sessionStartedAt).toString(),
                    "client_bytes" to clientBytes.get().toString(),
                    "upstream_bytes" to upstreamBytes.get().toString(),
                    "transport" to (transport?.let { if (it.isWebSocket) "wss" else "tcp" } ?: "unknown"),
                ))
            }
        }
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


    /** Select the first transport whose socket/TLS/Upgrade connection succeeds. */
    private fun connectRelay(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
        probeTransport: MtProtoTransport,
        isMedia: Boolean,
    ): SelectedRelayTransport {
        relaySelectionLock.lock()
        try {
            val circuitBreaker = circuitBreakerFor(route.dcId)
            val admission = circuitBreaker.acquire()
            if (!admission.allowed) {
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(),
                    "reason" to (admission.reason ?: "circuit_open"),
                    "remaining_ms" to admission.remainingMs.toString(),
                ))
                throw IOException("MTPROTO_CIRCUIT_OPEN")
            }
            if (admission.halfOpen) {
                val snapshot = circuitBreaker.snapshot()
                record("mtproto_relay_circuit_half_open_probe", details = mapOf(
                    "dc" to route.dcId.toString(), "wait_ms" to snapshot.waitMs.toString(),
                    "failures" to snapshot.failures.toString(),
                ))
            }

            var networkAttemptStarted = false
            var lastError: Throwable? = null
            val diagnostics = mutableListOf<String>()

            if (awaitUpstreamReady != null && !awaitUpstreamReady.invoke()) {
                circuitBreaker.onSkipped()
                record("mtproto_dc_diagnostic_summary", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "result" to "tunnel_down", "stage" to "L1",
                ))
                throw IOException("MTPROTO_TUNNEL_DOWN")
            }

            val configured = linkedSetOf(TelegramTransportId.WSS, TelegramTransportId.NATIVE_TCP).apply {
                if (!settings.simpleUpstreamMode && mtProxyEndpoint != null) add(TelegramTransportId.MTPROXY)
            }
            val candidates = if (settings.simpleUpstreamMode) {
                listOf(TelegramTransportId.WSS, TelegramTransportId.NATIVE_TCP)
            } else {
                com.kotestrategyz.core.TelegramTransportPolicy.orderedCandidates(
                    configured = configured, lastKnownGood = lastKnownGoodByDc[route.dcId],
                )
            }

            for (candidate in candidates) {
                record("mtproto_transport_attempt_started", details = mapOf(
                    "transport" to candidate.name.lowercase(), "dc" to route.dcId.toString(), "stage" to "end_to_end_probe",
                ))
                if (candidate == TelegramTransportId.MTPROXY) {
                    diagnostics += "mtproxy@configured:UNVERIFIED"
                    continue
                }
                val targets = if (candidate == TelegramTransportId.WSS) {
                    buildList {
                        route.websocketHosts.forEachIndexed { hostIndex, host ->
                            val ips = if (hostIndex == 0 && route.websocketIpv4Candidates.isNotEmpty()) {
                                route.websocketIpv4Candidates
                            } else {
                                runCatching {
                                    resolveHost(host).filterIsInstance<java.net.Inet4Address>().mapNotNull { it.hostAddress }
                                }.getOrDefault(emptyList())
                            }
                            ips.distinct().forEach { add(ProbeTarget(host, it)) }
                        }
                    }
                } else listOf(ProbeTarget("", route.fallbackIpv4))

                if (targets.isEmpty()) {
                    diagnostics += "${candidate.name.lowercase()}:NO_CANDIDATES"
                    continue
                }

                val winner = if (candidate == TelegramTransportId.WSS) {
                    try {
                        if (settings.simpleUpstreamMode) {
                            probeWebSocketTargetsSequential(route, targets, diagnostics, probeTransport, isMedia) {
                                networkAttemptStarted = true
                            }
                        } else {
                            // Advanced mode may race a bounded set of endpoints; the default
                            // simple mode above remains strictly sequential and cache-free.
                            networkAttemptStarted = true
                            probeWebSocketTargetsStaggered(route, targets, diagnostics, probeTransport, isMedia) {}
                        }
                    } catch (error: Exception) {
                        lastError = error
                        null
                    }
                } else {
                    targets.firstOrNull { target ->
                        if (!settings.simpleUpstreamMode && MtProtoWsFailureCache.isFailed(eventContext, target.address)) {
                            val remaining = MtProtoWsFailureCache.remainingMillis(eventContext, target.address)
                            diagnostics += "native_tcp@${target.address}:NEGATIVE_CACHE"
                            record("mtproto_dc_skipped", "WARN", mapOf(
                                "dc" to route.dcId.toString(), "reason" to "negative_cache", "remaining_ms" to remaining.toString(),
                            ))
                            false
                        } else {
                            networkAttemptStarted = true
                            val result = runCatching { probeCandidate(candidate, route, target, probeTransport, isMedia) }
                            val passed = result.getOrDefault(false)
                            diagnostics += "native_tcp@${target.address}:${if (passed) "OK" else "FAIL"}"
                            if (!passed) {
                                lastError = result.exceptionOrNull() ?: IOException("MTPROTO_RESPPQ_NOT_MATCHED")
                                if (!settings.simpleUpstreamMode && !isRouteBindingFailure(lastError)) {
                                    MtProtoWsFailureCache.markFailed(eventContext, target.address)
                                }
                            }
                            passed
                        }
                    }
                }
                if (winner == null) {
                    if (candidate == TelegramTransportId.WSS && targets.isNotEmpty()) {
                        lastError = IOException("MTPROTO_WSS_CANDIDATES_FAILED")
                    }
                    continue
                }
                val candidateRoute = if (candidate == TelegramTransportId.WSS) route.copy(websocketHosts = listOf(winner.host)) else route
                try {
                    val selected = openCandidateSession(candidate, candidateRoute, clientHandshake, winner.address)
                    lastKnownGoodByDc[route.dcId] = candidate
                    if (candidate == TelegramTransportId.WSS) lastKnownGoodWebSocketByDc[route.dcId] = winner.host
                    val recoveredFailures = circuitBreaker.onSuccess()
                    record("mtproto_dc_diagnostic_summary", details = mapOf(
                        "dc" to route.dcId.toString(), "tried" to diagnostics.joinToString(",").take(900), "result" to "connected",
                    ))
                    record("mtproto_relay_transport_selected", details = mapOf(
                        "transport" to candidate.name.lowercase(), "dc" to route.dcId.toString(),
                        "candidate_host" to winner.host, "candidate_ip" to winner.address, "stage" to "resPQ_nonce_matched",
                    ))
                    if (recoveredFailures > 0) record("mtproto_relay_circuit_recovered", details = mapOf(
                        "transport" to candidate.name.lowercase(), "dc" to route.dcId.toString(),
                        "candidate_host" to winner.host, "failures" to recoveredFailures.toString(),
                    ))
                    return selected
                } catch (error: Exception) {
                    lastError = error
                    diagnostics += "${candidate.name.lowercase()}@${winner.address}:LIVE_CONNECT_FAIL"
                    if (!settings.simpleUpstreamMode) MtProtoWsFailureCache.markFailed(eventContext, winner.address)
                    record("mtproto_transport_attempt_failed", "WARN", mapOf(
                        "transport" to candidate.name.lowercase(), "dc" to route.dcId.toString(),
                        "candidate_host" to winner.host, "candidate_ip" to winner.address,
                        "stage" to "live_connect_after_probe", "reason" to error.javaClass.simpleName,
                        "detail" to (error.message ?: "no_message").take(120),
                    ))
                }
            }

            if (isRouteBindingFailure(lastError)) {
                circuitBreaker.onSkipped()
                record("mtproto_dc_diagnostic_summary", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "tried" to diagnostics.joinToString(",").ifBlank { "route_bind_failed" }.take(900),
                    "result" to "tunnel_down", "stage" to "L1",
                ))
                throw IOException("MTPROTO_TUNNEL_DOWN", lastError)
            }

            if (networkAttemptStarted) {
                record("mtproto_dc_diagnostic_summary", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "tried" to diagnostics.joinToString(",").take(900), "result" to "dc_unreachable",
                ))
                val backoff = circuitBreaker.onFailure()
                record("mtproto_relay_all_transports_failed", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "retry_in_ms" to backoff.waitMs.toString(),
                    "last_error" to (lastError?.javaClass?.simpleName ?: "unknown"),
                ))
                record("mtproto_relay_circuit_opened", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "failures" to backoff.failures.toString(),
                    "retry_in_ms" to backoff.waitMs.toString(), "reason" to (lastError?.javaClass?.simpleName ?: "unknown"),
                ))
            } else {
                circuitBreaker.onSkipped()
                val reason = if (diagnostics.any { it.contains("NEGATIVE_CACHE") }) "negative_cache" else "no_candidates"
                record("mtproto_dc_skipped", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "reason" to reason, "remaining_ms" to "0",
                ))
                record("mtproto_dc_diagnostic_summary", "WARN", mapOf(
                    "dc" to route.dcId.toString(), "tried" to diagnostics.joinToString(",").ifBlank { "no_candidates" }.take(900),
                    "result" to "skipped",
                ))
            }
            throw IOException("MTPROTO_ALL_UPSTREAM_TRANSPORTS_FAILED", lastError)
        } finally {
            relaySelectionLock.unlock()
        }
    }

    private fun openCandidateSession(
        candidate: TelegramTransportId,
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
        connectAddress: String = "",
    ): SelectedRelayTransport {
        val session = MtProtoCryptoSession.create(clientHandshake, settings.secretBytes())
            ?: throw IOException("MTPROTO_SESSION_INIT_FAILED")
        var transport: RelayTransport? = null
        var proxySession: MtProxyCryptoSession? = null
        try {
            when (candidate) {
                TelegramTransportId.WSS,
                TelegramTransportId.NATIVE_TCP -> {
                    val openedTransport = if (candidate == TelegramTransportId.WSS) {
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
            connectTimeoutMillis = if (settings.simpleUpstreamMode) 3_000 else connectTimeoutMillis,
            eventContext = eventContext,
            verifyConnected = verifyConnected,
            resolveHost = resolveHost,
            useNegativeCache = !settings.simpleUpstreamMode,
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
            if (!settings.simpleUpstreamMode && MtProtoWsFailureCache.isFailed(eventContext, target.address)) {
                val remaining = MtProtoWsFailureCache.remainingMillis(eventContext, target.address)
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
            if (isRouteBindingFailure(error)) throw IOException("MTPROTO_ROUTE_BIND_FAILED", error)
            if (!settings.simpleUpstreamMode) MtProtoWsFailureCache.markFailed(eventContext, target.address)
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
            if (!MtProtoWsFailureCache.isFailed(eventContext, target.address)) {
                true
            } else {
                val remaining = MtProtoWsFailureCache.remainingMillis(eventContext, target.address)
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
                if (isRouteBindingFailure(outcome.error)) {
                    throw IOException("MTPROTO_ROUTE_BIND_FAILED", outcome.error)
                }
                MtProtoWsFailureCache.markFailed(eventContext, outcome.target.address)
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
        if (!settings.simpleUpstreamMode && MtProtoWsFailureCache.isFailed(eventContext, target.address)) {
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
            record("mtproto_candidate_probe_failed", "WARN", mapOf(
                "transport" to candidate.name.lowercase(),
                "dc" to route.dcId.toString(),
                "address" to target.address,
                "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(100),
            ))
            throw error
        } finally {
            runCatching { upstream.close() }
        }
    }

    private fun connectMtProxy(endpoint: MtProxyEndpoint, route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val addresses = try {
            resolveHost(endpoint.normalizedHost).filterIsInstance<java.net.Inet4Address>()
        } catch (error: Exception) {
            throw IOException("MTPROXY_DNS_FAILED", error)
        }
        if (addresses.isEmpty()) throw IOException("MTPROXY_NO_IPV4_ADDRESS")
        var lastError: Exception? = null
        for (address in addresses) {
            val socket = Socket()
            try {
                if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(address, endpoint.port), connectTimeoutMillis)
                if (verifyConnected != null && !verifyConnected.invoke(socket)) {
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
                runCatching { socket.close() }
            }
        }
        throw IOException("MTPROXY_CONNECT_FAILED", lastError)
    }

    private fun connectTcpFallback(route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        record("mtproto_tcp_fallback_started", "WARN", mapOf("endpoint" to route.fallbackIpv4, "dc" to route.dcId.toString()))
        val socket = Socket()
        try {
            if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(route.fallbackIpv4, route.port), if (settings.simpleUpstreamMode) 3_000 else connectTimeoutMillis)
            if (verifyConnected != null && !verifyConnected.invoke(socket)) throw IOException("VPN_SOCKET_LEAK_BLOCKED")
            socket.soTimeout = 0
            record("mtproto_tcp_fallback_connected", details = mapOf("endpoint" to route.fallbackIpv4, "dc" to route.dcId.toString(), "stage" to "connect"))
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
                "stage" to "connect",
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

    private fun record(event: String, level: String = "INFO", details: Map<String, String> = emptyMap()) {
        eventContext?.let { KszEventLog.record(it, event, level, details) }
    }

    companion object {
        private const val TAG = "KSZ-MTProto"
        private const val TCP_FALLBACK_DELAY_MS = 2_000L
        private val listenerLifecycleLock = Any()
        private val listenerOwners = mutableMapOf<Int, MtProtoProxyServer>()
    }
}
