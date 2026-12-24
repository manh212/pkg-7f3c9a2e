import os
import sys
from pathlib import Path
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import vps_ci


class PublicationBranchTests(unittest.TestCase):
    def test_non_main_never_requests_oidc_or_readiness(self):
        for ref in ("refs/heads/kich-hoat",
                    "refs/heads/master", "refs/pull/1/merge", "refs/tags/main", ""):
            with self.subTest(ref=ref), patch.dict(os.environ, {"GITHUB_REF": ref}, clear=True), \
                    patch.object(vps_ci.OPENER, "open") as connect:
                self.assertFalse(vps_ci.ready())
                with self.assertRaisesRegex(ValueError, "requires main"):
                    vps_ci.token()
                connect.assert_not_called()

    def test_main_can_request_oidc_with_correct_audience(self):
        for ref in ("refs/heads/main", "refs/heads/beta"):
            env = {"GITHUB_REF": ref,
                   "ACTIONS_ID_TOKEN_REQUEST_URL": "https://oidc.example.test/token",
                   "ACTIONS_ID_TOKEN_REQUEST_TOKEN": "test-token"}
            with self.subTest(ref=ref), patch.dict(os.environ, env, clear=True), \
                    patch.object(vps_ci.OPENER, "open") as connect:
                connect.return_value.__enter__.return_value.read.return_value = b'{"value":"test-result"}'
                self.assertEqual(vps_ci.token(), "test-result")
                req = connect.call_args.args[0]
                self.assertEqual(req.full_url, "https://oidc.example.test/token?audience="
                                 "https%3A%2F%2F103.161.173.225%2Fapi%2Fv1%2Fpublish")


if __name__ == "__main__":
    unittest.main()
