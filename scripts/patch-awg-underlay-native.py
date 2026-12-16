#!/usr/bin/env python3
"""Wire Android AWG underlay changes through JNI into DoH invalidation and UDP bind refresh."""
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
"""    @Nullable private volatile Tunnel currentTunnel;
    private int currentTunnelHandle = -1;
""",
"""    @Nullable private volatile Tunnel currentTunnel;
    private volatile int currentTunnelHandle = -1;
""", "volatile tunnel and handle fields")
backend = once(backend,
"""        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;
        @Nullable private ConnectivityManager.NetworkCallback physicalUnderlayCallback;
        @Nullable private Network defaultUnderlayNetwork;

""",
"""        @Nullable private ConnectivityManager.NetworkCallback underlayCallback;
        @Nullable private ConnectivityManager.NetworkCallback physicalUnderlayCallback;
        @Nullable private Network defaultUnderlayNetwork;
        @Nullable private String lastUnderlaySnapshot;

""", "snapshot deduplication field")
backend = once(backend,
"""            backend.dispatchUnderlayChanged(event, backend.currentTunnel != null, validated, wifi, cellular, ipv4, ipv6);
""",
"""            final boolean tunnelUp = backend.currentTunnel != null;
            final Network defaultNetwork = defaultUnderlayNetwork;
            final NetworkCapabilities defaultCapabilities = defaultNetwork == null ? null : manager.getNetworkCapabilities(defaultNetwork);
            final LinkProperties defaultLinks = defaultNetwork == null ? null : manager.getLinkProperties(defaultNetwork);
            final android.net.NetworkInfo activeInfo = manager.getActiveNetworkInfo();
            final int activeType = activeInfo != null && activeInfo.isConnected() ? activeInfo.getType() : -1;
            final String snapshot = activeType + ":" + (defaultNetwork == null ? "none" : Integer.toString(defaultNetwork.hashCode())) + ":" + (defaultCapabilities == null ? 0 : defaultCapabilities.hashCode()) + ":" + (defaultLinks == null ? 0 : defaultLinks.hashCode()) + ":" + networkIds.toString() + ":" + validated + ":" + wifi + ":" + cellular + ":" + ipv4 + ":" + ipv6 + ":" + tunnelUp;
            if (!event.equals("TUN_UP") && !event.equals("TUN_DOWN") && snapshot.equals(lastUnderlaySnapshot)) return;
            lastUnderlaySnapshot = snapshot;
            backend.dispatchUnderlayChanged(event, tunnelUp, validated, wifi, cellular, ipv4, ipv6);
            if (tunnelUp && backend.currentTunnelHandle >= 0 && !event.equals("TUN_UP") && !event.equals("TUN_DOWN")) {
                if (validated == 0) {
                    backend.dispatchUnderlayChanged("AWG_BIND_REFRESH_DEFERRED", tunnelUp, validated, wifi, cellular, ipv4, ipv6);
                } else {
                    final int refreshResult = awgNotifyUnderlayChanged(backend.currentTunnelHandle);
                    backend.dispatchUnderlayChanged(refreshResult == 0 ? "AWG_BIND_REFRESHED" : "AWG_BIND_REFRESH_FAILED",
                            tunnelUp, validated, wifi, cellular, ipv4, ipv6);
                }
            }
""", "native underlay notification")
backend = once(backend,
"""            int validated = 0, ipv4 = 0, ipv6 = 0;
            boolean wifi = false, cellular = false;
            for (final Network network : manager.getAllNetworks()) {
""",
"""            int validated = 0, ipv4 = 0, ipv6 = 0;
            boolean wifi = false, cellular = false;
            final java.util.TreeSet<String> networkIds = new java.util.TreeSet<>();
            for (final Network network : manager.getAllNetworks()) {
""", "network identity snapshot")
backend = once(backend,
"""                validated++;
                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
""",
"""                validated++;
                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
""", "validated network snapshot")
backend = once(backend,
"""                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                cellular |= caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                final LinkProperties links = manager.getLinkProperties(network);
""",
"""                wifi |= caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                cellular |= caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                final LinkProperties links = manager.getLinkProperties(network);
                networkIds.add(network.hashCode() + ":" + caps.hashCode() + ":" + (links == null ? 0 : links.hashCode()));
""", "link-properties snapshot fingerprint")
facade = once(facade,
"""    public static native void awgTurnOff(int handle);
""",
"""    public static native void awgTurnOff(int handle);

    public static native int awgNotifyUnderlayChanged(int handle);
""", "Java native declaration")
backend_path.write_text(backend, encoding="utf-8")
facade_path.write_text(facade, encoding="utf-8")

api_path = tunnel_root / "tools/libwg-go/api-android.go"
jni_path = tunnel_root / "tools/libwg-go/jni.c"
api = api_path.read_text(encoding="utf-8")
jni = jni_path.read_text(encoding="utf-8")
if '"sync"' not in api:
    api = api.replace('"strings"\n', '"strings"\n	"sync"\n', 1)
