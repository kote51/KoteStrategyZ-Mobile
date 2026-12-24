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

api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")

device_path = tunnel_root / "tools/libwg-go/amneziawg-go/device/device.go"
ds = device_path.read_text(encoding="utf-8")
ds = once(ds,
"""\tstaticIdentity struct {
""",
"""\tkszPhysicalNetwork struct {
\t\tsync.RWMutex
\t\tnetworkID int32
\t\tgeneration uint64
\t}

\tstaticIdentity struct {
""", "per-device physical network selection state")
field_anchor = """\tkszDoHWorkers sync.WaitGroup
"""
ds = once(ds, field_anchor, field_anchor + """\tkszUnderlayMu sync.Mutex
\tkszUnderlayBindMu sync.Mutex
\tkszUnderlayCtx context.Context
\tkszUnderlayCancel context.CancelFunc
\tkszDoHUnderlayGeneration atomic.Uint64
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

bridge_path = device_path.parent / "ksz_physical_socket_bridge.go"
bridge_path.write_text("""package device

import (
    "errors"
    "fmt"
    "net"
    "syscall"
    "sync"
)

var (
    errKSZPhysicalNetworkUnavailable = errors.New("KSZ physical network unavailable")
    errKSZPhysicalNetworkStale = errors.New("KSZ physical network generation stale")
    errKSZPhysicalSocketBinderUnavailable = errors.New("KSZ physical socket binder unavailable")
)

var kszPhysicalSocketBinderMu sync.RWMutex
var kszPhysicalSocketBinder func(fd int, networkID int32, generation uint64) int32
var kszPhysicalSocketVerifier func(fd int, networkID int32, generation uint64) int32

func SetPhysicalSocketVerifier(verifier func(fd int, networkID int32, generation uint64) int32) {
    kszPhysicalSocketBinderMu.Lock()
    kszPhysicalSocketVerifier = verifier
    kszPhysicalSocketBinderMu.Unlock()
}

func verifyPhysicalSocketSource(fd int, networkID int32, generation uint64) error {
    kszPhysicalSocketBinderMu.RLock()
    verifier := kszPhysicalSocketVerifier
    kszPhysicalSocketBinderMu.RUnlock()
    if verifier == nil { return errKSZPhysicalSocketBinderUnavailable }
    if result := verifier(fd, networkID, generation); result != 0 {
        return fmt.Errorf("physical socket source rejected: %d", result)
    }
    return nil
}


// SetPhysicalSocketBinder installs the Android JNI callback. Non-Android
// builds leave it unset; DIRECT flow admission then fails closed.
func SetPhysicalSocketBinder(binder func(fd int, networkID int32, generation uint64) int32) {
    kszPhysicalSocketBinderMu.Lock()
    kszPhysicalSocketBinder = binder
    kszPhysicalSocketBinderMu.Unlock()
}

// SetPhysicalNetworkSelection publishes one Android-selected underlay
// generation to this Device. A clear uses networkID=-1 and a newer generation.
func (device *Device) SetPhysicalNetworkSelection(networkID int32, generation uint64) error {
    if generation == 0 { return errKSZPhysicalNetworkStale }
    device.kszPhysicalNetwork.Lock()
    defer device.kszPhysicalNetwork.Unlock()
    if generation <= device.kszPhysicalNetwork.generation { return errKSZPhysicalNetworkStale }
    device.kszPhysicalNetwork.networkID = networkID
    device.kszPhysicalNetwork.generation = generation
    return nil
}

// BindPhysicalNetworkSocket binds a newly-created, unconnected socket to the
// exact published Network. It never closes fd; the flow owner must close the original exactly once.
// Android duplicates and closes only its own FD copy.
// VerifyPhysicalNetworkSocket confirms the connected socket's getsockname()
// address belongs to the exact selected Android Network generation.
func (device *Device) physicalNetworkSelection() (int32, uint64, error) {
    device.kszPhysicalNetwork.RLock()
    networkID, generation := device.kszPhysicalNetwork.networkID, device.kszPhysicalNetwork.generation
    device.kszPhysicalNetwork.RUnlock()
    if networkID < 0 || generation == 0 { return -1, 0, errKSZPhysicalNetworkUnavailable }
    return networkID, generation, nil
}

func (device *Device) selectionIsCurrent(networkID int32, generation uint64) bool {
    device.kszPhysicalNetwork.RLock()
    current := device.kszPhysicalNetwork.networkID == networkID &&
        device.kszPhysicalNetwork.generation == generation
    device.kszPhysicalNetwork.RUnlock()
    return current
}

func (device *Device) VerifyPhysicalNetworkSocket(conn net.Conn) error {
    networkID, generation, err := device.physicalNetworkSelection()
    if err != nil { return err }
    return device.VerifyPhysicalNetworkSocketForSelection(conn, networkID, generation)
}

func (device *Device) VerifyPhysicalNetworkSocketForSelection(conn net.Conn, networkID int32, generation uint64) error {
    if conn == nil { return errors.New("KSZ_DIRECT_TCP_CONNECTION_REQUIRED") }
    if networkID < 0 || generation == 0 { return errKSZPhysicalNetworkUnavailable }
    if !device.selectionIsCurrent(networkID, generation) { return errKSZPhysicalNetworkStale }
    raw, ok := conn.(syscall.Conn)
    if !ok { return errors.New("KSZ_DIRECT_TCP_RAW_SOCKET_UNAVAILABLE") }
    rawConn, err := raw.SyscallConn()
    if err != nil { return err }
    var verifyErr error
    if err := rawConn.Control(func(fd uintptr) {
        verifyErr = verifyPhysicalSocketSource(int(fd), networkID, generation)
    }); err != nil { return err }
    if verifyErr != nil { return verifyErr }
    if !device.selectionIsCurrent(networkID, generation) { return errKSZPhysicalNetworkStale }
    return nil
}

func (device *Device) BindPhysicalNetworkSocket(fd int) error {
    networkID, generation, err := device.physicalNetworkSelection()
    if err != nil { return err }
    return device.BindPhysicalNetworkSocketForSelection(fd, networkID, generation)
}

func (device *Device) BindPhysicalNetworkSocketForSelection(fd int, networkID int32, generation uint64) error {
    if fd < 0 { return fmt.Errorf("invalid physical socket fd: %d", fd) }
    if networkID < 0 || generation == 0 { return errKSZPhysicalNetworkUnavailable }
    if !device.selectionIsCurrent(networkID, generation) { return errKSZPhysicalNetworkStale }
    kszPhysicalSocketBinderMu.RLock()
    binder := kszPhysicalSocketBinder
    kszPhysicalSocketBinderMu.RUnlock()
    if binder == nil { return errKSZPhysicalSocketBinderUnavailable }
    if result := binder(fd, networkID, generation); result != 0 {
        return fmt.Errorf("physical socket bind rejected: %d", result)
    }
    if !device.selectionIsCurrent(networkID, generation) { return errKSZPhysicalNetworkStale }
    return nil
}
""", encoding="utf-8")

bridge_test_path = device_path.parent / "ksz_physical_socket_bridge_test.go"
bridge_test_path.write_text("""package device

import "testing"

func TestKSZPhysicalSocketBindRequiresSelection(t *testing.T) {
    SetPhysicalSocketBinder(func(int, int32, uint64) int32 { return 0 })
    t.Cleanup(func() { SetPhysicalSocketBinder(nil) })
    if err := (&Device{}).BindPhysicalNetworkSocket(41); err == nil {
        t.Fatal("bind without a selected physical network must fail closed")
    }
}

func TestKSZPhysicalSocketBindUsesPublishedIdentityAndRetainsFD(t *testing.T) {
    device := &Device{}
    if err := device.SetPhysicalNetworkSelection(1234, 7); err != nil { t.Fatal(err) }
    called := false
    SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32 {
        called = true
        if fd != 41 || networkID != 1234 || generation != 7 {
            t.Fatalf("unexpected binder arguments fd=%d network=%d generation=%d", fd, networkID, generation)
        }
        return 0
    })
    t.Cleanup(func() { SetPhysicalSocketBinder(nil) })
    if err := device.BindPhysicalNetworkSocket(41); err != nil { t.Fatal(err) }
    if !called { t.Fatal("Android binder callback was not invoked") }
}

