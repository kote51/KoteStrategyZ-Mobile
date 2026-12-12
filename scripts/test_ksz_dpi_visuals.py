#!/usr/bin/env python3
"""Validate the redesigned DPI/settings shell preserves the navigation contract."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
layout = root / "app/src/main/res/layout/activity_settings.xml"
tree = ET.parse(layout).getroot()
android_id = "{http://schemas.android.com/apk/res/android}id"
android_text = "{http://schemas.android.com/apk/res/android}text"
ids = [node.attrib.get(android_id, "") for node in tree.iter()]
assert any(value.endswith("/settings") for value in ids), "Settings FragmentContainerView ID changed"
texts = [node.attrib.get(android_text, "") for node in tree.iter()]
assert "Настройки DPI" in texts
assert any("обхода блокировок" in value for value in texts)
assert tree.tag == "LinearLayout"
assert any(node.tag == "androidx.fragment.app.FragmentContainerView" for node in tree.iter()), "SettingsActivity must retain the upstream FragmentContainerView host"

# The settings list must use a real MaterialCardView layout with the IDs
# AndroidX Preference expects for title, summary, icon and switch widgets.
card = root / "app/src/main/res/layout/ksz_preference_card.xml"
card_tree = ET.parse(card).getroot()
card_ids = [node.attrib.get(android_id, "") for node in card_tree.iter()]
for required in ("title", "summary", "icon_frame", "icon", "widget_frame"):
    assert any(value.endswith("/" + required) for value in card_ids), f"Preference card missing {required}"
assert card_tree.tag.endswith("MaterialCardView")

app_layout = "{http://schemas.android.com/apk/res-auto}layout"
for filename in ("main_settings.xml", "byedpi_ui_settings.xml", "byedpi_cmd_settings.xml"):
    screen = ET.parse(root / "app/src/main/res/xml" / filename).getroot()
    rows = [node for node in screen.iter() if node.tag.rsplit("}", 1)[-1].endswith("Preference") and node.tag.rsplit("}", 1)[-1] not in ("PreferenceScreen", "PreferenceCategory")]
    assert rows, f"No preference rows in {filename}"
    assert all(node.attrib.get(app_layout) == "@layout/ksz_preference_card" for node in rows), f"Unstyled preference row in {filename}"

category = ET.parse(root / "app/src/main/res/layout/ksz_preference_category.xml").getroot()
category_ids = [node.attrib.get(android_id, "") for node in category.iter()]
assert any(value.endswith("/title") for value in category_ids)
assert any(value.endswith("/summary") for value in category_ids)
for filename in ("main_settings.xml", "byedpi_ui_settings.xml", "byedpi_cmd_settings.xml"):
    screen = ET.parse(root / "app/src/main/res/xml" / filename).getroot()
    categories = [node for node in screen.iter() if node.tag.rsplit("}", 1)[-1].endswith("PreferenceCategory")]
    assert categories and all(node.attrib.get(app_layout) == "@layout/ksz_preference_category" for node in categories), f"Unstyled category header in {filename}"

print("KSZ DPI visual contract OK: branded shell, card-based DPI rows, AndroidX binding IDs and original navigation ID and FragmentContainerView host")
