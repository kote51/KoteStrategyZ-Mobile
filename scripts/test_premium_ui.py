#!/usr/bin/env python3
"""Validate the generated premium dashboard against the real Android activity."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

repo = Path(__file__).resolve().parents[1]
engine = Path(sys.argv[1]) if len(sys.argv) > 1 else repo / "engine/ByeDPIAndroid"
layout = engine / "app/src/main/res/layout/activity_main.xml"
activity = engine / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/MainActivity.kt"
motion = engine / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszPremiumMotion.kt"
status_helper = engine / "app/src/main/java/io/github/dovecoteescapee/byedpi/activities/KszDashboardStatus.kt"
mascot = engine / "app/src/main/res/drawable/ksz_cyber_cat_idle.xml"
mascot_states = ["idle", "connecting", "protected", "degraded", "error"]

for path in (layout, activity, motion, status_helper, mascot):
    if not path.is_file():
        raise SystemExit(f"Required generated Android file missing: {path}")

try:
    root = ET.parse(layout).getroot()
except ET.ParseError as exc:
    raise SystemExit(f"Premium dashboard XML is invalid: {exc}")

android_id = "{http://schemas.android.com/apk/res/android}id"
layout_ids = {
    value.rsplit("/", 1)[-1]
    for node in root.iter()
    if (value := node.attrib.get(android_id))
}
source = activity.read_text(encoding="utf-8")
motion_source = motion.read_text(encoding="utf-8")
status_source = status_helper.read_text(encoding="utf-8")

# Every ViewBinding reference in MainActivity must have a matching view in XML.
binding_refs = {name for name in re.findall(r"binding\.([A-Za-z_][A-Za-z0-9_]*)", source) if not name.startswith("_") and not name.lower().endswith("binding")}
binding_refs.discard("root")  # Binding.root is the root view, not an XML child ID.
binding_ids = {
    re.sub(r"([A-Z])", lambda m: "_" + m.group(1).lower(), name)
    for name in binding_refs
}
missing = sorted(binding_ids - layout_ids)
if missing:
    raise SystemExit("ViewBinding references missing from activity_main.xml: " + ", ".join(missing))

# These controls must remain real wired buttons, not decorative layout elements.
required_handlers = {
    "statusButton": "status_button",
    "awgButton": "awg_button",
    "diagnosticsButton": "diagnostics_button",
    "supportAuthorButton": "support_author_button",
}
for binding_name, view_id in required_handlers.items():
    if view_id not in layout_ids:
        raise SystemExit(f"Required dashboard control missing: {view_id}")
    if not re.search(
        rf"binding\.{binding_name}\.setOnClickListener\s*\{{",
        source
    ):
        raise SystemExit(f"Click handler missing for binding.{binding_name}")

if "KszPremiumMotion.apply(binding.root)" not in source:
    raise SystemExit("Entrance motion is not invoked from MainActivity")
if "DecelerateInterpolator" not in motion_source or "setStartDelay" not in motion_source:
    raise SystemExit("Staggered entrance motion implementation is incomplete")

# Ensure the activity's options-menu lifecycle remains present (settings/log actions).
for token in ("onCreateOptionsMenu", "onOptionsItemSelected"):
    if token not in source:
        raise SystemExit(f"Existing Android menu lifecycle missing: {token}")


# The dashboard must expose live network facts and refresh on every resume.
for view_id in ("network_underlay_status", "network_ip_status", "network_dns_status", "network_awg_status", "network_mtproto_status"):
    if view_id not in layout_ids:
        raise SystemExit(f"Live network status view missing: {view_id}")

# The live network panel is a four-tile grid with animated indicators and a collapsible body.
tile_ids = (
    "network_physical_tile", "network_dns_tile",
    "network_awg_tile", "network_mtproto_tile",
)
for view_id in tile_ids:
    if view_id not in layout_ids:
        raise SystemExit(f"Live network tile missing: {view_id}")
for view_id in (
    "network_status_toggle", "network_status_content", "network_status_chevron",
    "network_physical_dot", "network_dns_dot", "network_awg_dot", "network_mtproto_dot",
):
    if view_id not in layout_ids:
        raise SystemExit(f"Network panel interaction/animation view missing: {view_id}")
for view_id in ("network_underlay_status", "network_ip_status", "network_dns_status", "network_awg_status", "network_mtproto_status"):
    if view_id not in layout_ids:
        raise SystemExit(f"Live network status view missing: {view_id}")
if "fun bindCollapse(root: View)" not in status_source or "content.animate()" not in status_source:
    raise SystemExit("Network panel expand/collapse animation is missing")
if "AlphaAnimation(0.35f, 1f)" not in status_source or "Animation.INFINITE" not in status_source:
    raise SystemExit("Network status indicator pulse animation is missing")
if "KszDashboardStatus.bindCollapse(binding.root)" not in source:
    raise SystemExit("Network panel collapse interaction is not wired from MainActivity")
if "KszDashboardStatus.stopAnimations(binding.root)" not in source:
    raise SystemExit("Network indicator animations must stop when MainActivity pauses")
if "а не подтверждение DoH или отсутствия утечек" not in layout.read_text(encoding="utf-8"):
    raise SystemExit("Dashboard must distinguish physical DNS settings from DoH/leak verification")
for token in (
    "io.github.dovecoteescapee.byedpi.R",
    "import android.os.Build", "Build.VERSION.SDK_INT",
    "ConnectivityManager", "allNetworks", "TRANSPORT_VPN",
    "NET_CAPABILITY_VALIDATED", "getLinkProperties", "Inet4Address",
    "Inet6Address", "link?.dnsServers", "DNS физической сети:", "AmneziaWgController.isRunning",
    "ksz_mtproto_proxy_state", "ksz_mtproto_proxy_running",
    '"READY"', '"DEGRADED"', '"RECOVERING"', '"ROUTE_ERROR"', '"STOPPED"',
):
    if token not in status_source:
        raise SystemExit(f"Live dashboard status source missing required signal: {token}")
if "KszDashboardStatus.refresh(this, binding.root)" not in source:
    raise SystemExit("Live dashboard status is not refreshed from MainActivity")

# Network facts must refresh on network changes, and observers must be lifecycle-bounded.
for token in (
    "fun observe(context: Context, root: View)",
    "registerNetworkCallback(request, callback)",
    "onAvailable(network:", "onLost(network:",
    "onCapabilitiesChanged(", "onLinkPropertiesChanged(",
    "fun stop(context: Context, callback:",
    "unregisterNetworkCallback(callback)",
):
    if token not in status_source:
        raise SystemExit(f"Live network observer contract missing: {token}")
for token in (
    "KszDashboardStatus.observe(this, binding.root)",
    "KszDashboardStatus.stop(this, it)",
    "kszDashboardNetworkCallback = null",
):
    if token not in source:
        raise SystemExit(f"Dashboard network observer lifecycle missing: {token}")

# The branded header must use the original, accessible Cyber Cat vector mascot.
mascot_views = [
    node for node in root.iter()
    if node.tag.endswith("ImageView")
    and node.attrib.get("{http://schemas.android.com/apk/res/android}src") == "@drawable/ksz_cyber_cat_idle"
]
if len(mascot_views) != 1:
    raise SystemExit("Dashboard must show exactly one Cyber Cat mascot image")
if mascot_views[0].attrib.get("{http://schemas.android.com/apk/res/android}contentDescription") != "Cyber Cat — маскот KSZ":
    raise SystemExit("Cyber Cat mascot must have an accessible content description")
try:
    mascot_root = ET.parse(mascot).getroot()
except ET.ParseError as exc:
    raise SystemExit(f"Cyber Cat vector drawable is invalid: {exc}")
if mascot_root.tag != "vector" or len(list(mascot_root)) < 3:
    raise SystemExit("Cyber Cat vector drawable is incomplete")

for state_name in mascot_states:
    state_drawable = layout.parent.parent / "drawable" / f"ksz_cyber_cat_{state_name}.xml"
    if not state_drawable.is_file():
        raise SystemExit(f"Cyber Cat {state_name} expression drawable is missing")
    try:
        state_root = ET.parse(state_drawable).getroot()
    except ET.ParseError as exc:
        raise SystemExit(f"Cyber Cat {state_name} drawable is invalid: {exc}")
    if state_root.tag != "vector":
        raise SystemExit(f"Cyber Cat {state_name} drawable must be a vector")
for token in (
    "R.id.ksz_cyber_cat_mascot",
    "ksz_cyber_cat_connecting", "ksz_cyber_cat_protected",
    "ksz_cyber_cat_degraded", "ksz_cyber_cat_error",
    'state == "FAILED"', 'state == "ROUTE_ERROR"',
    'state == "STARTING"', 'state == "READY"',
    "mascot.contentDescription",
):
    if token not in status_source:
        raise SystemExit(f"Cyber Cat live state mapping missing: {token}")

# Accessibility contract: headings and changing connection state are announced semantically.
views = {
    node.attrib.get(android_id, "").rsplit("/", 1)[-1]: node
    for node in root.iter()
    if node.attrib.get(android_id)
}
status_view = views.get("status_text")
if status_view is None or status_view.attrib.get("{http://schemas.android.com/apk/res/android}accessibilityLiveRegion") != "polite":
    raise SystemExit("Connection status must be exposed as a polite accessibility live region")
heading_nodes = [
    node for node in root.iter()
    if node.attrib.get("{http://schemas.android.com/apk/res/android}accessibilityHeading") == "true"
    and node.attrib.get("{http://schemas.android.com/apk/res/android}text", "").strip()
]
if len(heading_nodes) < 3:
    raise SystemExit("Dashboard section titles must be exposed as accessibility headings")
for node in root.iter():
    if node.tag.endswith("MaterialButton"):
        height = node.attrib.get("{http://schemas.android.com/apk/res/android}layout_height", "")
        label = node.attrib.get("{http://schemas.android.com/apk/res/android}text", "").strip()
        match = re.fullmatch(r"([0-9]+)dp", height)
        if not match or int(match.group(1)) < 48:
            raise SystemExit(f"Dashboard button touch target must be at least 48dp, got {height!r}")
        if not label:
            raise SystemExit("Dashboard button is missing an accessible visible text label")

print(
    "KSZ premium UI contract OK: "
    f"{len(layout_ids)} XML IDs, {len(binding_refs)} ViewBinding references, "
    f"{len(required_handlers)} click handlers, menu lifecycle and motion verified"
)
