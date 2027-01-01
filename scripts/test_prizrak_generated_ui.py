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

prizrak_start = layout.find('android:id="@+id/prizrak_button"')
prizrak_end = layout.find("/>", prizrak_start)
prizrak_block = layout[prizrak_start:prizrak_end]
diagnostics_start = layout.find('android:id="@+id/diagnostics_button"')
diagnostics_card_end = layout.find("</com.google.android.material.card.MaterialCardView>", diagnostics_start)
prizrak_card_start = layout.rfind('<com.google.android.material.card.MaterialCardView', 0, prizrak_start)
prizrak_card_end = layout.find("</com.google.android.material.card.MaterialCardView>", prizrak_start)
prizrak_card = layout[prizrak_card_start:prizrak_card_end + len("</com.google.android.material.card.MaterialCardView>")] if prizrak_card_start >= 0 and prizrak_card_end >= 0 else ""
checks = {
    "main-screen Prizrak button": 'android:id="@+id/prizrak_button"' in layout and ('android:layout_width="match_parent"' in prizrak_block if "<ScrollView" in layout else 'android:layout_width="0dp"' in prizrak_block),
    "Prizrak is below diagnostics, not on AWG": layout.find('android:id="@+id/prizrak_button"') > layout.find('android:id="@+id/diagnostics_button"'),
    "Prizrak follows AWG in vertical layout": (layout.find('android:id="@+id/prizrak_button"') > layout.find('android:id="@+id/awg_button"')) if "<ScrollView" in layout else 'app:layout_constraintTop_toBottomOf="@id/diagnostics_button"' in prizrak_block,
    "AWG/Prizrak non-overlap layout": ('android:layout_width="match_parent"' in prizrak_block and 'android:layout_height="76dp"' in prizrak_block) if "<ScrollView" in layout else ('app:layout_constraintBottom_toTopOf="@id/prizrak_button"' in layout and 'app:layout_constraintVertical_bias="0.0"' in layout),
    "Prizrak is outside diagnostics card": (diagnostics_card_end >= 0 and prizrak_start > diagnostics_card_end) if "<ScrollView" in layout else True,
    "Prizrak has its own standalone card": (prizrak_card_start > diagnostics_card_end and prizrak_card_end > prizrak_start and 'android:id="@+id/prizrak_card"' in prizrak_card) if "<ScrollView" in layout else True,
    "main-screen click handler": "binding.prizrakButton.setOnClickListener" in main,
    "profile activity declaration": 'android:name="com.kotestrategyz.android.PrizrakActivity"' in manifest,
    "VPN service declaration": 'android:name="com.kotestrategyz.android.PrizrakVpnService"' in manifest,
    "private proxy control service declaration": 'android:name="com.kotestrategyz.android.PrizrakControlService"' in manifest,
    "proxy control service shares isolated Core process": 'android:name="com.kotestrategyz.android.PrizrakControlService" android:process=":prizrak" android:exported="false"' in manifest,
    "dedicated Prizrak process": 'android:process=":prizrak"' in manifest,
    "profile import UI": 'Intent.ACTION_OPEN_DOCUMENT' in activity,
    "VPN consent before start": 'VpnService.prepare(this)' in activity,
    "service start action": 'PrizrakVpnService.ACTION_START' in activity,
    "service stop action": 'PrizrakVpnService.ACTION_STOP' in activity,
    "Core TUN descriptor handoff": 'tun.detachFd()' in service,
    "startup failure cleanup stops partial Core": 'runCatching { native.stop() }' in service,
    "startup failure status survives onDestroy": 'stopping = true' in service and 'last_start_status", "failed"' in service,
    "underlay transition fails closed without killing process": 'failClosedUnderlay(failure)' in service and 'terminating dedicated process' not in service,
    "underlay failure stops Core and records reason": 'Underlay transition failed:' in service and 'runCatching { native.stop() }' in service,
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS " if passed else "FAIL ") + name)
if failed:
    raise SystemExit("Generated Prizrak UI integration failed: " + ", ".join(failed))
print("Generated Prizrak UI integration passed.")
