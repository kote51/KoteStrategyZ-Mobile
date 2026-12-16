#!/usr/bin/env python3
"""Contract tests for the selectable, performance-aware KSZ motion policy."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
activity = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt").read_text()
motion = (root / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszPremiumMotion.kt").read_text()
settings_xml = (root / "app/src/main/res/xml/main_settings.xml").read_text(encoding="utf-8")
strings = ET.parse(root / "app/src/main/res/values/strings.xml").getroot()
arrays = ET.parse(root / "app/src/main/res/values/arrays.xml").getroot()

assert 'androidx.preference.PreferenceManager.getDefaultSharedPreferences(this).getString("ksz_animation_mode", "auto")' in activity
assert 'android:key="ksz_animation_mode"' in settings_xml
assert 'android:defaultValue="auto"' in settings_xml
assert "ValueAnimator.areAnimatorsEnabled()" in motion
assert "Settings.Global.ANIMATOR_DURATION_SCALE" in motion
assert 'resolvedMode == "off"' in motion
assert 'resolvedMode == "full"' in motion
assert "ActivityManager" in motion
assert "manager.isLowRamDevice" in motion
assert "memory.lowMemory" in motion
assert "memory.availMem < 96L * 1024L * 1024L" in motion
assert 'if (mode == "auto")' in motion
assert "content.animate().cancel()" in motion
assert "content.childCount" not in motion
assert "for (index in" not in motion
assert ".setDuration(if (full) 300L else 150L)" in motion
assert "while" not in motion and "postDelayed" not in motion
assert any(x.attrib.get("name") == "ksz_animation_title" for x in strings)
assert any(x.attrib.get("name") == "ksz_animation_entries" for x in arrays)
assert any(x.attrib.get("name") == "ksz_animation_values" for x in arrays)
entries = next(x for x in arrays if x.attrib.get("name") == "ksz_animation_entries")
values = next(x for x in arrays if x.attrib.get("name") == "ksz_animation_values")
assert [x.text for x in entries] == ["Авто · учитывать память устройства", "Полная · все эффекты", "Лёгкая · одна короткая анимация", "Выключена · без анимации"]
assert [x.text for x in values] == ["auto", "full", "light", "off"]
print("KSZ motion settings contract OK: auto low-RAM fallback, full/light/off, system scale, single animator")
