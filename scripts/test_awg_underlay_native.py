#!/usr/bin/env python3
"""Static contract for Android-to-Go AWG underlay invalidation."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_underlay_native.py <awg tunnel root>")

root = Path(sys.argv[1])
backend = (root / "src/main/java/org/amnezia/awg/backend/GoBackend.java").read_text(encoding="utf-8")
facade = (root / "src/main/java/org/amnezia/awg/GoBackend.java").read_text(encoding="utf-8")
api = (root / "tools/libwg-go/api-android.go").read_text(encoding="utf-8")
jni = (root / "tools/libwg-go/jni.c").read_text(encoding="utf-8")
device = (root / "tools/libwg-go/amneziawg-go/device/device.go").read_text(encoding="utf-8")
proxy = (root / "tools/libwg-go/amneziawg-go/device/ksz_doh_proxy.go").read_text(encoding="utf-8")
controller = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")

for token in (
    "private volatile int currentTunnelHandle = -1",
    "awgNotifyUnderlayChanged(backend.currentTunnelHandle)",
    "if (validated == 0)",
    "!event.equals(\"TUN_UP\")",
    "AWG_BIND_REFRESH_DEFERRED",
    "AWG_BIND_REFRESH_FAILED",
    "AWG_BIND_REFRESHED",
    "networkIds.add(network.hashCode() + \":\" + caps.hashCode() + \":\" + (links == null ? 0 : links.hashCode()))",
    "final Network defaultNetwork = defaultUnderlayNetwork",
    "defaultNetwork.hashCode()",
    "defaultCapabilities.hashCode()",
    "activeInfo.getType()",
    "snapshot.equals(lastUnderlaySnapshot)",
):
    if token not in backend:
        raise SystemExit(f"Android AWG backend does not publish stable underlay transitions: {token}")
if "public static native int awgNotifyUnderlayChanged(int handle)" not in facade:
    raise SystemExit("Java native facade is missing awgNotifyUnderlayChanged")
for token in (
    "var tunnelHandlesMu sync.RWMutex",
    "func awgNotifyUnderlayChanged(tunnelHandle int32) int32",
    "if err := handle.device.NotifyUnderlayChanged(); err != nil { return -1 }",
):
    if token not in api:
        raise SystemExit(f"Go Android API is missing synchronized underlay callback: {token}")
if "Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged" not in jni or "extern int awgNotifyUnderlayChanged(int handle);" not in jni or "return awgNotifyUnderlayChanged(handle);" not in jni:
    raise SystemExit("JNI bridge is missing the AWG underlay callback result")
for token in (
    "kszUnderlayCtx context.Context",
    "kszUnderlayCancel context.CancelFunc",
    "kszUnderlayBindMu sync.Mutex",
    "kszDoHUnderlayGeneration atomic.Uint64",
    "device.kszDoHStopUnderlay()",
):
    if token not in device:
        raise SystemExit(f"AWG Device is missing underlay lifecycle state: {token}")
for token in (
    "func (device *Device) NotifyUnderlayChanged() error",
    "err := device.BindUpdate()",
    "go device.kszRetryUnderlayBind(underlayCtx, generation)",
    "func (device *Device) kszRetryUnderlayBind(ctx context.Context, generation uint64)",
    "delays := [...]time.Duration{time.Second, 2 * time.Second, 4 * time.Second}",
    "generation != device.kszDoHUnderlayGeneration.Load()",
    "KSZ underlay UDP bind retry %d/3 failed",
    "KSZ underlay UDP bind refresh retries exhausted",
    "device.log.Verbosef(\"KSZ underlay changed; UDP bind refreshed without cycling TUN\")",
    "device.kszTunWriteMu.Lock()",
    "device.kszDoHRouteProof.reset()",
    "context.AfterFunc(underlayCtx, cancel)",
    "generation != device.kszDoHUnderlayGeneration.Load()",
    "func (device *Device) kszDoHStopUnderlay()",
):
    if token not in proxy:
        raise SystemExit(f"Native DoH handover invalidation is incomplete: {token}")
for token in (
    'event == "LOST" || event.endsWith("_LOST")',
    '"AWG_BIND_REFRESHED"',
    '"AWG_BIND_REFRESH_FAILED"',
    '"AWG_BIND_REFRESH_DEFERRED"',
    "UDP-сокеты AWG перепривязаны",
    "scheduleUnderlayPeerHandshakeCheck(context.applicationContext)",
    "fun scheduleUnderlayPeerHandshakeCheck(context: Context)",
    "val baseline = lastHandshakeEpochSeconds()",
    "val current = lastHandshakeEpochSeconds()",
    "current > baseline",
    "awg_peer_handshake_confirmed_after_underlay",
    "awg_peer_handshake_not_confirmed_after_underlay",
    "peerCheckGeneration.incrementAndGet()",
    "peerCheckTask?.cancel(false)",
):
    if token not in controller:
        raise SystemExit(f"AWG recovery outcome is not connected to diagnostics: {token}")

print("Android-to-Go AWG underlay invalidation and UDP rebind contract passed.")
