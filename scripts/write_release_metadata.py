#!/usr/bin/env python3
"""Create deterministic, verifiable metadata for a signed KSZ Android release."""
from __future__ import annotations

import argparse
import hashlib
import json
import re
from pathlib import Path


HEX_64 = re.compile(r"^[0-9a-f]{64}$")
COMMIT = re.compile(r"^[0-9a-f]{40}$")
TAG = re.compile(r"^v([0-9]+\.[0-9]+\.[0-9]+)(?:-[A-Za-z0-9._-]+)?$")


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_metadata(*, apk: Path, source_archive: Path, tag: str,
                   version_name: str, version_code: int, source_commit: str,
                   workflow_run_id: int, workflow_run_attempt: int,
                   certificate_sha256: str, package_name: str) -> dict:
    match = TAG.fullmatch(tag)
    if not match or match.group(1) != version_name:
        raise ValueError("RELEASE_TAG_VERSION_MISMATCH")
    if version_code <= 0 or workflow_run_id <= 0 or workflow_run_attempt <= 0:
        raise ValueError("INVALID_BUILD_NUMBER")
    if not COMMIT.fullmatch(source_commit):
        raise ValueError("INVALID_SOURCE_COMMIT")
    certificate_sha256 = certificate_sha256.lower()
    if not HEX_64.fullmatch(certificate_sha256):
        raise ValueError("INVALID_SIGNING_CERTIFICATE_DIGEST")
    if not package_name or not re.fullmatch(r"[A-Za-z0-9_.]+", package_name):
        raise ValueError("INVALID_PACKAGE_NAME")
    if not apk.is_file() or not source_archive.is_file():
        raise ValueError("RELEASE_ASSET_MISSING")

    return {
        "schemaVersion": 1,
        "repository": "kote51/KoteStrategyZ-Mobile",
        "release": {
            "tag": tag,
            "versionName": version_name,
            "versionCode": version_code,
        },
        "source": {
            "commit": source_commit,
            "archive": {
                "fileName": source_archive.name,
                "sizeBytes": source_archive.stat().st_size,
                "sha256": sha256(source_archive),
            },
        },
        "workflow": {
            "runId": workflow_run_id,
            "runAttempt": workflow_run_attempt,
            "runUrl": f"https://github.com/kote51/KoteStrategyZ-Mobile/actions/runs/{workflow_run_id}",
        },
        "application": {
            "packageName": package_name,
            "signingCertificateSha256": certificate_sha256,
        },
        "apk": {
            "fileName": apk.name,
            "sizeBytes": apk.stat().st_size,
            "sha256": sha256(apk),
            "versionName": version_name,
            "versionCode": version_code,
            "packageName": package_name,
            "signingCertificateSha256": certificate_sha256,
        },
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--source-archive", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--version-name", required=True)
    parser.add_argument("--version-code", required=True, type=int)
    parser.add_argument("--source-commit", required=True)
    parser.add_argument("--workflow-run-id", required=True, type=int)
    parser.add_argument("--workflow-run-attempt", required=True, type=int)
    parser.add_argument("--certificate-sha256", required=True)
    parser.add_argument("--package-name", required=True)
    args = parser.parse_args()
    metadata = build_metadata(
        apk=args.apk,
        source_archive=args.source_archive,
        tag=args.tag,
        version_name=args.version_name,
        version_code=args.version_code,
        source_commit=args.source_commit,
        workflow_run_id=args.workflow_run_id,
        workflow_run_attempt=args.workflow_run_attempt,
        certificate_sha256=args.certificate_sha256,
        package_name=args.package_name,
    )
    args.output.write_text(
        json.dumps(metadata, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
