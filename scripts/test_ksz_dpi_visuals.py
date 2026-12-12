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
assert any(node.tag.endswith("FragmentContainerView") for node in tree.iter())
print("KSZ DPI screen shell contract OK: branded header and original fragment navigation ID")
