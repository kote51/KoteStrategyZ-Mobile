#!/usr/bin/env python3
"""Require an explicit ADR reference for each architecture-sensitive commit."""
from __future__ import annotations

import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ADR_DIR = ROOT / "docs" / "adr"
ADR_REF = re.compile(r"\bADR-(\d{4})\b")
EXEMPTION = re.compile(r"^ADR-EXEMPTION:\s*(.{20,})$", re.MULTILINE | re.IGNORECASE)
CODE_SUFFIXES = {".kt", ".java", ".go", ".c", ".h", ".cpp", ".hpp", ".rs", ".py", ".gradle", ".kts"}
ARCH_KEYWORDS = re.compile(
    r"(?:tun|vpn|awg|route|routing|dns|doh|geo(?:ip|site)?|network|mtproto|proxy|"
    r"packet|lifecycle|recovery|security|diagnostic|bypass|classifier|underlay)",
    re.IGNORECASE,
)


def is_architecture_sensitive(path: str) -> bool:
    p = Path(path)
    if path.startswith(("docs/adr/", ".github/")) or p.suffix.lower() not in CODE_SUFFIXES:
        return False
    return bool(ARCH_KEYWORDS.search(path))


def validate_commit(message: str, changed_paths: list[str], adr_numbers: set[str]) -> list[str]:
    sensitive = [p for p in changed_paths if is_architecture_sensitive(p)]
    if not sensitive:
        return []
    refs = set(ADR_REF.findall(message))
    unknown = sorted(refs - adr_numbers)
    if unknown:
        return [f"references missing ADR file(s): {', '.join('ADR-' + n for n in unknown)}"]
    if refs:
        return []
    if EXEMPTION.search(message):
        return []
    return [
        "architecture-sensitive files changed without an ADR reference or justified exemption",
        "changed: " + ", ".join(sensitive),
        "add a commit-message line such as 'ADR: ADR-0001' or "
        "'ADR-EXEMPTION: <specific reason of at least 20 characters>'",
    ]


def git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).strip()


def main() -> int:
    if len(sys.argv) != 3:
        print("usage: test_adr_change_policy.py BASE_SHA HEAD_SHA", file=sys.stderr)
        return 2
    base, head = sys.argv[1:]
    adr_numbers = {p.name[:4] for p in ADR_DIR.glob("[0-9][0-9][0-9][0-9]-*.md") if p.name != "0000-template.md"}
    failures = []
    commits = git("rev-list", "--reverse", f"{base}..{head}").splitlines()
    for commit in commits:
        message = git("show", "-s", "--format=%B", commit)
        paths = git("diff-tree", "--no-commit-id", "--name-only", "-r", commit).splitlines()
        errors = validate_commit(message, paths, adr_numbers)
        if errors:
            failures.append((commit[:12], errors))
    if failures:
        for commit, errors in failures:
            print(f"ADR policy: FAIL in commit {commit}")
            for error in errors:
                print(f"  - {error}")
        return 1
    print(f"ADR change policy: OK ({len(commits)} commit(s) inspected)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