func TestKSZPhysicalSocketBindRejectsStaleGeneration(t *testing.T) {
    device := &Device{}
    if err := device.SetPhysicalNetworkSelection(10, 2); err != nil { t.Fatal(err) }
    if err := device.SetPhysicalNetworkSelection(11, 2); err == nil {
        t.Fatal("same generation must not replace a selected Network")
    }
    if err := device.SetPhysicalNetworkSelection(-1, 3); err != nil {
        t.Fatalf("new generation clear should be accepted: %v", err)
    }
    if err := device.BindPhysicalNetworkSocket(41); err == nil {
        t.Fatal("cleared selection must reject socket binding")
    }
}

func TestKSZPhysicalSocketBindRejectsHandoverDuringCallback(t *testing.T) {
    device := &Device{}
    if err := device.SetPhysicalNetworkSelection(10, 2); err != nil { t.Fatal(err) }
    SetPhysicalSocketBinder(func(int, int32, uint64) int32 {
        if err := device.SetPhysicalNetworkSelection(11, 3); err != nil { t.Fatal(err) }
        return 0
    })
    t.Cleanup(func() { SetPhysicalSocketBinder(nil) })
    if err := device.BindPhysicalNetworkSocket(41); err == nil {
        t.Fatal("generation change during bind must invalidate the socket")
    }
}
""", encoding="utf-8")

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
"""			if device.kszDNSCache != nil {
				device.kszDNSCache.Put(dns, response, time.Now())
			}
