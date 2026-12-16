#!/usr/bin/env python3
"""Static safety contract for the Android encrypted GeoIP catalog store."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
store = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AndroidGeoCatalogSnapshotStore.kt").read_text()
runtime = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/GeoCatalogRuntime.kt").read_text()
trust = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/GeoCatalogTrustAnchor.kt").read_text()
repository = (ROOT / "core/src/main/kotlin/com/kotestrategyz/core/GeoCatalogRepository.kt").read_text()
controller = (ROOT / "android-adapter/src/main/kotlin/com/kotestrategyz/android/AmneziaWgController.kt").read_text()
workflow = (ROOT / ".github/workflows/android-engine-apk.yml").read_text()

required_store = [
    "GeoCatalogSnapshotStore",
    "StoredGeoCatalog",
    'private const val TRANSFORMATION = "AES/GCM/NoPadding"',
    "Cipher.getInstance(TRANSFORMATION)",
    '"AndroidKeyStore"',
    ".setKeySize(256)",
    "GCMParameterSpec(TAG_BITS",
    "cipher.updateAAD(AAD)",
    '.toByteArray(Charsets.UTF_8)',
    "AtomicFile",
    "noBackupFilesDir",
    "startWrite()",
    "finishWrite(output)",
    "failWrite(output)",
    "MAX_PAYLOAD_BYTES = 16 * 1024 * 1024",
    "MAX_SIGNATURE_BYTES = 16 * 1024",
    "input.available() == 0",
    "GEO_STORE_TRAILING_DATA",
]
for token in required_store:
    if token not in store:
        raise SystemExit(f"Android Geo catalog store contract missing: {token}")

if "GeoCatalogTrustAnchor.publisherKey" not in runtime:
    raise SystemExit("Android catalog runtime does not use packaged publisher trust anchor")
if "AndroidGeoCatalogSnapshotStore(context.applicationContext)" not in runtime:
    raise SystemExit("Android catalog runtime does not use encrypted Android store")
if "return null" not in trust or "parseTrustedRsaPublicKey" not in trust:
    raise SystemExit("Missing/invalid packaged trust anchor must fail closed")

for token in (
    "fun currentVerified(): VerifiedGeoCatalog?",
    "verifyStoredSnapshot(stored)",
    "nativeEnvelope = verified.nativeEnvelope.copyOf()",
):
    if token not in repository:
        raise SystemExit(f"Verified Geo catalog repository API missing: {token}")

for token in (
    "GeoCatalogRuntime.repository(context.applicationContext).currentVerified()",
    "activeBackend.replaceLiveCatalogSnapshot(tunnel, String(envelope, Charsets.US_ASCII))",
    "geo_catalog_applied_to_tun",
    "NATIVE_REJECTED_",
    "applyVerifiedGeoCatalog(context.applicationContext, activeBackend)",
):
    if token not in controller:
        raise SystemExit(f"Active TUN Geo catalog handoff missing: {token}")

if "python3 scripts/test_geo_catalog_android_store.py" not in workflow:
    raise SystemExit("Android workflow does not execute Geo catalog Android storage contract")

print("Android encrypted GeoIP catalog storage contract: OK")
