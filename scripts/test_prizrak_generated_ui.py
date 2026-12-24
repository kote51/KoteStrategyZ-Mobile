#!/usr/bin/env python3
"""Verify Prizrak is wired into the final generated Android application."""
from pathlib import Path
import sys

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
layout = (root / "app/src/main/res/layout/activity_main.xml").read_text(encoding="utf-8")
main = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt").read_text(encoding="utf-8")
manifest = (root / "app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
activity = (root / "app/src/main/java/com/kotestrategyz/android/PrizrakActivity.kt").read_text(encoding="utf-8")
service = (root / "app/src/main/java/com/kotestrategyz/android/PrizrakVpnService.kt").read_text(encoding="utf-8")

checks = {
    "main-screen Prizrak button": 'android:id="@+id/prizrak_button"' in layout,
    "main-screen click handler": "binding.prizrakButton.setOnClickListener" in main,
    "profile activity declaration": 'android:name="com.kotestrategyz.android.PrizrakActivity"' in manifest,
    "VPN service declaration": 'android:name="com.kotestrategyz.android.PrizrakVpnService"' in manifest,
    "dedicated Prizrak process": 'android:process=":prizrak"' in manifest,
    "profile import UI": 'Intent.ACTION_OPEN_DOCUMENT' in activity,
    "VPN consent before start": 'VpnService.prepare(this)' in activity,
    "service start action": 'PrizrakVpnService.ACTION_START' in activity,
    "service stop action": 'PrizrakVpnService.ACTION_STOP' in activity,
    "Core TUN descriptor handoff": 'tun.detachFd()' in service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS " if passed else "FAIL ") + name)
if failed:
    raise SystemExit("Generated Prizrak UI integration failed: " + ", ".join(failed))
print("Generated Prizrak UI integration passed.")
