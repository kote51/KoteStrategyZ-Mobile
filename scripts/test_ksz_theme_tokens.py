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


# KSZ-owned programmatic screens consume the shared semantic palette.
repo_root = Path(__file__).resolve().parents[1]
adapter = repo_root / "android-adapter/src/main/kotlin/com/kotestrategyz/android"
palette_source = (adapter / "KszTheme.kt").read_text(encoding="utf-8")
required_palette = {
    "statusBar", "canvas", "accentCyan", "textPrimary", "surface",
    "stroke", "textBody", "surfaceRaised", "textSecondary", "statusError",
    "danger", "success", "warning", "white",
}
missing_palette = sorted(name for name in required_palette if not re.search(rf"\b{name}\s*=", palette_source))
if missing_palette:
    raise SystemExit("Missing shared KSZ theme colors: " + ", ".join(missing_palette))
for filename in ("AmneziaWgActivity.kt", "NetworkDiagnosticsActivity.kt"):
    source = (adapter / filename).read_text(encoding="utf-8")
    if "Color.rgb(" in source or "Color.WHITE" in source:
        raise SystemExit(f"Hard-coded color remains in KSZ screen: {filename}")
    if "KszTheme." not in source:
        raise SystemExit(f"KSZ screen does not use shared theme: {filename}")
print("KSZ shared Kotlin theme contract OK: semantic palette and both primary screens")


# AmneziaWG, MTProto and Network Lab use the same elevated panel language.
awg = (adapter / "AmneziaWgActivity.kt").read_text(encoding="utf-8")
lab = (adapter / "NetworkDiagnosticsActivity.kt").read_text(encoding="utf-8")
for token in (
    "roundedBackground(KszTheme.surfaceRaised, dp(18), KszTheme.strokeSubtle, dp(1))",
    "roundedBackground(KszTheme.surfaceRaised, dp(16), KszTheme.strokeSubtle, dp(1))",
):
    if token not in awg:
        raise SystemExit(f"AmneziaWG shared card surface missing: {token}")
for token in (
    "private fun panelBackground(radiusDp: Int = 18)",
    "setColor(KszTheme.surfaceRaised)",
    "setStroke(dp(1), KszTheme.strokeSubtle)",
    "styleActionButton(this, primary = true)",
    "background = panelBackground(18)",
):
    if token not in lab:
        raise SystemExit(f"Network Lab shared card/action style missing: {token}")
print("KSZ primary screens share elevated card surfaces and consistent action styling")
