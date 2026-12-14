#!/usr/bin/env python3
from pathlib import Path

generator = Path("scripts/prepare-engine.sh").read_text(encoding="utf-8")
workflow = Path(".github/workflows/android-engine-apk.yml").read_text(encoding="utf-8")
roadmap = Path("ROADMAP.md").read_text(encoding="utf-8")

# Both generated Android modules must enforce Android 9+, not only the app.
if generator.count("minSdk = 28") != 2:
    raise SystemExit("Generated app and AWG tunnel must both use minSdk 28")
if "minSdk = 24" in generator or "minSdk is not API 24" in generator:
    raise SystemExit("Android 7 minimum remains in the engine generator")
if "minSdk is not API 28 (Android 9 minimum required by KSZ)" not in generator:
    raise SystemExit("Generator must fail if the generated app is not API 28")
if "# minSdk is Android 9 (API 28): V2 is the minimum required scheme." not in workflow:
    raise SystemExit("APK signature compatibility policy must document Android 9 / API 28")
if "Test Android 9+ compatibility" not in roadmap:
    raise SystemExit("Roadmap must declare Android 9+ as the compatibility floor")
if "Android 7+" in roadmap:
    raise SystemExit("Roadmap still advertises Android 7+ compatibility")
print("Android 9 minimum SDK policy passed.")
