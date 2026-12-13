#!/usr/bin/env python3
"""Validate the DPI settings shell and preserve upstream AndroidX Preference rows."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
layout = root / "app/src/main/res/layout/activity_settings.xml"
tree = ET.parse(layout).getroot()
android_id = "{http://schemas.android.com/apk/res/android}id"
android_text = "{http://schemas.android.com/apk/res/android}text"
ids = [node.attrib.get(android_id, "") for node in tree.iter()]
texts = [node.attrib.get(android_text, "") for node in tree.iter()]
assert any(value.endswith("/settings") for value in ids), "Settings FragmentContainerView ID changed"
assert "Настройки DPI" in texts
assert any("обхода блокировок" in value for value in texts)
assert tree.tag == "LinearLayout"
assert any(node.tag == "androidx.fragment.app.FragmentContainerView" for node in tree.iter())

app_layout = "{http://schemas.android.com/apk/res-auto}layout"
for filename in ("main_settings.xml", "byedpi_ui_settings.xml", "byedpi_cmd_settings.xml"):
    screen_path = root / "app/src/main/res/xml" / filename
    screen = ET.parse(screen_path).getroot()
    assert not any(app_layout in node.attrib for node in screen.iter()), (
        f"{filename} must use upstream AndroidX Preference row layouts"
    )
    assert len(list(screen)) > 0, f"{filename} must not be empty"

assert not (root / "app/src/main/res/layout/ksz_preference_card.xml").exists()
assert not (root / "app/src/main/res/layout/ksz_preference_category.xml").exists()
print("KSZ DPI settings contract OK")