api = once(api,
"""var tunnelHandles map[int32]TunnelHandle
""",
"""var tunnelHandles map[int32]TunnelHandle
var tunnelHandlesMu sync.RWMutex
""", "native handle mutex")
api = once(api,
"""	var i int32
	for i = 0; i < math.MaxInt32; i++ {
		if _, exists := tunnelHandles[i]; !exists {
			break
		}
	}
	if i == math.MaxInt32 {
		logger.Errorf("Unable to find empty handle")
		uapiFile.Close()
		device.Close()
		return -1
	}
	tunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}
""",
"""	tunnelHandlesMu.Lock()
	var i int32
	for i = 0; i < math.MaxInt32; i++ {
		if _, exists := tunnelHandles[i]; !exists {
			break
		}
	}
	if i == math.MaxInt32 {
		tunnelHandlesMu.Unlock()
		logger.Errorf("Unable to find empty handle")
		uapiFile.Close()
		device.Close()
		return -1
	}
	tunnelHandles[i] = TunnelHandle{device: device, uapi: uapi}
	tunnelHandlesMu.Unlock()
""", "serialized native handle allocation")
api = once(api,
"""	handle, ok := tunnelHandles[tunnelHandle]
	if !ok {
		return
	}
	delete(tunnelHandles, tunnelHandle)
""",
"""	tunnelHandlesMu.Lock()
	handle, ok := tunnelHandles[tunnelHandle]
	if ok { delete(tunnelHandles, tunnelHandle) }
	tunnelHandlesMu.Unlock()
	if !ok { return }
""", "native handle removal")
lookup = """	handle, ok := tunnelHandles[tunnelHandle]
	if !ok {
		return"""
replacement = """	tunnelHandlesMu.RLock()
	defer tunnelHandlesMu.RUnlock()
	handle, ok := tunnelHandles[tunnelHandle]
	if !ok {
		return"""
if api.count(lookup) != 3:
    raise SystemExit(f"Expected three remaining native handle lookups, found {api.count(lookup)}")
api = api.replace(lookup, replacement)
api = once(api,
"""//export awgGetSocketV4
""",
"""//export awgNotifyUnderlayChanged
func awgNotifyUnderlayChanged(tunnelHandle int32) int32 {
	tunnelHandlesMu.RLock()
	defer tunnelHandlesMu.RUnlock()
	handle, ok := tunnelHandles[tunnelHandle]
	if !ok { return -2 }
	if err := handle.device.NotifyUnderlayChanged(); err != nil { return -1 }
	return 0
}

//export awgGetSocketV4
""", "native underlay export")
jni = once(jni,
"""extern void awgTurnOff(int handle);
""",
"""extern void awgTurnOff(int handle);
extern int awgNotifyUnderlayChanged(int handle);
""", "JNI native declaration")
jni = once(jni,
"""JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""",
"""JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged(JNIEnv *env, jclass c, jint handle)
{
    return awgNotifyUnderlayChanged(handle);
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""", "JNI underlay callback")
api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")

device_path = tunnel_root / "tools/libwg-go/amneziawg-go/device/device.go"
ds = device_path.read_text(encoding="utf-8")
field_anchor = """	kszDoHWorkers sync.WaitGroup
"""
ds = once(ds, field_anchor, field_anchor + """	kszUnderlayMu sync.Mutex
	kszUnderlayBindMu sync.Mutex
	kszUnderlayCtx context.Context
	kszUnderlayCancel context.CancelFunc
	kszDoHUnderlayGeneration atomic.Uint64
""", "underlay context fields")
init_anchor = """	device.kszDoHCtx, device.kszDoHCancel = context.WithCancel(context.Background())
"""
ds = once(ds, init_anchor, init_anchor + """	device.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
""", "underlay context initialization")
ds = once(ds, """	device.kszDoHCancel()
""", """	device.kszDoHStopUnderlay()
	device.kszDoHCancel()
""", "underlay context shutdown")
device_path.write_text(ds, encoding="utf-8")

