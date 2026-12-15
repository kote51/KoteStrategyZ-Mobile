#!/usr/bin/env python3
"""Guard the generated KSZ semantic color resource contract."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
res = root / "app/src/main/res"
colors = ET.parse(res / "values/ksz_colors.xml").getroot()
entries = {node.attrib.get("name"): (node.text or "").strip() for node in colors.findall("color")}
required = {
    "ksz_canvas", "ksz_surface", "ksz_surface_alt", "ksz_stroke",
    "ksz_text_primary", "ksz_text_secondary", "ksz_cyan",
    "ksz_cyan_action", "ksz_status_unknown", "ksz_dark_ink",
}
missing = sorted(required - entries.keys())
if missing:
    raise SystemExit("Missing semantic color tokens: " + ", ".join(missing))
for name, value in entries.items():
    if not re.fullmatch(r"#[0-9A-Fa-f]{6,8}", value):
        raise SystemExit(f"Invalid color value for {name}: {value}")
targets = [
    res / "layout/activity_main.xml",
    res / "layout/activity_settings.xml",
    res / "drawable/ksz_screen_background.xml",
    res / "drawable/ksz_brand_orb.xml",
    res / "drawable/ksz_status_dot.xml",
]
for path in targets:
    tree = ET.parse(path)
    text = path.read_text(encoding="utf-8")
    if re.search(r"#[0-9A-Fa-f]{6,8}", text):
        raise SystemExit(f"Hard-coded color literal remains in themed resource: {path}")
    if "@color/ksz_" not in text:
        raise SystemExit(f"No shared KSZ color token referenced by: {path}")
print(f"KSZ semantic theme contract OK: {len(entries)} tokens, {len(targets)} XML resources")
