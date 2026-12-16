#!/usr/bin/env python3
"""Validate the ADR directory, index, metadata, numbering, and local Markdown links."""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ADR_DIR = ROOT / "docs" / "adr"
README = ADR_DIR / "README.md"
TEMPLATE = ADR_DIR / "0000-template.md"
VALID_STATUSES = {"Proposed", "Accepted", "Rejected", "Superseded", "Deprecated"}
REQUIRED_FIELDS = ("Status", "Date", "Owners", "Related roadmap items", "Supersedes", "Superseded by")
ENTRY_RE = re.compile(
    r"^- \[ADR-(\d{4}): ([^\]]+)\]\(([^)]+\.md)\) — (Proposed|Accepted|Rejected|Superseded|Deprecated)\.$",
    re.MULTILINE,
)
LINK_RE = re.compile(r"(?<!!)\[[^\]]+\]\(([^)]+)\)")


def fail(message: str) -> None:
    print(f"ADR validation: ERROR: {message}", file=sys.stderr)
    raise SystemExit(1)


if not ADR_DIR.is_dir() or not README.is_file() or not TEMPLATE.is_file():
    fail("docs/adr must contain README.md and 0000-template.md")

readme = README.read_text(encoding="utf-8")
template = TEMPLATE.read_text(encoding="utf-8")
for marker in ("<Short decision title>", "YYYY-MM-DD", "<What problem", "<State the decision"):
    if marker not in template:
        fail(f"ADR template lost required placeholder: {marker}")

entries = ENTRY_RE.findall(readme)
if not entries:
    fail("README index contains no valid ADR entries")

indexed = {}
for number, title, filename, status in entries:
    if number in indexed:
        fail(f"duplicate ADR index number: {number}")
    if filename in {".", ".."} or "/" in filename or "\\" in filename:
        fail(f"index entry must reference a file in docs/adr: {filename}")
    indexed[number] = (title, filename, status)

adr_files = sorted(
    p for p in ADR_DIR.glob("[0-9][0-9][0-9][0-9]-*.md")
    if p.name != TEMPLATE.name
)
actual_by_number = {}
for path in adr_files:
    number = path.name[:4]
    if number == "0000":
        fail("0000 is reserved for the template")
    if number in actual_by_number:
        fail(f"duplicate ADR number in filenames: {number}")
    actual_by_number[number] = path

if set(indexed) != set(actual_by_number):
    missing = sorted(set(actual_by_number) - set(indexed))
    stale = sorted(set(indexed) - set(actual_by_number))
    fail(f"index/file mismatch; missing index entries={missing}, stale entries={stale}")

for number, path in sorted(actual_by_number.items()):
    title, filename, index_status = indexed[number]
    if filename != path.name:
        fail(f"ADR-{number} index filename {filename!r} does not match {path.name!r}")
    content = path.read_text(encoding="utf-8")
    heading = re.search(r"^# ADR-" + number + r": (.+)$", content, re.MULTILINE)
    if not heading:
        fail(f"{path.name} must start with '# ADR-{number}: <title>'")
    if heading.group(1).strip() != title.strip():
        fail(f"{path.name} title does not match README index")
    fields = {}
    for field in REQUIRED_FIELDS:
        match = re.search(r"^- \*\*" + re.escape(field) + r":\*\*\s*(.*?)\s*$", content, re.MULTILINE)
        if not match:
            fail(f"{path.name} missing metadata field: {field}")
        fields[field] = match.group(1)
    if fields["Status"] not in VALID_STATUSES:
        fail(f"{path.name} has invalid status: {fields['Status']}")
    if fields["Status"] != index_status:
        fail(f"{path.name} status {fields['Status']} disagrees with index status {index_status}")
    if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", fields["Date"]):
        fail(f"{path.name} Date must use YYYY-MM-DD")
    if not fields["Owners"] or fields["Owners"].startswith("<"):
        fail(f"{path.name} Owners must be populated")
    for section in ("Context", "Decision", "Alternatives considered", "Consequences", "Change history"):
        if not re.search(r"^## " + re.escape(section) + r"$", content, re.MULTILINE):
            fail(f"{path.name} missing section: {section}")
    for target in LINK_RE.findall(content):
        if target.startswith(("https://", "http://", "mailto:", "#")):
            continue
        target_path = (path.parent / target.split("#", 1)[0]).resolve()
        if not target_path.is_file():
            fail(f"{path.name} has broken local link: {target}")

for target in LINK_RE.findall(readme):
    if target.startswith(("https://", "http://", "mailto:", "#")):
        continue
    target_path = (README.parent / target.split("#", 1)[0]).resolve()
    if not target_path.is_file():
        fail(f"ADR README has broken local link: {target}")

print(f"ADR documentation validation: OK ({len(adr_files)} records, index and local links consistent)")
