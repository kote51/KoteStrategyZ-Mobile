#!/usr/bin/env python3
"""Wire Android AWG underlay changes through JNI into native DoH cancellation."""
from pathlib import Path
import sys

if len(sys.argv) != 4:
    raise SystemExit("usage: patch-awg-underlay-native.py <GoBackend.java> <GoBackend JNI facade.java> <awg tunnel root>")

backend_path = Path(sys.argv[1])
facade_path = Path(sys.argv[2])
tunnel_root = Path(sys.argv[3])
backend = backend_path.read_text(encoding="utf-8")
facade = facade_path.read_text(encoding="utf-8")

def once(source: str, old: str, new: str, label: str) -> str:
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"Expected exactly one {label} anchor, found {count}")
    return source.replace(old, new, 1)

# Java backend calls the native function only after a validated physical
# underlay snapshot changes. TUN_DOWN is handled by normal native shutdown.
backend = once(
    backend,
    "    @Nullable private Tunnel currentTunnel;\\n",
    "    @Nullable private volatile Tunnel currentTunnel;\\n"
    "    private volatile int currentTunnelHandle = -1;\\n",
    "volatile tunnel and handle fields",
)
backend = once(
    backend,
    "        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;\\n\\n",
    "        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;\\n"
    "        @Nullable private String lastUnderlaySnapshot;\\n\\n",
    "snapshot deduplication field",
)
old_dispatch = (
    "            backend.dispatchUnderlayChanged(event, backend.currentTunnel != null, validated, wifi, cellular, ipv4, ipv6);\\n"
)
new_dispatch = (
    "            final boolean tunnelUp = backend.currentTunnel != null;\\n"
    "            final String snapshot = networkIds.toString() + \\":\\" + validated + \\":\\" + wifi + \\":\\" + cellular + \\":\\" + ipv4 + \\":\\" + ipv6 + \\":\\" + tunnelUp;\\n"
    "            if (!event.equals(\\"TUN_UP\\") && !event.equals(\\"TUN_DOWN\\") && snapshot.equals(lastUnderlaySnapshot)) return;\\n"
    "            lastUnderlaySnapshot = snapshot;\\n"
    "            backend.dispatchUnderlayChanged(event, tunnelUp, validated, wifi, cellular, ipv4, ipv6);\\n"
    "            if (tunnelUp && backend.currentTunnelHandle >= 0) awgNotifyUnderlayChanged(backend.currentTunnelHandle);\\n"
)
backend = once(backend, old_dispatch, new_dispatch, "native underlay notification")
old_loop = (
    "            int validated = 0, ipv4 = 0, ipv6 = 0;\\n"
    "            boolean wifi = false, cellular = false;\\n"
    "            for (final Network network : manager.getAllNetworks()) {\\n"
)
new_loop = (
    "            int validated = 0, ipv4 = 0, ipv6 = 0;\\n"
    "            boolean wifi = false, cellular = false;\\n"
    "            final java.util.TreeSet<Integer> networkIds = new java.util.TreeSet<>();\\n"
    "            for (final Network network : manager.getAllNetworks()) {\\n"
)
backend = once(backend, old_loop, new_loop, "network identity snapshot")
backend = once(
    backend,
    "                validated++;\\n"
    "                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);\\n",
    "                validated++;\\n"
    "                networkIds.add(network.hashCode());\\n"
    "                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);\\n",
    "network identity collection",
)
facade = once(
    facade,
    "    public static native void awgTurnOff(int handle);\\n",
    "    public static native void awgTurnOff(int handle);\\n\\n"
    "    public static native void awgNotifyUnderlayChanged(int handle);\\n",
    "Java native declaration",
)
backend_path.write_text(backend, encoding="utf-8")
facade_path.write_text(facade, encoding="utf-8")

# Patch the cgo Android API and JNI bridge copied into the Android tunnel module.
api_path = tunnel_root / "tools/libwg-go/api-android.go"
jni_path = tunnel_root / "tools/libwg-go/jni.c"
api = api_path.read_text(encoding="utf-8")
jni = jni_path.read_text(encoding="utf-8")

if '"sync"' not in api:
    api = api.replace('"strings"\\n', '"strings"\\n\\t"sync"\\n', 1)
