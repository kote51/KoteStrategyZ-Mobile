#!/usr/bin/env python3
"""Unit tests for the ADR change policy."""
import importlib.util
import unittest
from pathlib import Path

path = Path(__file__).with_name("test_adr_change_policy.py")
spec = importlib.util.spec_from_file_location("adr_policy", path)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class AdrChangePolicyTests(unittest.TestCase):
    def test_ui_only_change_does_not_require_adr(self):
        self.assertEqual(module.validate_commit("Tweak button spacing", ["ui/theme/colors.xml"], {"0001"}), [])

    def test_architecture_change_requires_adr(self):
        errors = module.validate_commit("Update DNS resolver", ["core/DnsRoutePolicy.kt"], {"0003"})
        self.assertTrue(any("without an ADR reference" in e for e in errors))

    def test_existing_adr_reference_passes(self):
        self.assertEqual(module.validate_commit("Fix route handover\n\nADR: ADR-0004", ["core/NetworkHandover.kt"], {"0004"}), [])

    def test_mtproto_proxy_change_references_local_relay_adr(self):
        message = "Bound MTProto proxy admission\n\nADR: ADR-0008"
        changed = ["android-adapter/src/main/kotlin/com/kotestrategyz/android/MtProtoProxyServer.kt"]
        self.assertEqual(module.validate_commit(message, changed, {"0008"}), [])

    def test_unknown_adr_reference_fails(self):
        errors = module.validate_commit("Change TUN\n\nADR: ADR-9999", ["core/TunOwner.kt"], {"0001"})
        self.assertTrue(any("missing ADR" in e for e in errors))

    def test_specific_exemption_passes(self):
        msg = "Change DNS test fixture\n\nADR-EXEMPTION: Test-only fixture change with no runtime architecture impact."
        self.assertEqual(module.validate_commit(msg, ["core/DnsFixture.py"], {"0003"}), [])

    def test_adr_documents_do_not_trigger_policy(self):
        self.assertEqual(module.validate_commit("Update decision record", ["docs/adr/0007-new.md"], {"0001"}), [])


if __name__ == "__main__":
    unittest.main()
