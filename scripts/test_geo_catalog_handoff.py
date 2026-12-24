#!/usr/bin/env python3
"""Guard the verified Geo catalog handoff across every AWG Device lifecycle."""
# ADR: ADR-0002 — verified catalog state follows the active AWG Device lifecycle.
from pathlib import Path

root = Path(__file__).resolve().parents[1]
controller = (root / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text(encoding="utf-8")

assert "private fun applyVerifiedGeoCatalog(context: Context, activeBackend: GoBackend)" in controller
assert "GeoCatalogRuntime.repository(context.applicationContext).currentVerified()" in controller
assert "activeBackend.replaceLiveCatalogSnapshot(tunnel, String(envelope, Charsets.US_ASCII))" in controller
assert "fun installSignedGeoCatalog(" in controller
assert "repository.install(payloadBytes, detachedSignature)" in controller
assert "geo_catalog_verified_and_persisted" in controller
assert "geo_catalog_update_rejected" in controller

connect = controller.split("fun connect(context: Context, configText: String)", 1)[1].split(
    "fun replaceConfigForTransaction", 1
)[0]
replace = controller.split("fun replaceConfigForTransaction", 1)[1].split(
    "fun refreshDependentRoutesAfterVerifiedConfig", 1
)[0]

assert "applyVerifiedGeoCatalog(context.applicationContext, activeBackend)" in connect, (
    "Initial AWG Device must receive the verified persisted Geo catalog"
)
assert "applyVerifiedGeoCatalog(context.applicationContext, activeBackend)" in replace, (
    "Replacement AWG Device must receive the verified persisted Geo catalog"
)
assert replace.index("activeBackend.setState(tunnel, Tunnel.State.UP, parsed)") < replace.index(
    "applyVerifiedGeoCatalog(context.applicationContext, activeBackend)"
), "Catalog handoff must happen only after the replacement Device is UP"

print("Verified Geo catalog handoff is wired for initial connect and transactional Device replacement.")