api = once(api, "var tunnelHandles map[int32]TunnelHandle\\n", "var tunnelHandles map[int32]TunnelHandle\\nvar tunnelHandlesMu sync.RWMutex\\n", "native handle mutex")
api = once(
    api,
    "\\ttunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}\\n",
    "\\ttunnelHandlesMu.Lock()\\n\\ttunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}\\n\\ttunnelHandlesMu.Unlock()\\n",
    "native handle insertion",
)
api = once(
    api,
    "\\thandle, ok := tunnelHandles[tunnelHandle]\\n\\tif !ok {\\n\\t\\treturn\\n\\t}\\n\\tdelete(tunnelHandles, tunnelHandle)\\n",
    "\\ttunnelHandlesMu.Lock()\\n\\thandle, ok := tunnelHandles[tunnelHandle]\\n\\tif ok { delete(tunnelHandles, tunnelHandle) }\\n\\ttunnelHandlesMu.Unlock()\\n\\tif !ok { return }\\n",
    "native handle removal",
)
# Guard all remaining native map lookups. Each getter has the same two-line
# lookup sequence; replace them sequentially and leave awgTurnOff untouched.
lookup = "\\thandle, ok := tunnelHandles[tunnelHandle]\\n\\tif !ok {\\n\\t\\treturn"
replacement = "\\ttunnelHandlesMu.RLock()\\n\\tdefer tunnelHandlesMu.RUnlock()\\n\\thandle, ok := tunnelHandles[tunnelHandle]\\n\\tif !ok {\\n\\t\\treturn"
count = api.count(lookup)
if count != 4:
    raise SystemExit(f"Expected four remaining native handle lookups, found {count}")
api = api.replace(lookup, replacement)

notify_anchor = "//export awgGetSocketV4\\n"
notify_func = (
    "//export awgNotifyUnderlayChanged\\n"
    "func awgNotifyUnderlayChanged(tunnelHandle int32) {\\n"
    "\\ttunnelHandlesMu.RLock()\\n"
    "\\tdefer tunnelHandlesMu.RUnlock()\\n"
    "\\thandle, ok := tunnelHandles[tunnelHandle]\\n"
    "\\tif !ok { return }\\n"
    "\\thandle.device.NotifyUnderlayChanged()\\n"
    "}\\n\\n"
)
api = once(api, notify_anchor, notify_func + notify_anchor, "native underlay export")
jni = once(
    jni,
    "extern void awgTurnOff(int handle);\\n",
    "extern void awgTurnOff(int handle);\\nextern void awgNotifyUnderlayChanged(int handle);\\n",
    "JNI native declaration",
)
jni = once(
    jni,
    "JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)\\n",
    "JNIEXPORT void JNICALL Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged(JNIEnv *env, jclass c, jint handle)\\n"
    "{\\n\\tawgNotifyUnderlayChanged(handle);\\n}\\n\\n"
    "JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)\\n",
    "JNI underlay callback",
)
api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")

# Add a generation-scoped context to the patched Device. Every physical
# underlay change invalidates one-shot socket proofs and cancels in-flight
# UDP and TCP DoH requests without restarting the TUN.
device_path = tunnel_root / "tools/libwg-go/amneziawg-go/device/device.go"
ds = device_path.read_text(encoding="utf-8")
field_anchor = "\\tkszDoHWorkers sync.WaitGroup\\n"
field_add = field_anchor + (
    "\\tkszUnderlayMu sync.Mutex\\n"
    "\\tkszUnderlayCtx context.Context\\n"
    "\\tkszUnderlayCancel context.CancelFunc\\n"
    "\\tkszUnderlayGeneration atomic.Uint64\\n"
)
ds = once(ds, field_anchor, field_add, "underlay context fields")
init_anchor = "\\tdevice.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())\\n"
ds = once(
    ds,
    init_anchor,
    init_anchor + "\\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)\\n",
    "underlay context initialization",
)
close_anchor = "\\tdevice.kszDoHCancel()\\n"
ds = once(ds, close_anchor, "\\tdevice.kszDoHStop()\\n" + close_anchor, "underlay context shutdown")
device_path.write_text(ds, encoding="utf-8")

proxy_path = device_path.parent / "ksz_doh_proxy.go"
proxy = proxy_path.read_text(encoding="utf-8")
proof_anchor = "func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {\\n"
reset_func = (
    "func (p *kszDoHRouteProof) reset() {\\n"
    "\\tp.mu.Lock()\\n"
    "\\tp.observed = make(map[kszDoHRouteProofKey]time.Time)\\n"
    "\\tp.mu.Unlock()\\n"
    "}\\n\\n"
)
proxy = once(proxy, proof_anchor, reset_func + proof_anchor, "route proof reset method")

