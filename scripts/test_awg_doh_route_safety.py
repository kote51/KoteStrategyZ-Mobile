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

required_controller = [
    "appPackage !in excludedApps",
    "includedApps.isEmpty() || appPackage in includedApps",
    "KSZ_DOH_REQUIRES_APP_INCLUDED_IN_AWG",
    "AllowedIPs alone cannot override Android's per-app VPN exclusion",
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
if 'scripts/test_awg_doh_route_safety.py "$ENGINE_DIR"' not in prepare:
    raise SystemExit("DoH route safety test is not part of engine preparation")

print("KSZ DoH per-app VPN routing and socket lifecycle safety: OK")
