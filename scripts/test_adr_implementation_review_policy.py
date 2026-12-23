#!/usr/bin/env python3
"""Require ADR evidence rows to be refreshed when linked implementation/tests change."""
from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REGISTER = "docs/adr/IMPLEMENTATION_REVIEW.md"
ROW = re.compile(r"^\| (ADR-\d{4}) \| (NOT_REVIEWED|PARTIAL|VERIFIED) \| ([^|]+?) \| (.+?) \| (.+?) \| (.+?) \|$", re.MULTILINE)
LINK = re.compile(r"\[[^\]]+\]\(([^)]+)\)")


def parse_rows(content: str) -> dict[str, dict[str, str]]:
    return {
        m.group(1): {"status": m.group(2), "sha": m.group(3).strip(),
                     "code": m.group(4), "tests": m.group(5), "gaps": m.group(6)}
        for m in ROW.finditer(content)
    }


def evidence_paths(row: dict[str, str], root: Path) -> set[str]:
    paths = set()
    for column in ("code", "tests"):
        for target in LINK.findall(row[column]):
            if target.startswith(("https://", "http://", "#")):
                continue
            resolved = (root / "docs" / "adr" / target.split("#", 1)[0]).resolve()
            try:
                paths.add(resolved.relative_to(root.resolve()).as_posix())
            except ValueError:
                continue
    return paths


def evaluate(base_register: str, head_register: str, changed_paths: set[str],
             range_commits: set[str], root: Path = ROOT) -> list[str]:
    before, after = parse_rows(base_register), parse_rows(head_register)
    errors = []
    if REGISTER not in changed_paths:
        for adr, row in after.items():
            touched = evidence_paths(row, root) & changed_paths
            if touched:
                errors.append(f"{adr}: linked evidence changed ({', '.join(sorted(touched))}) but {REGISTER} was not updated")
        return errors

    for adr, row in after.items():
        touched = evidence_paths(row, root) & changed_paths
        if not touched:
            continue
        old_sha = before.get(adr, {}).get("sha")
        if row["sha"] == old_sha:
            errors.append(f"{adr}: linked evidence changed but reviewed source commit was not refreshed")
        elif row["sha"] not in range_commits:
            errors.append(f"{adr}: refreshed source SHA must identify a commit in the reviewed push/PR range")
    return errors


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()


def main() -> int:
    if len(sys.argv) != 3:
        print("usage: test_adr_implementation_review_policy.py BASE_SHA HEAD_SHA", file=sys.stderr)
        return 2
    base, head = sys.argv[1:]
    try:
        changed = set(filter(None, git("diff", "--name-only", base, head).splitlines()))
        commits = set(filter(None, git("rev-list", f"{base}..{head}").splitlines()))
        # The reviewed push/PR range always includes its head. Keep this explicit
        # for force-push recovery paths where the before-SHA is unreachable.
        commits.add(git("rev-parse", f"{head}^{{commit}}"))
        before = git("show", f"{base}:{REGISTER}")
        after = (ROOT / REGISTER).read_text(encoding="utf-8")
    except subprocess.CalledProcessError as exc:
        print(f"ADR implementation review policy: unable to inspect commit range: {exc}", file=sys.stderr)
        return 2
    errors = evaluate(before, after, changed, commits)
    if errors:
        for error in errors:
            print("ADR implementation review policy: ERROR: " + error, file=sys.stderr)
        return 1
    print("ADR implementation review policy: OK")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
