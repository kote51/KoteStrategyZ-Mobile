#!/usr/bin/env python3
"""Unit tests for structured KSZ release metadata generation."""
import hashlib
import tempfile
import unittest
from pathlib import Path

from write_release_metadata import build_metadata


class ReleaseMetadataTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        self.apk = self.root / "ksz.apk"
        self.apk.write_bytes(b"fake-apk-payload")
        self.source = self.root / "source.tar.gz"
        self.source.write_bytes(b"fake-source-payload")
        self.kwargs = dict(
            apk=self.apk,
            source_archive=self.source,
            tag="v0.7.1-preview",
            version_name="0.7.1",
            version_code=54,
            source_commit="a" * 40,
            workflow_run_id=123456,
            workflow_run_attempt=2,
            certificate_sha256="b" * 64,
            package_name="com.kotestrategyz.mobile",
        )

    def tearDown(self):
        self.temp.cleanup()

    def test_metadata_contains_traceability_and_verified_digests(self):
        result = build_metadata(**self.kwargs)
        self.assertEqual(result["release"]["versionCode"], 54)
        self.assertEqual(result["source"]["commit"], "a" * 40)
        self.assertEqual(result["workflow"]["runId"], 123456)
        self.assertEqual(result["apk"]["sha256"], hashlib.sha256(self.apk.read_bytes()).hexdigest())
        self.assertEqual(result["source"]["archive"]["sha256"], hashlib.sha256(self.source.read_bytes()).hexdigest())
        self.assertEqual(result["apk"]["signingCertificateSha256"], "b" * 64)

    def test_rejects_tag_version_mismatch(self):
        values = dict(self.kwargs, tag="v0.7.2-preview")
        with self.assertRaisesRegex(ValueError, "RELEASE_TAG_VERSION_MISMATCH"):
            build_metadata(**values)

    def test_rejects_malformed_certificate_digest(self):
        values = dict(self.kwargs, certificate_sha256="not-a-digest")
        with self.assertRaisesRegex(ValueError, "INVALID_SIGNING_CERTIFICATE_DIGEST"):
            build_metadata(**values)

    def test_rejects_malformed_source_commit(self):
        values = dict(self.kwargs, source_commit="deadbeef")
        with self.assertRaisesRegex(ValueError, "INVALID_SOURCE_COMMIT"):
            build_metadata(**values)

    def test_rejects_missing_release_asset(self):
        values = dict(self.kwargs, apk=self.root / "missing.apk")
        with self.assertRaisesRegex(ValueError, "RELEASE_ASSET_MISSING"):
            build_metadata(**values)


if __name__ == "__main__":
    unittest.main()
