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

for token in (
    "private volatile int currentTunnelHandle = -1",
    "awgNotifyUnderlayChanged(backend.currentTunnelHandle)",
    "networkIds.add(network.hashCode() + \":\" + caps.hashCode() + \":\" + (links == null ? 0 : links.hashCode()))",
    "final Network defaultNetwork = defaultUnderlayNetwork",
    "defaultNetwork.hashCode()",
    "defaultCapabilities.hashCode()",
    "activeInfo.getType()",
    "snapshot.equals(lastUnderlaySnapshot)",
):
    if token not in backend:
        raise SystemExit(f"Android AWG backend does not publish stable underlay transitions: {token}")
if "awgNotifyUnderlayChanged" not in facade:
    raise SystemExit("Java native facade is missing awgNotifyUnderlayChanged")
for token in (
    "var tunnelHandlesMu sync.RWMutex",
    "func awgNotifyUnderlayChanged(tunnelHandle int32)",
    "handle.device.NotifyUnderlayChanged()",
):
    if token not in api:
        raise SystemExit(f"Go Android API is missing synchronized underlay callback: {token}")
if "Java_org_amnezia_awg_GoBackend_awgNotifyUnderlayChanged" not in jni:
    raise SystemExit("JNI bridge is missing the AWG underlay callback")
for token in (
    "kszUnderlayCtx context.Context",
    "kszUnderlayCancel context.CancelFunc",
    "kszDoHUnderlayGeneration atomic.Uint64",
    "device.kszDoHStopUnderlay()",
):
    if token not in device:
        raise SystemExit(f"AWG Device is missing underlay lifecycle state: {token}")
for token in (
    "func (device *Device) NotifyUnderlayChanged()",
    "device.kszTunWriteMu.Lock()",
    "device.kszDoHRouteProof.reset()",
    "context.AfterFunc(underlayCtx, cancel)",
    "generation != device.kszDoHUnderlayGeneration.Load()",
    "func (device *Device) kszDoHStopUnderlay()",
):
    if token not in proxy:
        raise SystemExit(f"Native DoH handover invalidation is incomplete: {token}")
print("Android-to-Go AWG underlay invalidation contract passed.")
