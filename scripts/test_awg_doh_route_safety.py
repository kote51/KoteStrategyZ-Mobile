#!/usr/bin/env python3
"""Verify Android per-app routing and resolver socket lifecycle safety."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_doh_route_safety.py <prepared-engine-dir>")

root = Path(__file__).resolve().parents[1]
engine = Path(sys.argv[1])
controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")
proxy = (engine / "awg-tunnel/tools/libwg-go/amneziawg-go/device/ksz_doh_proxy.go").read_text(encoding="utf-8")
prepare = (root / "scripts/prepare-engine.sh").read_text(encoding="utf-8")
patcher = (root / "scripts/patch-awg-tun-inspector.py").read_text(encoding="utf-8")
proxy_tests = (root / "scripts/awg/ksz_doh_proxy_test.go").read_text(encoding="utf-8")
catalog = (root / "core/src/main/kotlin/com/kotestrategyz/core/DnsProviderCatalog.kt").read_text(encoding="utf-8")
awg_device = engine / "awg-tunnel/tools/libwg-go/amneziawg-go/device"
send_loop = (awg_device / "send.go").read_text(encoding="utf-8")
classifier = (awg_device / "ksz_live_classifier.go").read_text(encoding="utf-8")
classifier_tests = (awg_device / "ksz_live_classifier_test.go").read_text(encoding="utf-8")
device_source = (awg_device / "device.go").read_text(encoding="utf-8")
tcp_proxy = (root / "scripts/awg/ksz_tcp_dns_proxy.go").read_text(encoding="utf-8")
dns_cache = (root / "scripts/awg/ksz_dns_response_cache.go").read_text(encoding="utf-8")
dns_cache_tests = (root / "scripts/awg/ksz_dns_response_cache_test.go").read_text(encoding="utf-8")

required_controller = [
    "appPackage !in excludedApps",
    "includedApps.isEmpty() || appPackage in includedApps",
    "KSZ_DOH_REQUIRES_APP_INCLUDED_IN_AWG",
    "AllowedIPs alone cannot override Android's per-app VPN exclusion",
    "validateKszAppRouting(config, appPackage)",
    "validateKszAppRouting(parsed, context.applicationContext.packageName)",
]
missing = [item for item in required_controller if item not in controller]
if missing:
    raise SystemExit("AWG per-app route safety guard missing: " + ", ".join(missing))

if "DisableKeepAlives: true" not in proxy:
    raise SystemExit("DoH sockets must not be reused across AWG route/underlay changes")
if "ForceAttemptHTTP2: false" not in proxy:
    raise SystemExit("DoH transport must use non-multiplexed per-query sockets")
if "ForceAttemptHTTP2: true" in proxy:
    raise SystemExit("HTTP/2 connection reuse can retain a stale resolver route")
for item in (
    "kszDoHRouteProofContextKey{}",
    "DOH_AWG_TUN_ROUTE_NOT_OBSERVED",
    "device.kszDoHRouteProof.confirm(conn.LocalAddr(), conn.RemoteAddr(), time.Now())",
    "func (device *Device) kszObserveDoHBootstrapPacket",
):
    if item not in proxy:
        raise SystemExit("DoH TUN route proof contract missing: " + item)
if "device.kszObserveDoHBootstrapPacket(elem.packet)" not in patcher:
    raise SystemExit("DoH bootstrap SYN is not observed in the AWG TUN packet loop")
if "device.kszInterceptDNS(elem.packet)" not in send_loop:
    raise SystemExit("UDP/53 interception is not wired into the AWG TUN reader")
if "device.kszInterceptTCPDNS(elem.packet)" not in send_loop:
    raise SystemExit("TCP/53 interception is not wired into the AWG TUN reader")

# Route enforcement is checked at the actual packet-loop boundary, not just
# at the policy helper: BLOCK must leave the loop before AllowedIPs peer lookup.
if 'return "BLOCK", "PACKET_DROP_ENFORCED"' not in classifier:
    raise SystemExit("Native route policy does not enforce BLOCK")
if "func TestKSZLiveRouteCandidateNeverBypassesAWGWithoutForwarder" not in classifier_tests:
    raise SystemExit("Native route enforcement regression test is missing")
block_at = send_loop.find('if appliedRoute == "BLOCK" {')
drop_at = send_loop.find("continue // BLOCK is enforced before the packet enters the AWG peer path.", block_at)
peer_at = send_loop.find("peer = device.allowedips.Lookup(dst)")
if min(block_at, drop_at, peer_at) < 0 or not (block_at < drop_at < peer_at):
    raise SystemExit("BLOCK packets must be dropped before AllowedIPs peer selection")
if "DIRECT_FORWARDER_NOT_READY" not in classifier:
    raise SystemExit("DIRECT must remain fail-closed until physical forwarding is implemented")

# DNS interception must happen at the TUN boundary before AllowedIPs peer
# selection. A future patch that moves either hook below the lookup could
# silently restore a physical-underlay fallback for split routes.
observe_at = send_loop.find("device.kszObserveDoHBootstrapPacket(elem.packet)")
udp_at = send_loop.find("device.kszInterceptDNS(elem.packet)")
tcp_at = send_loop.find("device.kszInterceptTCPDNS(elem.packet)")
peer_lookup_at = send_loop.find("peer = device.allowedips.Lookup(dst)")
if min(observe_at, udp_at, tcp_at, peer_lookup_at) < 0 or not (observe_at < udp_at < tcp_at < peer_lookup_at):
    raise SystemExit("DoH route proof and UDP/TCP DNS interception must run before AllowedIPs peer selection")
for marker in (
    "if device.kszInterceptDNS(elem.packet) {",
    "if device.kszInterceptTCPDNS(elem.packet) {",
):
    start = send_loop.find(marker)
    if start < 0 or "continue" not in send_loop[start:send_loop.find("}", start) + 1]:
        raise SystemExit("Intercepted DNS packets must leave the ordinary AllowedIPs path without plaintext fallback")
for item in (
    "ksz_dns_response_cache.go",
    "ksz_dns_response_cache_test.go",
    "kszDNSCache *kszDNSResponseCache",
    "device.kszDNSCache = &kszDNSResponseCache{}",
):
    if item not in patcher:
        raise SystemExit("AWG DNS TTL cache is not copied/initialized by the engine patcher: " + item)
for item in (
    "kszDNSCacheMaxEntries = 512",
    "kszDNSCacheMaxTTL = 24 * time.Hour",
    "kszDNSResponseTTL",
    "rcode != 0 && rcode != 3",
    "negativeTTL",
    "SOA MINIMUM",
    "kszDNSCacheKey",
    "out[0],out[1]=query[0],query[1]",
):
    if item not in dns_cache:
        raise SystemExit("DNS TTL cache contract missing: " + item)
for item in (
    "TestKSZDNSCachePositiveTTLAndTransactionID",
    "TestKSZDNSCacheNegativeRequiresSOAAndUsesMinimumTTL",
    "TestKSZDNSCacheDoesNotCacheTransientOrZeroTTL",
    "TestKSZDNSCacheBoundAndMonotonicExpiry",
):
    if item not in dns_cache_tests:
        raise SystemExit("DNS TTL cache regression test missing: " + item)
if "device.kszDNSCache.Get(dns, time.Now())" not in proxy or "device.kszDoHCachePutIfCurrent(generation, dns, response)" not in proxy:
    raise SystemExit("UDP/TCP DoH query path does not consult/populate the generation-fenced shared DNS TTL cache")
if "func (c *kszDNSResponseCache) Reset()" not in dns_cache:
    raise SystemExit("DNS TTL cache cannot be invalidated safely on underlay handover")
if "device.kszDNSCache.Reset()" not in (root / "scripts/patch-awg-underlay-native.py").read_text(encoding="utf-8"):
    raise SystemExit("Physical underlay generation change does not invalidate DNS cache entries")
native_patcher = (root / "scripts/patch-awg-underlay-native.py").read_text(encoding="utf-8")
if "func (device *Device) kszDoHCachePutIfCurrent(generation uint64, query, response []byte)" not in native_patcher:
    raise SystemExit("DNS cache insertion is not serialized with underlay generation changes")
if "device.kszDoHCachePutIfCurrent(generation, dns, response)" not in native_patcher:
    raise SystemExit("DoH responses do not use generation-serialized cache insertion")
if "device.kszUnderlayMu.Lock()" not in native_patcher or "device.kszDNSCache.Reset()" not in native_patcher:
    raise SystemExit("Underlay handover and DNS cache insertion do not share an invalidation lock")
if "TestKSZDNSCacheResetInvalidatesAllUnderlayScopedAnswers" not in dns_cache_tests:
    raise SystemExit("DNS cache underlay handover invalidation regression test is missing")

if "kszDoHQueue = make(chan []byte, 64)" not in device_source:
    raise SystemExit("Bounded UDP DoH worker queue is not initialized with the AWG Device")

if "device.kszTunWriteMu.Lock()\n\tdevice.tun.device.Close()\n\tdevice.kszTunWriteMu.Unlock()" not in device_source:
    raise SystemExit("AWG TUN shutdown is not serialized with injected DNS replies")
if "device.kszDoHCancel()" not in device_source or "device.kszDoHWorkers.Wait()" not in device_source:
    raise SystemExit("UDP DoH workers are not canceled and joined before AWG TUN shutdown")
if not (device_source.find("device.kszDoHCancel()") < device_source.find("device.kszTCPDNS.Close()") < device_source.find("device.kszDoHWorkers.Wait()") < device_source.find("device.tun.device.Close()")):
    raise SystemExit("AWG shutdown order must cancel DoH, close TCP DNS, join UDP workers, then close TUN")
if "device.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())" not in patcher:
    raise SystemExit("AWG Device does not create a dedicated cancellable DoH lifecycle context")
if "device.kszDoHWorkers.Add(4)" not in patcher or "defer device.kszDoHWorkers.Done()" not in patcher:
    raise SystemExit("All UDP DoH workers must be tracked by the AWG Device wait group")
if "for i := 0; i < 4; i++ { go device.kszDoHWorker() }" in patcher:
    raise SystemExit("Legacy untracked UDP DoH worker startup must not remain in the patcher")
if "for i := 0; i < 4; i++ { go func() { defer device.kszDoHWorkers.Done(); device.kszDoHWorker() }() }" not in patcher:
    raise SystemExit("Each UDP DoH worker must be started inside the tracked wait-group wrapper")
if "case <-device.kszDoHCtx.Done():" not in proxy or "context.WithTimeout(underlayCtx, kszDoHTimeout)" not in proxy or "device.kszDoHUnderlaySnapshot()" not in proxy:
    raise SystemExit("UDP DoH worker requests are not canceled immediately with AWG shutdown")
if device_source.find("device.kszTCPDNS.Close()") < 0 or device_source.find("device.kszTCPDNS.Close()") > device_source.find("device.tun.device.Close()"):
    raise SystemExit("TCP DNS proxy must be closed before the AWG TUN descriptor")
if "generation != device.kszDoHUnderlayGeneration.Load() || device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted()" not in proxy:
    raise SystemExit("UDP DoH reply is not revalidated at the final TUN write boundary")
if "device.kszDoHWorkers.Add(4)" not in device_source or "defer device.kszDoHWorkers.Done()" not in device_source:
    raise SystemExit("Tracked UDP DoH workers are not started with the AWG Device")
if "kszDoHRouteProof kszDoHRouteProof" not in patcher:
    raise SystemExit("DoH route proof state is not attached to the AWG Device")
if "kszDoHProviders *kszDoHProviderManager" not in patcher or "device.kszDoHProviders = newKSZDoHProviderManager()" not in patcher:
    raise SystemExit("Per-tunnel DoH provider manager is not initialized with the AWG Device")
for provider in ("cloudflare-dns.com", "dns.google"):
    if provider not in proxy:
        raise SystemExit("DoH provider missing from AWG runtime: " + provider)
for retired in ("dns.quad9.net", "dns.adguard-dns.com"):
    if retired in proxy or retired in catalog:
        raise SystemExit("Retired DNS provider must not re-enter the minimal release catalog: " + retired)
for item in ("cloudflare", "google", "https://cloudflare-dns.com/dns-query", "https://dns.google/dns-query"):
    if item not in catalog:
        raise SystemExit("Android DNS provider catalog is missing runtime-mirrored entry: " + item)
    if item in ("cloudflare", "google") and item not in proxy:
        raise SystemExit("AWG runtime provider catalog is out of sync: " + item)
for bootstrap in ("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001", "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844"):
    if bootstrap not in proxy or bootstrap not in catalog:
        raise SystemExit("Android/AWG bootstrap catalogs differ or omit endpoint: " + bootstrap)
if "kszDoHAttemptTimeout = 2 * time.Second" not in proxy:
    raise SystemExit("Per-provider DoH attempts are not bounded for failover")
for item in ("selectProvider(time.Now(), excluded)", "manager.reportFailure(provider.id, time.Now())", "manager.reportSuccess(provider.id, time.Since(started))"):
    if item not in proxy:
        raise SystemExit("AWG DoH health selection/failover contract missing: " + item)

# The active endpoint probes must be part of the AWG Device lifecycle, not
# merely dead helper code. They use the same route-proven TLS DoH transport.
for item in (
    "device.kszDoHWorkers.Add(1)",
    "go func() { defer device.kszDoHWorkers.Done(); device.kszDoHProbeWorker() }()",
):
    if item not in patcher:
        raise SystemExit("Periodic DoH provider probe is not lifecycle-wired: " + item)
for item in (
    "func (device *Device) kszDoHProbeWorker()",
    "kszDoHProbeInitialDelay",
    "kszDoHProbeInterval",
    "kszDoHQueryProvider(device, ctx, kszBuildDoHHealthProbe(), provider)",
    "generation != device.kszDoHUnderlayGeneration.Load() || !device.isUp()",
    "reportProbeSuccess(provider.id, started, time.Now(), latency)",
    "reportProbeFailure(provider.id, started, time.Now())",
    "probe_success_ignored",
    "probe_failure_ignored",
):
    if item not in proxy:
        raise SystemExit("Periodic DoH provider probe contract missing: " + item)
for item in (
    "TLSClientConfig: &tls.Config{MinVersion: tls.VersionTLS12, ServerName: provider.host}",
    "CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }",
    "resp.StatusCode != http.StatusOK",
    'resp.Header.Get("Content-Type") != "application/dns-message"',
    "kszValidateDNSResponse(dns, body)",
):
    if item not in proxy:
        raise SystemExit("DoH TLS/response validation or redirect fail-closed contract missing: " + item)
for test in (
    "TestKSZDoHHealthProbeIsValidDNSQuestion",
    "TestKSZDoHProbeSuccessDoesNotStealActiveProvider",
    "TestKSZDoHStaleProbeFailureCannotOverrideLiveSuccess",
    "TestKSZDoHProbeFailureQuarantinesWithoutNewerLiveSuccess",
    "TestKSZDoHStaleProbeSuccessCannotOverrideLiveFailure",
    "TestKSZDoHProbeSuccessClearsOlderFailure",
):
    if test not in proxy_tests:
        raise SystemExit("DoH active-probe regression test is missing: " + test)
if "kszDoHQuery(device, ctx, query)" not in tcp_proxy:
    raise SystemExit("TCP DNS DoH queries do not carry the AWG route proof context")
for test in (
    "TestKSZDoHRouteProofRequiresMatchingTUNObservedSYN",
    "TestKSZDoHRouteProofRejectsWrongFlowAndExpires",
    "TestKSZDoHRouteProofIsBounded",
    "TestKSZDoHProviderCatalogAndFailover",
    "TestKSZDoHProviderBackoffAndExclusion",
    "TestKSZDoHRouteProofSupportsIPv6Bootstrap",
):
    if test not in proxy_tests:
        raise SystemExit("Missing DoH route proof regression test: " + test)
if 'scripts/test_awg_doh_route_safety.py "$ENGINE_DIR"' not in prepare:
    raise SystemExit("DoH route safety test is not part of engine preparation")

print("KSZ DoH per-app VPN routing and socket lifecycle safety: OK")
