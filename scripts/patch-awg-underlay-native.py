#!/usr/bin/env python3
"""Wire Android AWG underlay changes through JNI into native DoH cancellation."""
from pathlib import Path
import sys

if len(sys.argv) != 4:
    raise SystemExit("usage: patch-awg-underlay-native.py <GoBackend.java> <GoBackend JNI facade.java> <awg tunnel root>")

backend_path, facade_path, tunnel_root = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
backend = backend_path.read_text(encoding="utf-8")
facade = facade_path.read_text(encoding="utf-8")

def once(source, old, new, label):
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"Expected exactly one {label} anchor, found {count}")
    return source.replace(old, new, 1)

backend = once(backend,
"""    @Nullable private Tunnel currentTunnel;
""",
"""    @Nullable private volatile Tunnel currentTunnel;
    private volatile int currentTunnelHandle = -1;
""", "volatile tunnel and handle fields")
backend = once(backend,
"""        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;

""",
"""        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;
        @Nullable private String lastUnderlaySnapshot;

""", "snapshot deduplication field")
backend = once(backend,
"""            backend.dispatchUnderlayChanged(event, backend.currentTunnel != null, validated, wifi, cellular, ipv4, ipv6);
""",
"""            final boolean tunnelUp = backend.currentTunnel != null;
            final String snapshot = networkIds.toString() + ":" + validated + ":" + wifi + ":" + cellular + ":" + ipv4 + ":" + ipv6 + ":" + tunnelUp;
            if (!event.equals("TUN_UP") && !event.equals("TUN_DOWN") && snapshot.equals(lastUnderlaySnapshot)) return;
            lastUnderlaySnapshot = snapshot;
            backend.dispatchUnderlayChanged(event, tunnelUp, validated, wifi, cellular, ipv4, ipv6);
            if (tunnelUp && backend.currentTunnelHandle >= 0) awgNotifyUnderlayChanged(backend.currentTunnelHandle);
""", "native underlay notification")
backend = once(backend,
"""            int validated = 0, ipv4 = 0, ipv6 = 0;
            boolean wifi = false, cellular = false;
            for (final Network network : manager.getAllNetworks()) {
""",
"""            int validated = 0, ipv4 = 0, ipv6 = 0;
            boolean wifi = false, cellular = false;
            final java.util.TreeSet<Integer> networkIds = new java.util.TreeSet<>();
            for (final Network network : manager.getAllNetworks()) {
""", "network identity snapshot")
backend = once(backend,
"""                validated++;
                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
""",
"""                validated++;
                networkIds.add(network.hashCode());
                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
""", "network identity collection")
facade = once(facade,
"""    public static native void awgTurnOff(int handle);
""",
"""    public static native void awgTurnOff(int handle);

    public static native void awgNotifyUnderlayChanged(int handle);
""", "Java native declaration")
backend_path.write_text(backend, encoding="utf-8")
facade_path.write_text(facade, encoding="utf-8")

api_path = tunnel_root / "tools/libwg-go/api-android.go"
jni_path = tunnel_root / "tools/libwg-go/jni.c"
api = api_path.read_text(encoding="utf-8")
jni = jni_path.read_text(encoding="utf-8")
if '"sync"' not in api:
    api = api.replace('"strings"\n', '"strings"\n\t"sync"\n', 1)
api = once(api,
"""var tunnelHandles map[int32]TunnelHandle
""",
"""var tunnelHandles map[int32]TunnelHandle
var tunnelHandlesMu sync.RWMutex
""", "native handle mutex")
api = once(api,
"""\ttunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}
""",
"""\ttunnelHandlesMu.Lock()
\ttunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}
\ttunnelHandlesMu.Unlock()
""", "native handle insertion")
api = once(api,
"""\thandle, ok := tunnelHandles[tunnelHandle]
\tif !ok {
\t\treturn
\t}
\tdelete(tunnelHandles, tunnelHandle)
""",
"""\ttunnelHandlesMu.Lock()
\thandle, ok := tunnelHandles[tunnelHandle]
\tif ok { delete(tunnelHandles, tunnelHandle) }
\ttunnelHandlesMu.Unlock()
\tif !ok { return }
""", "native handle removal")
lookup = """\thandle, ok := tunnelHandles[tunnelHandle]
\tif !ok {
\t\treturn"""
replacement = """\ttunnelHandlesMu.RLock()
\tdefer tunnelHandlesMu.RUnlock()
\thandle, ok := tunnelHandles[tunnelHandle]
\tif !ok {
\t\treturn"""
if api.count(lookup) != 3:
    raise SystemExit(f"Expected three remaining native handle lookups, found {api.count(lookup)}")
