#!/usr/bin/env python3
"""Validate the DPI settings shell keeps the upstream AndroidX preference implementation."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
layout = root / "app/src/main/res/layout/activity_settings.xml"
tree = ET.parse(layout).getroot()
android_id = "{http://schemas.android.com/apk/res/android}id"
android_text = "{http://schemas.android.com/apk/res/android}text"
android_heading = "{http://schemas.android.com/apk/res/android}accessibilityHeading"
android_background = "{http://schemas.android.com/apk/res/android}background"
ids = [node.attrib.get(android_id, "") for node in tree.iter()]
assert any(value.endswith("/settings") for value in ids), "Settings FragmentContainerView ID changed"
texts = [node.attrib.get(android_text, "") for node in tree.iter()]
assert "Настройки DPI" in texts
assert any("обхода блокировок" in value for value in texts)
assert "KSZ · СЕТЕВЫЕ ИНСТРУМЕНТЫ" in texts
assert tree.tag == "LinearLayout"
assert tree.attrib.get(android_background) == "@drawable/ksz_screen_background"
assert any(node.attrib.get(android_heading) == "true" for node in tree.iter()), (
    "DPI settings screen title must be exposed as an accessibility heading"
)
assert any(node.tag == "View" and node.attrib.get(android_background) == "@color/ksz_cyan"
           for node in tree.iter()), "KSZ cyan accent rule missing"
assert any(node.tag == "androidx.fragment.app.FragmentContainerView" for node in tree.iter()), (
    "SettingsActivity must retain the upstream FragmentContainerView host"
)

# AndroidX Preference owns its row/category view holders. Do not inject a
# MaterialCardView layout into Preference: the custom holder has caused
# runtime crashes on devices with differing AndroidX/Material implementations.
app_layout = "{http://schemas.android.com/apk/res-auto}layout"
for filename in ("main_settings.xml", "byedpi_ui_settings.xml", "byedpi_cmd_settings.xml"):
    screen_path = root / "app/src/main/res/xml" / filename
    screen = ET.parse(screen_path).getroot()
    assert not any(app_layout in node.attrib for node in screen.iter()), (
        f"{filename} must use upstream AndroidX Preference row layouts"
    )
    assert len(list(screen)) > 0, f"{filename} must not be empty"

assert not (root / "app/src/main/res/layout/ksz_preference_card.xml").exists(), (
    "Custom Preference card layout must not be generated"
)
assert not (root / "app/src/main/res/layout/ksz_preference_category.xml").exists(), (
    "Custom Preference category layout must not be generated"
)

print("KSZ DPI settings contract OK: semantic branded shell, accessible title, upstream AndroidX rows retained")
