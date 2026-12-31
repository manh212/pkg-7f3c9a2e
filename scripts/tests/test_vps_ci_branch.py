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

    def test_scheduled_main_never_requests_oidc_or_readiness(self):
        env = {"GITHUB_REF": "refs/heads/main", "GITHUB_EVENT_NAME": "schedule"}
        with patch.dict(os.environ, env, clear=True), patch.object(vps_ci.OPENER, "open") as connect:
            self.assertFalse(vps_ci.ready())
            self.assertEqual("", vps_ci.baseline())
            with self.assertRaisesRegex(ValueError, "Scheduled validation"):
                vps_ci.token()
            connect.assert_not_called()

    def test_publication_baseline_is_isolated_per_channel(self):
        state = {"host": {"source_commit": "a" * 40, "version": 10},
                 "host_beta": {"source_commit": "b" * 40, "version": 9}}
        for branch, expected in (("main", "host"), ("beta", "host_beta")):
            with self.subTest(branch=branch), patch.dict(os.environ, {"GITHUB_REF": "refs/heads/" + branch}), \
                    patch.object(vps_ci, "read_json", return_value=state) as read:
                record = state[expected]
                self.assertEqual(vps_ci.baseline(), f"Development build {record['version']} ({record['source_commit']})")
                read.assert_called_once_with("/state")
        with patch.dict(os.environ, {"GITHUB_REF": "refs/heads/beta"}), \
                patch.object(vps_ci, "read_json", return_value={"host": state["host"]}):
            self.assertEqual(vps_ci.baseline(), "")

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
