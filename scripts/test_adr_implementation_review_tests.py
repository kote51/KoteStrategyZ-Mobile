#!/usr/bin/env python3
"""Unit tests for ADR implementation review register validation."""
import importlib.util
import unittest
from pathlib import Path

path = Path(__file__).with_name("test_adr_implementation_review.py")
spec = importlib.util.spec_from_file_location("adr_review", path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class AdrImplementationReviewTests(unittest.TestCase):
    def test_complete_register_row_is_accepted(self):
        row = (
            "| ADR-0001 | PARTIAL | 0123456789abcdef0123456789abcdef01234567 | "
            "[source](../../core/source.kt) | [test](../../core/source_test.kt) | "
            "Device acceptance remains open. |"
        )
        self.assertEqual(module.validate(row, {"0001"}), [])

    def test_missing_adr_entry_fails(self):
        self.assertTrue(module.validate("", {"0001"}))

    def test_invalid_commit_sha_fails(self):
        row = (
            "| ADR-0001 | PARTIAL | shortsha | [source](../../core/source.kt) | "
            "[test](../../core/source_test.kt) | Device acceptance remains open. |"
        )
        errors = module.validate(row, {"0001"})
        self.assertTrue(any("full 40-character" in error for error in errors))

    def test_missing_test_evidence_fails(self):
        row = (
            "| ADR-0001 | PARTIAL | 0123456789abcdef0123456789abcdef01234567 | "
            "[source](../../core/source.kt) | none | Device acceptance remains open. |"
        )
        errors = module.validate(row, {"0001"})
        self.assertTrue(any("test evidence" in error for error in errors))

    def test_broken_evidence_link_fails(self):
        row = (
            "| ADR-0001 | PARTIAL | 0123456789abcdef0123456789abcdef01234567 | "
            "[source](../../missing.kt) | [test](../../missing_test.kt) | "
            "Device acceptance remains open. |"
        )
        errors = module.validate(row, {"0001"})
        self.assertTrue(any("broken" in error for error in errors))


if __name__ == "__main__":
    unittest.main()
