#!/usr/bin/env python3
"""Unit tests for ADR evidence refresh enforcement."""
from pathlib import Path
import tempfile
import unittest

from test_adr_implementation_review_policy import REGISTER, evaluate

BASE = """| ADR-0001 | PARTIAL | aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa | [code](../../src/owner.kt) | [test](../../tests/owner_test.kt) | gap |
"""
HEAD = """| ADR-0001 | PARTIAL | bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb | [code](../../src/owner.kt) | [test](../../tests/owner_test.kt) | gap |
"""


class ReviewPolicyTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)
        (self.root / "docs/adr").mkdir(parents=True)
        (self.root / "src").mkdir()
        (self.root / "tests").mkdir()
        (self.root / "src/owner.kt").write_text("code")
        (self.root / "tests/owner_test.kt").write_text("test")

    def tearDown(self):
        self.temp.cleanup()

    def test_requires_register_when_evidence_changes(self):
        errors = evaluate(BASE, BASE, {"src/owner.kt"}, set(), self.root)
        self.assertTrue(any(REGISTER in e for e in errors))

    def test_requires_new_review_sha(self):
        errors = evaluate(BASE, BASE, {REGISTER, "src/owner.kt"}, set(), self.root)
        self.assertTrue(any("not refreshed" in e for e in errors))

    def test_refreshed_sha_must_be_in_range(self):
        errors = evaluate(BASE, HEAD, {REGISTER, "src/owner.kt"}, set(), self.root)
        self.assertTrue(any("in the reviewed" in e for e in errors))

    def test_accepts_refreshed_review(self):
        errors = evaluate(BASE, HEAD, {REGISTER, "src/owner.kt"}, {"b" * 40}, self.root)
        self.assertEqual(errors, [])

    def test_unrelated_change_does_not_require_review(self):
        errors = evaluate(BASE, BASE, {"README.md"}, set(), self.root)
        self.assertEqual(errors, [])


if __name__ == "__main__":
    unittest.main()
