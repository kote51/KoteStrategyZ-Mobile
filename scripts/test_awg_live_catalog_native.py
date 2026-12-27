#!/usr/bin/env python3
"""Static contract for the live GeoIP/GeoSite snapshot JNI bridge."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_awg_live_catalog_native.py <awg tunnel root>")
root = Path(sys.argv[1])
backend = (root / "src/main/java/org/amnezia/awg/backend/GoBackend.java").read_text(encoding="utf-8")
facade = (root / "src/main/java/org/amnezia/awg/GoBackend.java").read_text(encoding="utf-8")
api = (root / "tools/libwg-go/api-android.go").read_text(encoding="utf-8")
jni = (root / "tools/libwg-go/jni.c").read_text(encoding="utf-8")
wire = Path("scripts/awg/ksz_live_catalog_wire.go").read_text(encoding="utf-8")

for token in (
    "public int replaceLiveCatalogSnapshot(final Tunnel tunnel, final String snapshot)",
    "tunnel != currentTunnel || currentTunnelHandle < 0",
    "snapshot.length() > (16 * 1024 * 1024)",
    "snapshot.charAt(i) > 0x7f",
    "awgReplaceLiveCatalogSnapshot(currentTunnelHandle, snapshot)",
):
    if token not in backend:
        raise SystemExit(f"AWG backend catalog method is incomplete: {token}")
if "public static native int awgReplaceLiveCatalogSnapshot(int handle, String snapshot);" not in facade:
    raise SystemExit("Java native facade is missing the catalog method")
for token in (
    "func awgReplaceLiveCatalogSnapshot(tunnelHandle int32, snapshot string) int32",
    "tunnelHandlesMu.RLock()",
    "handle.device.KSZReplaceLiveCatalogSnapshot([]byte(snapshot))",
):
    if token not in api:
        raise SystemExit(f"Go catalog entry point is incomplete: {token}")
for token in (
    "Java_org_amnezia_awg_GoBackend_awgReplaceLiveCatalogSnapshot",
    "GetStringUTFChars",
    "GetStringUTFLength",
    "ReleaseStringUTFChars",
    "awgReplaceLiveCatalogSnapshot(handle, (struct go_string)",
):
    if token not in jni:
        raise SystemExit(f"JNI catalog conversion is incomplete: {token}")
if "func (device *Device) KSZReplaceLiveCatalogSnapshot(data []byte) error" not in wire:
    raise SystemExit("AWG Device does not expose the validated snapshot replacement method")
if "replaceSnapshotJSON(data)" not in wire:
    raise SystemExit("Native bridge does not use the atomic snapshot validator")
# The JNI bridge is useful only if the Android lifecycle owner actually hands
# the verified last-known-good snapshot to each newly-created live TUN.
controller_path = Path("android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt")
controller = controller_path.read_text(encoding="utf-8")
apply_start = controller.find("private fun applyVerifiedGeoCatalog(")
if apply_start < 0:
    raise SystemExit("Android controller is missing the verified catalog handoff")
apply_end = controller.find("\n    }", apply_start)
if apply_end < 0:
    raise SystemExit("Android catalog handoff method is unterminated")
apply_body = controller[apply_start:apply_end]
for token in (
    "currentVerified()",
    "replaceLiveCatalogSnapshot(tunnel, String(envelope, Charsets.US_ASCII))",
    '"geo_catalog_applied_to_tun"',
):
    if token not in apply_body:
        raise SystemExit(f"Android verified catalog handoff is incomplete: {token}")
if controller.count("applyVerifiedGeoCatalog(context.applicationContext, activeBackend)") != 2:
    raise SystemExit("Android controller must reapply the verified catalog after connect and profile replacement")
print("Android-to-Go live catalog JNI and Android lifecycle handoff contract passed.")