proxy_path = device_path.parent / "ksz_doh_proxy.go"
proxy = proxy_path.read_text(encoding="utf-8")
proxy = once(proxy,
"""func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {
""",
"""func (p *kszDoHRouteProof) reset() {
	p.mu.Lock()
	p.observed = make(map[kszDoHRouteProofKey]time.Time)
	p.mu.Unlock()
}

func (p *kszDoHRouteProof) confirm(local, remote net.Addr, now time.Time) bool {
""", "route proof reset method")
proxy = once(proxy,
"""func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {
""",
"""func kszDoHQuery(device *Device, ctx context.Context, dns []byte) ([]byte, error) {
	underlayCtx, generation := device.kszDoHUnderlaySnapshot()
	if underlayCtx == nil || underlayCtx.Err() != nil { return nil, errKSZDoHRouteUnavailable }
	queryCtx, cancel := context.WithCancel(ctx)
	stopUnderlay := context.AfterFunc(underlayCtx, cancel)
	defer cancel()
	defer stopUnderlay()
	if generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }
	ctx = queryCtx
""", "generation-bound DoH query")
proxy = once(proxy,
"""			return response, nil
""",
"""			if generation != device.kszDoHUnderlayGeneration.Load() { return nil, errKSZDoHRouteUnavailable }
			return response, nil
""", "post-query generation check")
proxy = once(proxy,
"""			ctx, cancel := context.WithTimeout(device.kszDoHCtx, kszDoHTimeout)
			response, err := kszDoHQueryWithRouteCheck(ctx,
				func() bool { return device.isUp() && device.kszDoHBootstrapRouted() },
""",
"""			underlayCtx, generation := device.kszDoHUnderlaySnapshot()
			if underlayCtx == nil || underlayCtx.Err() != nil { continue }
			ctx, cancel := context.WithTimeout(underlayCtx, kszDoHTimeout)
			response, err := kszDoHQueryWithRouteCheck(ctx,
				func() bool { return generation == device.kszDoHUnderlayGeneration.Load() && device.isUp() && device.kszDoHBootstrapRouted() },
""", "UDP worker generation gate")
proxy = once(proxy,
"""if device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {
""",
"""if generation != device.kszDoHUnderlayGeneration.Load() || device.isClosed() || !device.isUp() || !device.kszDoHBootstrapRouted() {
""", "final TUN write generation gate")
proxy += """
// NotifyUnderlayChanged invalidates every socket proof and cancels resolver
// work associated with the previous physical network, without cycling AWG.
func (device *Device) NotifyUnderlayChanged() error {
	device.kszTunWriteMu.Lock()
	device.kszUnderlayMu.Lock()
	device.kszDoHUnderlayGeneration.Add(1)
	device.kszDoHRouteProof.reset()
	if device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }
	if device.isClosed() || device.kszDoHCtx == nil || device.kszDoHCtx.Err() != nil {
		device.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil
		device.kszUnderlayMu.Unlock()
		device.kszTunWriteMu.Unlock()
		return nil
	}
	device.kszUnderlayCtx, device.kszUnderlayCancel = context.WithCancel(device.kszDoHCtx)
	underlayCtx := device.kszUnderlayCtx
	generation := device.kszDoHUnderlayGeneration.Load()
	device.kszUnderlayMu.Unlock()
	device.kszTunWriteMu.Unlock()

	if !device.isUp() { return nil }
	device.kszUnderlayBindMu.Lock()
	if underlayCtx == nil || underlayCtx.Err() != nil || generation != device.kszDoHUnderlayGeneration.Load() {
		device.kszUnderlayBindMu.Unlock()
		return nil
	}
	err := device.BindUpdate()
	device.kszUnderlayBindMu.Unlock()
	if err != nil {
		device.log.Errorf("KSZ underlay UDP bind refresh failed; bounded retry scheduled: %v", err)
		go device.kszRetryUnderlayBind(underlayCtx, generation)
		return err
	}
	device.log.Verbosef("KSZ underlay changed; UDP bind refreshed without cycling TUN")
	return nil
}

// Retry a failed UDP bind refresh at most three times (1s, 2s, 4s).
// A newer underlay generation or Device shutdown cancels the retry sequence.
func (device *Device) kszRetryUnderlayBind(ctx context.Context, generation uint64) {
	delays := [...]time.Duration{time.Second, 2 * time.Second, 4 * time.Second}
	for attempt, delay := range delays {
		timer := time.NewTimer(delay)
		select {
		case <-ctx.Done():
			if !timer.Stop() { <-timer.C }
			return
		case <-timer.C:
		}
		device.kszUnderlayBindMu.Lock()
		if ctx.Err() != nil || generation != device.kszDoHUnderlayGeneration.Load() || device.isClosed() || !device.isUp() {
			device.kszUnderlayBindMu.Unlock()
			return
		}
		err := device.BindUpdate()
		device.kszUnderlayBindMu.Unlock()
		if err == nil {
			device.log.Verbosef("KSZ underlay UDP bind refresh recovered on retry %d", attempt+1)
			return
		}
		device.log.Errorf("KSZ underlay UDP bind retry %d/3 failed: %v", attempt+1, err)
	}
	device.log.Errorf("KSZ underlay UDP bind refresh retries exhausted")
}

func (device *Device) kszDoHUnderlaySnapshot() (context.Context, uint64) {
	device.kszUnderlayMu.Lock()
	defer device.kszUnderlayMu.Unlock()
	return device.kszUnderlayCtx, device.kszDoHUnderlayGeneration.Load()
}

func (device *Device) kszDoHStopUnderlay() {
	device.kszUnderlayMu.Lock()
	defer device.kszUnderlayMu.Unlock()
	device.kszDoHUnderlayGeneration.Add(1)
	if device.kszUnderlayCancel != nil { device.kszUnderlayCancel() }
	device.kszUnderlayCtx, device.kszUnderlayCancel = nil, nil
}
"""
proxy_path.write_text(proxy, encoding="utf-8")
print("Patched AWG JNI underlay invalidation, DoH cancellation, and UDP bind refresh.")
