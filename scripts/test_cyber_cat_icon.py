#!/usr/bin/env python3
"""Verify Cyber Cat launcher resources and manifest wiring."""
from pathlib import Path
import sys
root=Path(sys.argv[1]) if len(sys.argv)>1 else Path("engine/ByeDPIAndroid")
res=root/"app/src/main/res"
manifest=(root/"app/src/main/AndroidManifest.xml").read_text(encoding="utf-8")
assert 'android:icon="@mipmap/ic_launcher"' in manifest
assert 'android:roundIcon="@mipmap/ic_launcher_round"' in manifest
required=("drawable/ksz_cyber_cat_foreground.xml","drawable/ksz_cyber_cat_full.xml","mipmap/ic_launcher.xml","mipmap/ic_launcher_round.xml","mipmap-anydpi-v26/ic_launcher.xml","mipmap-anydpi-v26/ic_launcher_round.xml","values/ic_launcher_background.xml")
for item in required:
    if not (res/item).is_file(): raise SystemExit("Missing launcher resource: "+item)
for item in ("mipmap-anydpi-v26/ic_launcher.xml","mipmap-anydpi-v26/ic_launcher_round.xml"):
    if "@drawable/ksz_cyber_cat_foreground" not in (res/item).read_text(encoding="utf-8"):
        raise SystemExit("Adaptive foreground not wired: "+item)
print("KSZ Cyber Cat launcher resources: OK")
