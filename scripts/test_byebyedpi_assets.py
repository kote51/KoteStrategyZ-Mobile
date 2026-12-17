#!/usr/bin/env python3
"""Verify the imported ByeByeDPI strategy catalog and host-test assets."""
from pathlib import Path
import sys

if len(sys.argv) != 3:
    raise SystemExit("usage: test_byebyedpi_assets.py <upstream-checkout> <generated-engine>")
root = Path(sys.argv[1])
generated = Path(sys.argv[2])
assets = root / "app/src/main/assets"
catalog = assets / "proxytest_strategies.list"
sites = sorted(assets.glob("proxytest_*.sites"))
assert catalog.is_file() and catalog.stat().st_size > 0
assert len(sites) >= 5, f"expected upstream host test lists, found {len(sites)}"
lines = [line.strip() for line in catalog.read_text(encoding="utf-8").splitlines() if line.strip()]
assert len(lines) >= 20, f"strategy catalog unexpectedly small: {len(lines)}"
assert all(not line.startswith("#") for line in lines), "unexpected comment syntax in strategy catalog"
print(f"Verified upstream strategy catalog: {len(lines)} profiles")
print(f"Verified upstream host-test lists: {len(sites)} files")

generated_assets = generated / "app/src/main/assets"
assert (generated_assets / "ksz-bye-bye-dpi-strategies.list").read_bytes() == catalog.read_bytes()
staged_sites = sorted((generated_assets / "ksz-upstream-proxytest").glob("proxytest_*.sites"))
assert len(staged_sites) == len(sites), "not all upstream site lists were staged"
license_file = generated / "LICENSES/ROMANVHT-BYEBYEDPI-GPL-3.0.txt"
notice_file = generated / "LICENSES/ROMANVHT-BYEBYEDPI-NOTICE.txt"
assert license_file.is_file() and license_file.stat().st_size > 1000
assert notice_file.is_file() and "0815998d9ed00b9a4e44fde3642a7110b166d8fe" in notice_file.read_text(encoding="utf-8")
print("Verified generated asset copies and GPL-3.0 attribution.")