query_anchor = "func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {\\n"
query_replacement = (
    "func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {\\n"
    "\\tunderlayCtx, generation := device.kszDoHUnderlaySnapshot()\\n"
    "\\tif underlayCtx == nil || underlayCtx.Err() != nil { return nil, errKSZDoHRouteUnavailable }\\n"
    "\\tqueryCtx, cancel := context.WithCancel(ctx)\\n"
    "\\tstopUnderlay := context.AfterFunc(underlayCtx, cancel)\\n"
    "\\tdefer cancel()\\n"
    "\\tdefer stopUnderlay()\\n"
    "\\tif generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }\\n"
    "\\tctx = queryCtx\\n"
)
proxy = once(proxy, query_anchor, query_replacement, "generation-bound DoH query")
query_end = (
    "\\treturn nil, errors.New(\\"all KSZ DoH providers failed\\")\\n"
    "}\\n"
)
query_end_new = (
    "\\treturn nil, errors.New(\\"all KSZ DoH providers failed\\")\\n"
    "}\\n"
)
# Validate successful provider returns inside the provider loop, where every
# return path is explicit.
provider_success = "\\t\\treturn response, nil\\n"
proxy = once(
    proxy,
    provider_success,
    "\\t\\tif generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }\\n"
    + provider_success,
    "post-query generation check",
)

worker_old = (
    "\\t\\t\\tctx, cancel := context.WithTimeout(device.kszDoHCtx, kszDoHTimeout)\\n"
    "\\t\\t\\tresponse, err := kszDoHQueryWithRouteCheck(ctx,\\n"
    "\\t\\t\\t\\tfunc() bool { return device.isUp() && device.kszDoHBootstrapRouted() },\\n"
)
worker_new = (
    "\\t\\t\\tunderlayCtx, generation := device.kszDoHUnderlaySnapshot()\\n"
    "\\t\\t\\tif underlayCtx == nil || underlayCtx.Err() != nil { continue }\\n"
    "\\t\\t\\tctx, cancel := context.WithTimeout(underlayCtx, kszDoHTimeout)\\n"
    "\\t\\t\\tresponse, err := kszDoHQueryWithRouteCheck(ctx,\\n"
    "\\t\\t\\t\\tfunc() bool { return generation == device.kszDoHUnderlayGeneration.Load() && device.isUp() && device.kszDoHBootstrapRouted() },\\n"
)
proxy = once(proxy, worker_old, worker_new, "UDP worker generation gate")
proxy = once(
    proxy,
    "if device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {",
    "if generation != device.kszDoHUnderlayGeneration.Load() || device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {",
    "final TUN write generation gate",
)
# Keep TCP/53 in the same generation domain: kszDoHQuery above wraps every
# call, including those originating in the gVisor TCP DNS proxy.
proxy += (
    "\\n// NotifyUnderlayChanged invalidates every socket proof and cancels resolver\\n"
    "// work associated with the previous physical network, without cycling AWG.\\n"
    "func (device *Device) NotifyUnderlayChanged() {\\n"
    "\\tdevice.kszUnderlayMu.Lock()\\n"
    "\\tdefer device.kszUnderlayMu.Unlock()\\n"
    "\\tdevice.kszDoHUnderlayGeneration.Add(1)\\n"
    "\\tdevice.kszDoHRouteProof.reset()\\n"
    "\\tif device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }\\n"
    "\\tif device.isClosed() || device.kszDoHCtx == nil || device.kszDoHCtx.Err() != nil {\\n"
    "\\t\\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil\\n"
    "\\t\\treturn\\n"
    "\\t}\\n"
    "\\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)\\n"
    "}\\n\\n"
    "func (device *Device) kszDoHUnderlaySnapshot() (context.Context, uint64) {\\n"
    "\\tdevice.kszUnderlayMu.Lock()\\n"
    "\\tdefer device.kszUnderlayMu.Unlock()\\n"
    "\\treturn device.kszUnderlayCtx, device.kszDoHUnderlayGeneration.Load()\\n"
    "}\\n\\n"
    "func (device *Device) kszDoHStopUnderlay() {\\n"
    "\\tdevice.kszUnderlayMu.Lock()\\n"
    "\\tdefer device.kszUnderlayMu.Unlock()\\n"
    "\\tdevice.kszDoHUnderlayGeneration.Add(1)\\n"
    "\\tif device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }\\n"
    "\\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil\\n"
    "}\\n"
)
proxy_path.write_text(proxy, encoding="utf-8")

print("Patched AWG JNI underlay invalidation, route-proof reset, and generation-scoped DoH cancellation.")
