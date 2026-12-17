#!/usr/bin/env python3
"""Verify the imported ByeByeDPI strategy catalog and host-test assets."""
from pathlib import Path
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: test_byebyedpi_assets.py <upstream-checkout>")
root = Path(sys.argv[1])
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
