#!/usr/bin/env python3
"""Validate the ADR implementation review register and its evidence links."""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ADR_DIR = ROOT / "docs" / "adr"
REGISTER = ADR_DIR / "IMPLEMENTATION_REVIEW.md"
STATUSES = {"NOT_REVIEWED", "PARTIAL", "VERIFIED"}
ROW = re.compile(r"^\| (ADR-\d{4}) \| (NOT_REVIEWED|PARTIAL|VERIFIED) \| ([^|]+?) \| (.+?) \| (.+?) \| (.+?) \|$", re.MULTILINE)
LINK = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


def parse_register(content: str):
    rows = {}
    for match in ROW.finditer(content):
        adr, status, reviewed_sha, code, tests, gaps = match.groups()
        rows[adr] = {
            "status": status,
            "sha": reviewed_sha,
            "code": code,
            "tests": tests,
            "gaps": gaps,
        }
    return rows


def validate(content: str, adr_numbers: set[str], root: Path = ROOT) -> list[str]:
    errors = []
    rows = parse_register(content)
    expected = {"ADR-" + n for n in adr_numbers}
    if set(rows) != expected:
        errors.append(
            "register/ADR mismatch; missing=" + repr(sorted(expected - set(rows))) +
            ", stale=" + repr(sorted(set(rows) - expected))
        )
    for adr, row in rows.items():
        if not re.fullmatch(r"[0-9a-f]{40}", row["sha"]):
            errors.append(f"{adr}: reviewed source baseline must be a full 40-character commit SHA")
        if not row["gaps"].strip():
            errors.append(f"{adr}: open verification / decision impact must not be empty")
        for column in ("code", "tests"):
            targets = LINK.findall(row[column])
            if not targets:
                errors.append(f"{adr}: {column} evidence must contain at least one local link")
                continue
            for target in targets:
                if target.startswith(("https://", "http://", "#")):
                    errors.append(f"{adr}: {column} evidence must use repository-local links: {target}")
                    continue
                resolved = (root / "docs" / "adr" / target.split("#", 1)[0]).resolve()
                if not resolved.is_relative_to(root.resolve()) or not resolved.is_file():
                    errors.append(f"{adr}: broken or out-of-repository evidence link: {target}")
    return errors


def main() -> int:
    if not REGISTER.is_file():
        print("ADR implementation review: missing docs/adr/IMPLEMENTATION_REVIEW.md", file=sys.stderr)
        return 1
    numbers = {
        path.name[:4]
        for path in ADR_DIR.glob("[0-9][0-9][0-9][0-9]-*.md")
        if path.name != "0000-template.md"
    }
    errors = validate(REGISTER.read_text(encoding="utf-8"), numbers)
    if errors:
        for error in errors:
            print("ADR implementation review: ERROR: " + error, file=sys.stderr)
        return 1
    rows = parse_register(REGISTER.read_text(encoding="utf-8"))
    counts = {status: sum(row["status"] == status for row in rows.values()) for status in STATUSES}
    print(
        "ADR implementation review: OK "
        f"({len(rows)} ADRs; partial={counts['PARTIAL']}; verified={counts['VERIFIED']})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
