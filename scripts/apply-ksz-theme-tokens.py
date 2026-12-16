#!/usr/bin/env python3
"""Replace repeated KSZ dashboard/settings literals with shared semantic color resources."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("engine/ByeDPIAndroid")
res = root / "app/src/main/res"
targets = [
    res / "layout/activity_main.xml",
    res / "layout/activity_settings.xml",
    res / "drawable/ksz_screen_background.xml",
    res / "drawable/ksz_brand_orb.xml",
    res / "drawable/ksz_status_dot.xml",
]
missing = [str(p) for p in targets if not p.is_file()]
if missing:
    raise SystemExit("Required KSZ UI resources missing: " + ", ".join(missing))

tokens = {
    "ksz_canvas": "#07101C",
    "ksz_canvas_top": "#081321",
    "ksz_canvas_mid": "#0A1727",
    "ksz_surface": "#101F32",
    "ksz_surface_alt": "#11243A",
    "ksz_surface_button": "#1A3048",
    "ksz_stroke": "#29445D",
    "ksz_stroke_alt": "#35546D",
    "ksz_stroke_card": "#29465F",
    "ksz_text_primary": "#F4F8FF",
    "ksz_text_support": "#D8E9F8",
    "ksz_text_button": "#F1F6FC",
    "ksz_text_secondary": "#9CB1C9",
    "ksz_text_muted": "#8FA6BF",
    "ksz_text_subtle": "#8EA6BF",
    "ksz_text_footer": "#526D87",
    "ksz_cyan": "#61DDF5",
    "ksz_cyan_action": "#52D9F2",
    "ksz_cyan_ripple": "#66FFFFFF",
    "ksz_cyan_ripple_alt": "#334FD8F2",
    "ksz_orb_start": "#70E7F7",
    "ksz_orb_end": "#2BAFCF",
    "ksz_orb_stroke": "#9AFFFFFF",
    "ksz_status_unknown": "#8295A8",
    "ksz_dark_ink": "#06111D",
}
# Convert every remaining literal in the themed resources into a stable semantic token.
# This keeps generated layouts free of inline colors even when the dashboard evolves.
for path in targets:
    source = path.read_text(encoding="utf-8")
    for value in sorted(set(re.findall(r"#[0-9A-Fa-f]{6,8}", source))):
        token_name = "ksz_custom_" + value[1:].lower()
        tokens.setdefault(token_name, value.upper())

values = res / "values"
values.mkdir(parents=True, exist_ok=True)
colors_file = values / "ksz_colors.xml"
entries = "\n".join(f'    <color name="{name}">{value}</color>' for name, value in tokens.items())
colors_file.write_text(
    '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n' + entries + '\n</resources>\n',
    encoding="utf-8",
)
for path in targets:
    source = path.read_text(encoding="utf-8")
    for name, value in tokens.items():
        source = source.replace(value, f"@color/{name}")
    path.write_text(source, encoding="utf-8")
    try:
        ET.parse(path)
    except ET.ParseError as exc:
        raise SystemExit(f"Invalid XML after applying semantic colors in {path}: {exc}")
print(f"KSZ semantic color tokens applied: {len(tokens)} tokens across {len(targets)} UI resources")