""",
"""			device.kszDoHCachePutIfCurrent(generation, dns, response)
""", "serialize DNS cache insertion with underlay generation changes")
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
	device.kszDNSCache.Reset()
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

 // Serialize cache insertion with underlay generation changes. NotifyUnderlayChanged
 // holds the same mutex while incrementing the generation and clearing the cache.
 func (device *Device) kszDoHCachePutIfCurrent(generation uint64, query, response []byte) {
	device.kszUnderlayMu.Lock()
	defer device.kszUnderlayMu.Unlock()
	if generation != device.kszDoHUnderlayGeneration.Load() || device.kszDNSCache == nil { return }
	device.kszDNSCache.Put(query, response, time.Now())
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

# Register the Kotlin binder class from the Java-owned classloader. Go calls
# this static method synchronously for sockets owned by future DIRECT flows.
facade = once(facade,
"""    public static native int awgNotifyUnderlayChanged(int handle);
""",
"""    public static native int awgNotifyUnderlayChanged(int handle);
    public static native int awgRegisterPhysicalBinder(Class<?> binderClass);
    public static native int awgPublishPhysicalNetwork(int handle, int networkId, long generation);
""", "physical socket binder JNI declarations")
jni = jni.replace("#include <string.h>\n", "#include <string.h>\n#include <pthread.h>\n", 1)
jni = once(jni,
"""extern char *awgVersion();
""",
"""extern char *awgVersion();
extern int awgPublishPhysicalNetwork(int handle, int network_id, long long generation);
extern int awgNotifyUnderlayChanged(int handle);
static JavaVM *ksz_vm;
static jclass ksz_binder_class;
static jmethodID ksz_bind_socket_fd;
static jmethodID ksz_verify_socket_source_fd;
static pthread_mutex_t ksz_binder_mutex = PTHREAD_MUTEX_INITIALIZER;

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgRegisterPhysicalBinder(JNIEnv *env, jclass c, jclass binder_class)
{
    jmethodID method = (*env)->GetStaticMethodID(env, binder_class, "bindSocketFd", "(IIJ)I");
    if (!method || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return -1;
    }
    jmethodID verify_method = (*env)->GetStaticMethodID(env, binder_class, "verifySocketSourceFd", "(IIJ)I");
    if (!verify_method || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return -4;
    }
    jclass global_class = (jclass)(*env)->NewGlobalRef(env, binder_class);
    if (!global_class || (*env)->ExceptionCheck(env)) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return -2;
    }
    JavaVM *vm = NULL;
    if ((*env)->GetJavaVM(env, &vm) != JNI_OK) {
        (*env)->DeleteGlobalRef(env, global_class);
        return -3;
    }
    pthread_mutex_lock(&ksz_binder_mutex);
    if (ksz_binder_class) {
        pthread_mutex_unlock(&ksz_binder_mutex);
        (*env)->DeleteGlobalRef(env, global_class);
        return 0;
    }
    ksz_vm = vm;
    ksz_binder_class = global_class;
    ksz_bind_socket_fd = method;
    ksz_verify_socket_source_fd = verify_method;
    pthread_mutex_unlock(&ksz_binder_mutex);
    return 0;
}

