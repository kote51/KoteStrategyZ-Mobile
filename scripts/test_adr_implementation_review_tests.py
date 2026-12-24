#!/usr/bin/env python3
"""Unit tests for ADR implementation review register validation."""
import importlib.util
import tempfile
import unittest
from pathlib import Path

path = Path(__file__).with_name("test_adr_implementation_review.py")
spec = importlib.util.spec_from_file_location("adr_review", path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class AdrImplementationReviewTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        (self.root / "docs/adr").mkdir(parents=True)
        (self.root / "core").mkdir()
        (self.root / "tests").mkdir()
        (self.root / "core/source.kt").write_text("source")
        (self.root / "tests/source_test.kt").write_text("test")
        self.row = (
            "| ADR-0001 | PARTIAL | 0123456789abcdef0123456789abcdef01234567 | "
            "[source](../../core/source.kt) | [test](../../tests/source_test.kt) | "
            "Device acceptance remains open. |"
        )

    def tearDown(self):
        self.temp.cleanup()

    def test_complete_register_row_is_accepted(self):
        self.assertEqual(module.validate(self.row, {"0001"}, self.root), [])

    def test_missing_adr_entry_fails(self):
        self.assertTrue(module.validate("", {"0001"}, self.root))

    def test_invalid_commit_sha_fails(self):
        row = self.row.replace("0123456789abcdef0123456789abcdef01234567", "shortsha")
        errors = module.validate(row, {"0001"}, self.root)
        self.assertTrue(any("full 40-character" in error for error in errors))

    def test_missing_test_evidence_fails(self):
        row = self.row.replace("[test](../../tests/source_test.kt)", "none")
        errors = module.validate(row, {"0001"}, self.root)
        self.assertTrue(any("tests evidence" in error for error in errors))

    def test_broken_evidence_link_fails(self):
        row = self.row.replace("../../core/source.kt", "../../missing.kt")
        errors = module.validate(row, {"0001"}, self.root)
        self.assertTrue(any("broken" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
