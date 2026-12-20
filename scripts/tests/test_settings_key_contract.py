import io
import os
import sys
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import check_settings_key_contract as contract


class SettingsKeyContractTests(unittest.TestCase):
    def _run_with_keys(self, reachable, expected_lines):
        with tempfile.NamedTemporaryFile("w", encoding="utf-8", delete=False) as handle:
            handle.write("\n".join(expected_lines) + "\n")
            expected_path = handle.name
        try:
            buf = io.StringIO()
            with mock.patch.object(contract, "EXPECTED_PATH", expected_path), \
                 mock.patch.object(contract, "reachable_keys", return_value=set(reachable)), \
                 mock.patch.object(sys, "argv", ["check_settings_key_contract.py"]), \
                 redirect_stdout(buf):
                rc = contract.main()
            return rc, buf.getvalue()
        finally:
            os.unlink(expected_path)

    def test_exact_match_passes(self):
        rc, out = self._run_with_keys({"pref_a", "pref_b"}, ["pref_a", "pref_b"])
        self.assertEqual(rc, 0)
        self.assertIn("settings key contract OK", out)

    def test_undeclared_extra_key_fails(self):
        rc, out = self._run_with_keys({"pref_a", "pref_b", "pref_new"}, ["pref_a", "pref_b"])
        self.assertEqual(rc, 1)
        self.assertIn("UNDECLARED in contract list: pref_new", out)

    def test_missing_key_fails(self):
        rc, out = self._run_with_keys({"pref_a"}, ["pref_a", "pref_b"])
        self.assertEqual(rc, 1)
        self.assertIn("MISSING from the settings tree: pref_b", out)

    def test_forbidden_resurrected_key_fails(self):
        forbidden = next(iter(contract.FORBIDDEN_KEYS))
        rc, out = self._run_with_keys({"pref_a", forbidden}, ["pref_a", forbidden])
        self.assertEqual(rc, 1)
        self.assertIn("DELETED item reachable again", out)


if __name__ == "__main__":
    unittest.main()