int kszBindPhysicalSocket(int fd, int network_id, unsigned long long generation)
{
    JavaVM *vm;
    jclass binder_class;
    jmethodID method;
    pthread_mutex_lock(&ksz_binder_mutex);
    vm = ksz_vm; binder_class = ksz_binder_class; method = ksz_bind_socket_fd;
    pthread_mutex_unlock(&ksz_binder_mutex);
    if (!vm || !binder_class || !method || fd < 0 || network_id < 0 || generation == 0) return -1;
    JNIEnv *env = NULL;
    int attached = 0;
    jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return -2;
        attached = 1;
    } else if (state != JNI_OK) return -2;
    jint result = (*env)->CallStaticIntMethod(env, binder_class, method, (jint)fd,
                                               (jint)network_id, (jlong)generation);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        result = -3;
    }
    if (attached) (*vm)->DetachCurrentThread(vm);
    return result;
}
""", "Go-to-Kotlin physical socket JNI callback")
jni = once(jni,
"""JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""",
"""int kszVerifyPhysicalSocketSource(int fd, int network_id, unsigned long long generation)
{
    JavaVM *vm;
    jclass binder_class;
    jmethodID method;
    pthread_mutex_lock(&ksz_binder_mutex);
    vm = ksz_vm; binder_class = ksz_binder_class; method = ksz_verify_socket_source_fd;
    pthread_mutex_unlock(&ksz_binder_mutex);
    if (!vm || !binder_class || !method || fd < 0 || network_id < 0 || generation == 0) return -1;
    JNIEnv *env = NULL;
    int attached = 0;
    jint state = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return -2;
        attached = 1;
    } else if (state != JNI_OK) return -2;
    jint result = (*env)->CallStaticIntMethod(env, binder_class, method, (jint)fd,
                                               (jint)network_id, (jlong)generation);
    if ((*env)->ExceptionCheck(env)) { (*env)->ExceptionClear(env); result = -3; }
    if (attached) (*vm)->DetachCurrentThread(vm);
    return result;
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgPublishPhysicalNetwork(JNIEnv *env, jclass c, jint handle, jint network_id, jlong generation)
{
    return awgPublishPhysicalNetwork(handle, network_id, (long long)generation);
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged(JNIEnv *env, jclass c, jint handle)
{
    return awgNotifyUnderlayChanged(handle);
}

JNIEXPORT jint JNICALL Java_org_amnezia_awg_GoBackend_awgGetSocketV4(JNIEnv *env, jclass c, jint handle)
""", "physical network publication and underlay JNI callbacks")
# cgo must see these declarations in the preamble immediately before import "C".
# A // line inserted inside an existing /* ... */ block is only a C comment.
api = once(api,
"""import "C"
""",
"""/*
extern int kszBindPhysicalSocket(int fd, int network_id, unsigned long long generation);
extern int kszVerifyPhysicalSocketSource(int fd, int network_id, unsigned long long generation);
*/
import "C"
""", "cgo physical socket JNI declarations")
api = once(api,
"""//export awgGetSocketV4
""",
"""//export awgPublishPhysicalNetwork
func awgPublishPhysicalNetwork(tunnelHandle int32, networkID int32, generation int64) int32 {
    tunnelHandlesMu.RLock()
    handle, ok := tunnelHandles[tunnelHandle]
    tunnelHandlesMu.RUnlock()
    if !ok || generation <= 0 { return -1 }
    if err := handle.device.SetPhysicalNetworkSelection(networkID, uint64(generation)); err != nil { return -2 }
    device.SetPhysicalSocketBinder(func(fd int, networkID int32, generation uint64) int32 {
        return int32(C.kszBindPhysicalSocket(C.int(fd), C.int(networkID), C.ulonglong(generation)))
    })
    device.SetPhysicalSocketVerifier(func(fd int, networkID int32, generation uint64) int32 {
        return int32(C.kszVerifyPhysicalSocketSource(C.int(fd), C.int(networkID), C.ulonglong(generation)))
    })
    return 0
}

// Go data-plane entry point for a future DIRECT flow. The Device owns the
// selected Network generation; the flow owner retains and closes the original FD.
func awgBindPhysicalSocket(tunnelHandle int32, fd int32) int32 {
    if fd < 0 { return -1 }
    tunnelHandlesMu.RLock()
    handle, ok := tunnelHandles[tunnelHandle]
    tunnelHandlesMu.RUnlock()
    if !ok { return -2 }
    if err := handle.device.BindPhysicalNetworkSocket(int(fd)); err != nil { return -3 }
    return 0
}

//export awgNotifyUnderlayChanged
func awgNotifyUnderlayChanged(tunnelHandle int32) int32 {
    tunnelHandlesMu.RLock()
    handle, ok := tunnelHandles[tunnelHandle]
    tunnelHandlesMu.RUnlock()
    if !ok { return -1 }
    if err := handle.device.NotifyUnderlayChanged(); err != nil { return -1 }
    return 0
}

//export awgGetSocketV4
""", "Go physical socket bind entry point")
api_path.write_text(api, encoding="utf-8")
jni_path.write_text(jni, encoding="utf-8")

backend = once(backend,
"""import org.amnezia.awg.backend.BackendException.Reason;
""",
"""import org.amnezia.awg.backend.BackendException.Reason;
import com.kotestrategyz.android.KszPhysicalNetworkSocketBinder;
""", "Kotlin binder import")
backend = once(backend,
"""        SharedLibraryLoader.loadSharedLibrary(context, "wg-go");
        this.context = context;
""",
"""        SharedLibraryLoader.loadSharedLibrary(context, "wg-go");
        this.context = context;
        final int binderRegistration = awgRegisterPhysicalBinder(KszPhysicalNetworkSocketBinder.class);
        if (binderRegistration != 0)
            Log.e(TAG, "KSZ physical socket binder JNI registration failed: " + binderRegistration);
""", "Kotlin binder JNI registration")
backend = once(backend,
"""    public GoBackend(final Context context) {
""",
"""    public void publishPhysicalNetworkSelection(final int networkId, final long generation) {
        final int handle = currentTunnelHandle;
        if (handle >= 0) {
            final int result = awgPublishPhysicalNetwork(handle, networkId, generation);
            if (result != 0) Log.w(TAG, "KSZ physical network publication rejected: " + result);
        }
    }

    public GoBackend(final Context context) {
""", "physical network publication method")
# Persist the final Java facade after all native declarations have been added.
backend_path.write_text(backend, encoding="utf-8")
facade_path.write_text(facade, encoding="utf-8")

print("Patched AWG underlay lifecycle and Go-to-Kotlin physical socket JNI bridge.")
