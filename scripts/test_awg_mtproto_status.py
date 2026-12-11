#!/usr/bin/env python3
"""Regression checks for exact AmneziaWG binding, relay status and network recovery."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
service = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaMtProtoRelayService.kt").read_text(encoding="utf-8")
server = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt").read_text(encoding="utf-8")
activity = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
connector = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoTlsWebSocketConnector.kt").read_text(encoding="utf-8")
tls_matrix = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/TelegramTlsMatrixProbe.kt").read_text(encoding="utf-8")
route_catalog = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoDcRouteCatalog.kt").read_text(encoding="utf-8")
candidate_probe = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProtoCandidateProbe.kt").read_text(encoding="utf-8")

required_service = [
    "vpnSessionId",
    'vpnSessionId(caps) == "kszawg"',
    "vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp()",
    "single_vpn_fallback",
    "verifyAwgSocketSource",
    "getLinkProperties(awgNetwork)?.linkAddresses",
    "connectivity.allNetworks.forEach",
    "verifyConnected = { socket -> verifyAwgSocketSource(socket) }",
    "relayRestartMutex.withLock",
    "lastUnderlayRecoveryAt",
    "delay(1_500)",
    "ambiguous_vpn_networks",
    "awg_session_id_mismatch",
    "registerNetworkCallback(request, callback)",
    "onUnderlayNetworkChanged(",
    '"RECOVERING"',
    '"RECOVERY_FAILED"',
    '"ksz_mtproto_proxy_state"',
    '"ksz_mtproto_proxy_error"',
    '"ksz_mtproto_proxy_clients"',
]
missing = [item for item in required_service if item not in service]
if missing:
    raise SystemExit("Missing AmneziaWG/MTProto safeguards: " + "; ".join(missing))

# Existing underlay Networks must trigger recovery when link properties change,
# including address-family and resolver changes, not only when first discovered.
for item in [
    "data class UnderlaySnapshot",
    "override fun onLinkPropertiesChanged(",
    'updateUnderlay("link_properties", network, caps, connectivity)',
    "val hasIpv4 = addresses.any { it is java.net.Inet4Address",
    "val hasIpv6 = addresses.any { it is java.net.Inet6Address",
    'append("|dns=").append(dnsServers.joinToString(","))',
    "physicalNetworkDetails.values.none { it.validated }",
    '"WAITING_FOR_NETWORK"',
]:
    if item not in service:
        raise SystemExit(f"Physical underlay recovery misses link-change handling: {item}")
if "physicalNetworkIds" in service:
    raise SystemExit("Obsolete first-discovery-only underlay tracking remains")

if "connectRelay(route, handshake, parsed.transport, parsed.isMedia)" not in server:
    raise SystemExit("MTProto transport selection must receive the original client handshake")
if ("private val relaySelectionLock = java.util.concurrent.locks.ReentrantLock()" not in server and "private val relaySelectionLock = java.util.concurrent.locks.ReentrantLock(true)" not in server) or "relaySelectionLock.lock()" not in server or "relaySelectionLock.unlock()" not in server:
    raise SystemExit("MTProto transport candidate selection must be serialized with a dedicated lock")
if "openedTransport.send(session.relayInit)" not in server:
    raise SystemExit("Direct relay must send the 64-byte Obfuscated2 init upstream")
if "openedProxySession.proxyInit" not in server:
    raise SystemExit("Configured MTProxy candidate must send its Obfuscated2 init upstream")
if "receiveExactly(MtProtoHandshakeInspector.HANDSHAKE_SIZE)" in server:
    raise SystemExit("Live relay must not wait for a 64-byte server handshake before forwarding client data")
if "mtproto_obfuscated2_server_handshake_wait_started" in server:
    raise SystemExit("Obsolete server-handshake wait diagnostic remains in live relay")
if "mtproto_req_pq_sent" in server or "mtproto_transport_protocol_healthy" in server:
    raise SystemExit("Live client relay must not inject a synthetic req_pq health probe")
for item in [
    "for (host in orderedHosts)",
    "route.copy(websocketHosts = listOf(target.host))",
    "lastKnownGoodWebSocketByDc",
    '"candidate_host" to winner.host',
    "mtproto_obfuscated2_client_init_sent",
     "mtproto_relay_circuit_opened",
    "mtproto_relay_circuit_recovered",
    "timeout_",
]:
    if item not in server:
        raise SystemExit(f"MTProto handshake/circuit diagnostics are missing: {item}")
if "val session = MtProtoCryptoSession.create(clientHandshake, settings.secretBytes())" not in server:
    raise SystemExit("Each fallback candidate must get a fresh MTProto cipher session")

if "vpnNetworks.firstOrNull" in service[service.index("private fun prepareAwgSocket"):service.index("private fun recordRouteFailure")]:
    raise SystemExit("MTProto must not bind to the first arbitrary VPN network")

# AWG VPN Network lifecycle is independent from physical Wi-Fi/cellular handover.
for item in [
    "private val awgVpnNetworkDetails",
    "override fun onAvailable(network: Network)",
    "override fun onLost(network: Network)",
    "override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities)",
    "override fun onLinkPropertiesChanged(",
    "isSelectedAwgVpn(network, caps, connectivity)",
    "private fun onAwgVpnNetworkChanged(",
    "awgRouteChangePending.set(true)",
    "awgRouteChangePending.getAndSet(false)",
    '"mtproto_awg_vpn_network_changed"',
    "while (isActive)",
    '"WAITING_FOR_AWG"',
    '"awg_route_lost"',
    '"awg_route_restored"',
    "relay?.invalidateUpstreamSessions()",
    "relay?.resetUpstreamCircuitBreaker(",
]:
    if item not in service:
        raise SystemExit(f"MTProto relay does not recover independently from AWG VPN lifecycle changes: {item}")
if "while (isActive && AmneziaWgController.isRunning())" in service:
    raise SystemExit("MTProto watchdog still exits permanently when AWG briefly reports DOWN")

# Intentional user disconnect must still stop the relay before tearing down AWG.
controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
disconnect_start = controller.index("fun disconnect(context: Context? = null)")
# disconnect() is an expression-bodied synchronized block whose closing brace
# is currently at column zero; do not assume a four-space function brace.
disconnect_end = controller.index("\n}", disconnect_start)
disconnect_body = controller[disconnect_start:disconnect_end]
if disconnect_body.index("AmneziaMtProtoRelayService.stop") > disconnect_body.index("activeBackend.setState(tunnel, Tunnel.State.DOWN, null)"):
    raise SystemExit("Intentional AWG disconnect must stop the MTProto relay before taking down the VPN")
if "AmneziaMtProtoRelayService.start(context.applicationContext)" not in controller:
    raise SystemExit("Successful AWG startup no longer starts the local MTProto relay")

if "vpnNetworks.singleOrNull()?.first" in service:
    raise SystemExit("Android 10+ must log and guard the single-VPN fallback using AWG state")

if '"source"' not in (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8"):
    raise SystemExit("Event log must allow-list source and VPN address count")
for item in ['"vpn_ipv4_addresses_unavailable"', '"vpn_socket_source_mismatch"', '"vpn_address_count"', 'filterIsInstance<java.net.Inet4Address>()']:
    if item not in service:
        raise SystemExit(f"MTProto source verification is missing: {item}")
if service.index("connectivity.allNetworks.forEach") > service.index("connectivity.registerNetworkCallback(request, callback)"):
    raise SystemExit("Physical networks must be seeded before callback registration")

if "fun activeClientCount(): Int = clients.size" not in server:
    raise SystemExit("MTProto relay does not expose live accepted-client count")

for item in [
    "MtProtoWsFailureCache", "60_000L", "tlsHandshakeTimeoutMillis",
    "probeWebSocketTargetsStaggered", "Thread.sleep(index * 300L)",
    "MtProtoProbeHandshake.create(secret, route.dcId, transport, isMedia)",
    "connectRelay(route, handshake, parsed.transport, parsed.isMedia)",
    "connectRelay(route, handshake, parsed.transport, parsed.isMedia)",
    "MtProtoPacketSplitter(transport)",
    "MtProtoPlainProbe.isResPq(decoded, transport, nonce)",
    '"stage" to "resPQ_nonce_matched"',
    "mtproto_dc_diagnostic_summary",
]:
    if item not in server + connector + candidate_probe:
        raise SystemExit(f"End-to-end Telegram transport selection is missing: {item}")
if "websocketIpv4Candidates" not in route_catalog:
    raise SystemExit("DC2 WebSocket IP cross-test matrix is missing")

if "MtProtoCandidateProbe.writeUpstream(" not in server:
    raise SystemExit("Candidate probe must use the tested upstream wire writer")
if "send(session.relayInit.copyOf())" not in candidate_probe:
    raise SystemExit("Candidate probe must send the generated no-secret relay init upstream")
if "session.encryptToTelegram(plainReqPq)" not in server or "session.decryptFromTelegram(encryptedReply)" not in server:
    raise SystemExit("Candidate probe must use the production upstream cipher stream")
if "mtproto_ws_close_received" not in connector:
    raise SystemExit("WSS close code/reason diagnostics are missing")


callback_start = service.index("private fun onUnderlayNetworkChanged")
callback_end = service.index("@Synchronized", callback_start)
if "restartListener(" in service[callback_start:callback_end]:
    raise SystemExit("Underlay changes must not restart the loopback MTProto listener")
if "relay?.invalidateUpstreamSessions()" not in service[callback_start:callback_end]:
    raise SystemExit("Underlay changes must invalidate stale upstream sessions without replacing the listener")
if "fun invalidateUpstreamSessions(): Int" not in server or '"listener_preserved" to "true"' not in server:
    raise SystemExit("MTProto relay must close stale client/upstream sessions while preserving its loopback listener")

if "verifyConnected.invoke(socket)" not in server or "VPN_SOCKET_LEAK_BLOCKED" not in server:
    raise SystemExit("TCP fallback must verify the connected VPN source before use")

# Every upstream transport must bind before connect and verify the source after connect.
tcp_start = server.index("private fun connectTcpFallback")
tcp_end = server.index("override fun close()", tcp_start)
tcp_body = server[tcp_start:tcp_end]
if not (tcp_body.index("prepareSocket(socket)") < tcp_body.index("socket.connect(") < tcp_body.index("verifyConnected.invoke(socket)")):
    raise SystemExit("Native TCP must bind to AWG before connect and verify the source afterwards")
proxy_start = server.index("private fun connectMtProxy")
proxy_end = server.index("private fun connectTcpFallback", proxy_start)
proxy_body = server[proxy_start:proxy_end]
if not (proxy_body.index("resolveHost(endpoint.normalizedHost)") < proxy_body.index("prepareSocket(socket)") < proxy_body.index("socket.connect(") < proxy_body.index("verifyConnected.invoke(socket)")):
    raise SystemExit("MTProxy DNS/socket path must resolve through AWG and verify its bound source")
connector_body = connector[connector.index("fun connect("):]
if not (connector_body.index("prepareSocket(candidate)") < connector_body.index("candidate.connect(") < connector_body.index("verifyConnected.invoke(candidate)")):
    raise SystemExit("WSS must bind each fresh candidate socket to AWG before TCP/TLS")

if "resolveHost: (String) -> Array<InetAddress>" not in server:
    raise SystemExit("MTProto server does not accept a network-scoped DNS resolver")
if "resolveHost = resolveHost" not in server:
    raise SystemExit("MTProto server does not pass its DNS resolver to the connector")
if "resolveHost(connectAddress)" not in connector:
    raise SystemExit("WebSocket endpoint lookup bypasses the injected VPN DNS resolver")
if "resolveAwgHost(host)" not in service or "network.getAllByName(host)" not in service:
    raise SystemExit("AmneziaWG MTProto DNS is not resolved through the selected VPN Network")
if "AWG_VPN_NETWORK_UNAVAILABLE_FOR_DNS" not in service:
    raise SystemExit("MTProto DNS must fail closed instead of silently using physical-network DNS")

if "verifyConnected.invoke(candidate)" not in connector or connector.index("verifyConnected.invoke(candidate)") > connector.index("createSocket(candidate"):
    raise SystemExit("WebSocket source must be verified before TLS starts")

for item in ['"Клиенты Telegram: ${mtClients}"', '"Причина: ${mtError}"', '"RECOVERING"']:
    if item not in activity:
        raise SystemExit(f"AmneziaWG screen is missing MTProto status field: {item}")

probe = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyHealthProbe.kt").read_text(encoding="utf-8")
upgrade_builder = (root / "core/src/main/kotlin/com/kotestrategyz/core/WebSocketUpgradeRequest.kt").read_text(encoding="utf-8")
if re.search(r"\\\\[rn]", connector) or re.search(r"\\\\[rn]", upgrade_builder):
    raise SystemExit("Kotlin sources must not contain double-escaped CR/LF sequences")
if "WebSocketUpgradeRequest.buildUpgradeRequest(path, host, key)" not in connector:
    raise SystemExit("WSS connector must use the tested HTTP Upgrade request builder")
if "write(init + firstPacket)" not in probe:
    raise SystemExit("MTProto health probe must send obfuscated2 init and req_pq before reading")
if probe.index("write(init + firstPacket)") > probe.index("readExact(connected"):
    raise SystemExit("MTProto health probe reads before sending its initial bytes")
if "MtProtoHandshakeInspector" in probe or "mtproto_probe_server_handshake_received" in probe:
    raise SystemExit("MTProto probe must not wait for a server handshake before client init")

mtproxy_crypto = (root / "core/src/main/kotlin/com/kotestrategyz/core/MtProxyCryptoSession.kt").read_text(encoding="utf-8")
mtproxy_endpoint = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProxyEndpoint.kt").read_text(encoding="utf-8")
mtproxy_store = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProxyEndpointStore.kt").read_text(encoding="utf-8")
for item in [
    "private fun openCandidateSession", "mtProxySession?.encryptToProxy(plain)",
    "mtProxySession?.decryptFromProxy(encrypted)", "connectMtProxy(endpoint, route)",
]:
    if item not in server:
        raise SystemExit(f"MTProto end-to-end transport selection is missing: {item}")
for item in [
    "MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE", "SHA-256",
    "encryptedInit.copyOfRange(56, 64)", "fun encryptToProxy", "fun decryptFromProxy",
]:
    if item not in mtproxy_crypto:
        raise SystemExit(f"MTProxy obfuscation implementation is missing: {item}")
for item in [
    "IDN.toASCII", "secretHex.matches", "forcesPaddedIntermediate",
]:
    if item not in mtproxy_endpoint:
        raise SystemExit(f"MTProxy endpoint validation is missing: {item}")
for item in [
    "AES/GCM/NoPadding", "AndroidKeyStore", "PREF_KEY",
]:
    if item not in mtproxy_store:
        raise SystemExit(f"MTProxy credentials are not protected at rest: {item}")
if "MtProxyEndpointStore(prefs).load()" not in service:
    raise SystemExit("Relay service does not load the user-configured MTProxy endpoint")
if "showMtProxyDialog()" not in activity or "Настроить внешний MTProxy" not in activity:
    raise SystemExit("Telegram UI does not expose MTProxy configuration")

event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
for item in ["healthProbeMutex.withLock", "timeoutMillis: Int = 25_000", "physicalNetworkDetails", '"kind" to kind', '"validated" to validated.toString()']:
    if item not in service:
        raise SystemExit(f"MTProto probe serialization / underlay diagnostics missing: {item}")
for item in ["for (candidate in candidates)", "mtproto_transport_attempt_started", "mtproto_tcp_fallback_connected", '"stage" to "connect"', '"stage" to "first_byte"']:
    if item not in server:
        raise SystemExit(f"MTProto sequential fallback / TCP stage diagnostics missing: {item}")
for item in ['failureStage = "tcp_connect"', 'failureStage = "tls_handshake"', 'failureStage = "websocket_upgrade"', 'mtproto_ws_tls_ready', 'mtproto_ws_upgrade_succeeded']:
    if item not in connector:
        raise SystemExit(f"WebSocket stage diagnostics missing: {item}")
if "val deadline = started + timeoutMillis" not in probe or "remainingTimeout(deadline)" not in probe:
    raise SystemExit("MTProto local health probe does not enforce one total timeout deadline")

if "for (address in ipv4.distinctBy" not in connector or "failureStage = \"tls_handshake\"" not in connector:
    raise SystemExit("WSS must retry the complete TCP/TLS/Upgrade chain for each IPv4 address")
for item in [
    "mtproto_ws_tls_client_hello_started",
    "mtproto_ws_tls_handshake_failed",
    "mtproto_ws_upgrade_response_received",
    "mtproto_ws_upgrade_succeeded",
]:
    if item not in connector:
        raise SystemExit(f"WSS TLS/HTTP Upgrade diagnostics are missing: {item}")
if "runWebSocketUpgradeProbe" not in tls_matrix or "network.getAllByName(name)" not in tls_matrix:
    raise SystemExit("Telegram alternate endpoints must be tested through VPN-scoped WebSocket Upgrade")
if 'val sibling = "kws${data.websocketDc}-1.web.telegram.org"' not in route_catalog:
    raise SystemExit("DC-specific WSS sibling fallback is missing")
if 'append("GET ").append(path).append(" HTTP/1.1\\r\\n")' not in upgrade_builder:
    raise SystemExit("WebSocket Upgrade builder must emit real CRLF delimiters")
if "buildsHttpUpgradeWithRealCrLfTerminators" not in (root / "core/src/test/kotlin/com/kotestrategyz/core/WebSocketUpgradeRequestTest.kt").read_text(encoding="utf-8"):
    raise SystemExit("WebSocket Upgrade request must have a CRLF unit test")
if "candidate.close()" not in connector or "mtproto_ws_tls_ready" not in connector:
    raise SystemExit("WSS TLS retry must close failed sockets and log TLS completion")
if "AWG_ROUTE_NOT_READY_AFTER_UNDERLAY_CHANGE" not in service or "mtproto_awg_route_ready_after_handover" not in service:
    raise SystemExit("AWG handover must wait for the new VPN route before probing")
if "for (attempt in 1..3)" not in service or "timeoutMillis = 8_000" not in service:
    raise SystemExit("AWG handover must retry short protocol probes on fresh sockets")


# TLS diagnostics: four-cell matrix, control hostname and alternate Telegram frontends.
tls_matrix = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/TelegramTlsMatrixProbe.kt").read_text(encoding="utf-8")
for item in [
    "ProbeCase(bindToVpn = false, tls12Only = false)",
    "ProbeCase(bindToVpn = false, tls12Only = true)",
    "ProbeCase(bindToVpn = true, tls12Only = false)",
    "ProbeCase(bindToVpn = true, tls12Only = true)",
    "network.bindSocket(socket)", "SOURCE_NOT_AWG_VPN",
    "secureSocket.enabledProtocols = arrayOf(\"TLSv1.2\")",
    "mtproto_tls_matrix_result", "remainingTimeout(started)",
    "TLS_MATRIX_DEADLINE_EXCEEDED", '"yes" else "no"',
    'private const val CONTROL_HOST = "www.cloudflare.com"',
    '"kws1.web.telegram.org"', '"kws3.web.telegram.org"',
    '"kws4.web.telegram.org"', '"kws5.web.telegram.org"',
    '"kws2-1.web.telegram.org"', '"zws2.web.telegram.org"', '"venus.web.telegram.org"',
    '"kind" to kind', '"host" to host', '"address" to addressText',
    'runTarget(context, network, vpnIpv4, CONTROL_HOST, "control", matrixCases)',
]:
    if item not in tls_matrix:
        raise SystemExit(f"TLS diagnostics are missing: {item}")
event_log = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/KszEventLog.kt").read_text(encoding="utf-8")
if '"host"' not in event_log:
    raise SystemExit("TLS diagnostic event log must preserve the tested hostname")
activity_text = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgActivity.kt").read_text(encoding="utf-8")
if "TLS-диагностика Telegram + контроль" not in activity_text:
    raise SystemExit("AmneziaWG screen has no expanded TLS diagnostics action")

print("AmneziaWG source verification, MTProto status, recovery and TLS matrix: OK")
