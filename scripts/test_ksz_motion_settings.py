#!/usr/bin/env python3
"""Contract tests for the selectable, performance-aware KSZ motion policy."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
activity = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt").read_text()
motion = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszPremiumMotion.kt").read_text()
settings = ET.parse(root / "app/src/main/res/xml/main_settings.xml").getroot()
strings = ET.parse(root / "app/src/main/res/values/strings.xml").getroot()
arrays = ET.parse(root / "app/src/main/res/values/arrays.xml").getroot()

assert 'androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).getString("ksz_animation_mode", "light")' in activity
assert 'android:key="ksz_animation_mode"' in (root / "app/src/main/res/xml/main_settings.xml").read_text()
assert "android:defaultValue=\"light\"" in (root / "app/src/main/res/xml/main_settings.xml").read_text()
assert "ValueAnimator.areAnimatorsEnabled()" in motion
assert "Settings.Global.ANIMATOR_DURATION_SCALE" in motion
assert 'mode == "off"' in motion
assert 'mode == "full"' in motion
assert "if (full) 360L else 180L" in motion
assert "while" not in motion and "postDelayed" not in motion
assert any(x.attrib.get("name") == "ksz_animation_title" for x in strings)
assert any(x.attrib.get("name") == "ksz_animation_entries" for x in arrays)
assert any(x.attrib.get("name") == "ksz_animation_values" for x in arrays)
print("KSZ motion settings contract OK: full/light/off, default light, system scale, no animation loops")