api = api.replace(lookup, replacement)
api = once(api,
"""//export awgGetSocketV4
""",
"""//export awgNotifyUnderlayChanged
func awgNotifyUnderlayChanged(tunnelHandle int32) {
\ttunnelHandlesMu.RLock()
\tdefer tunnelHandlesMu.RUnlock()
\thandle, ok := tunnelHandles[tunnelHandle]
\tif !ok { return }
\thandle.device.NotifyUnderlayChanged()
}

//export awgGetSocketV4
""", "native underlay export")
jni = once(jni,
"""extern void awgTurnOff(int handle);
""",
"""extern void awgTurnOff(int handle);
extern void awgNotifyUnderlayChanged(int handle);
""", "JNI native declaration")
jni = once(jni,
"""JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""",
"""JNIEXPORT void JNICALL Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged(JNIEnv *env, jclass c, jint handle)
{
    awgNotifyUnderlayChanged(handle);
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""", "JNI underlay callback")
api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")

device_path = tunnel_root / "tools/libwg-go/amneziawg-go/device/device.go"
ds = device_path.read_text(encoding="utf-8")
field_anchor = """\tkszDoHWorkers sync.WaitGroup
"""
ds = once(ds, field_anchor, field_anchor + """\tkszUnderlayMu sync.Mutex
\tkszUnderlayCtx context.Context
\tkszUnderlayCancel context.CancelFunc
\tkszUnderlayGeneration atomic.Uint64
""", "underlay context fields")
init_anchor = """\tdevice.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())
"""
ds = once(ds, init_anchor, init_anchor + """\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
""", "underlay context initialization")
ds = once(ds, """\tdevice.kszDoHCancel()
""", """\tdevice.kszDoHStopUnderlay()
\tdevice.kszDoHCancel()
""", "underlay context shutdown")
device_path.write_text(ds, encoding="utf-8")

proxy_path = device_path.parent / "ksz_doh_proxy.go"
proxy = proxy_path.read_text(encoding="utf-8")
proxy = once(proxy,
"""func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {
""",
"""func (p *kszDoHRouteProof) reset() {
\tp.mu.Lock()
\tp.observed = make(map[kszDoHRouteProofKey]time.Time)
\tp.mu.Unlock()
}

func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {
""", "route proof reset method")
proxy = once(proxy,
"""func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {
""",
"""func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {
\tunderlayCtx, generation := device.kszDoHUnderlaySnapshot()
\tif underlayCtx == nil || underlayCtx.Err() != nil { return nil, errKSZDoHRouteUnavailable }
\tqueryCtx, cancel := context.WithCancel(ctx)
\tstopUnderlay := context.AfterFunc(underlayCtx, cancel)
\tdefer cancel()
\tdefer stopUnderlay()
\tif generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }
\tctx = queryCtx
""", "generation-bound DoH query")
proxy = once(proxy,
"""\t\treturn response, nil
""",
"""\t\tif generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }
\t\treturn response, nil
""", "post-query generation check")
proxy = once(proxy,
"""\t\t\tctx, cancel := context.WithTimeout(device.kszDoHCtx, kszDoHTimeout)
\t\t\tresponse, err := kszDoHQueryWithRouteCheck(ctx,
\t\t\t\tfunc() bool { return device.isUp() && device.kszDoHBootstrapRouted() },
""",
"""\t\t\tunderlayCtx, generation := device.kszDoHUnderlaySnapshot()
\t\t\tif underlayCtx == nil || underlayCtx.Err() != nil { continue }
\t\t\tctx, cancel := context.WithTimeout(underlayCtx, kszDoHTimeout)
\t\t\tresponse, err := kszDoHQueryWithRouteCheck(ctx,
\t\t\t\tfunc() bool { return generation == device.kszDoHUnderlayGeneration.Load() && device.isUp() && device.kszDoHBootstrapRouted() },
""", "UDP worker generation gate")
proxy = once(proxy,
"""if device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {
""",
"""if generation != device.kszDoHUnderlayGeneration.Load() || device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {
""", "final TUN write generation gate")
proxy += """
// NotifyUnderlayChanged invalidates every socket proof and cancels resolver
// work associated with the previous physical network, without cycling AWG.
func (device *Device) NotifyUnderlayChanged() {
\tdevice.kszUnderlayMu.Lock()
\tdefer device.kszUnderlayMu.Unlock()
\tdevice.kszDoHUnderlayGeneration.Add(1)
\tdevice.kszDoHRouteProof.reset()
\tif device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }
\tif device.isClosed() || device.kszDoHCtx == nil || device.kszDoHCtx.Err() != nil {
\t\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil
\t\treturn
\t}
\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
}

func (device *Device) kszDoHUnderlaySnapshot() (context.Context, uint64) {
\tdevice.kszUnderlayMu.Lock()
\tdefer device.kszUnderlayMu.Unlock()
\treturn device.kszUnderlayCtx, device.kszDoHUnderlayGeneration.Load()
}

func (device *Device) kszDoHStopUnderlay() {
\tdevice.kszUnderlayMu.Lock()
\tdefer device.kszUnderlayMu.Unlock()
\tdevice.kszDoHUnderlayGeneration.Add(1)
\tif device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }
\tdevice.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil
}
"""
proxy_path.write_text(proxy, encoding="utf-8")
print("Patched AWG JNI underlay invalidation, route-proof reset, and generation-scoped DoH cancellation.")
