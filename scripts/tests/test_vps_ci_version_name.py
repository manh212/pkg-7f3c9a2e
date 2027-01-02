import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import vps_ci


class HostVersionPublicationTests(unittest.TestCase):
    def test_beta_sends_the_apk_version_name(self):
        apk = Path("meridian.apk")
        with patch.object(vps_ci, "batch") as send:
            vps_ci.publish_host_beta(apk, 100004420, 3, "2027.1-dev.1")
            role, files, metadata = send.call_args.args
            self.assertEqual("host_beta", role)
            self.assertEqual({"meridian-beta.apk": apk}, files)
            self.assertEqual("2027.1-dev.1", metadata["version_name"])
            self.assertEqual(100004420, metadata["version"])
            with self.assertRaises(ValueError):
                vps_ci.publish_host_beta(apk, 100004420, 3, "2027.1")
            self.assertEqual(1, send.call_count)

    def test_stable_sends_the_apk_version_name(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            apk = root / "meridian-phone-debug.apk"
            apk.write_bytes(b"apk")
            (root / "catalog-sha256.txt").write_text("a" * 64)
            commit = "b" * 40
            with ZipFile(root / "meridian-plugin-compatibility.zip", "w") as z:
                z.writestr("contract.json", json.dumps({
                    "apk_sha256": vps_ci.digest(apk),
                    "source_commit": commit,
                    "host_api": 3,
                }))
            with patch.dict(os.environ, GITHUB_SHA=commit), \
                    patch.object(vps_ci, "previous_published_commit", return_value="c" * 40) as previous, \
                    patch.object(vps_ci, "collect_stable_release_inputs", return_value=(
                        [{"id": "new", "text": "Sửa lỗi"}],
                        ["Title: Fix input Description: Restore keyboard focus."]
                    )) as inputs, patch.object(vps_ci, "batch") as send:
                vps_ci.publish_host(root, 100004421, "2027.1")
                role, files, metadata = send.call_args.args
                self.assertEqual("host", role)
                self.assertEqual(apk, files["meridian.apk"])
                self.assertEqual("2027.1", metadata["version_name"])
                self.assertEqual(100004421, metadata["version"])
                previous.assert_called_once_with(beta=False)
                inputs.assert_called_once_with("c" * 40)
                self.assertEqual(metadata["release_notes"], [{"id": "new", "text": "Sửa lỗi"}])
                self.assertEqual(metadata["commit_summaries"],
                                 ["Title: Fix input Description: Restore keyboard focus."])
                with self.assertRaises(ValueError):
                    vps_ci.publish_host(root, 100004421, "2027.1-dev.2")
                self.assertEqual(1, send.call_count)


if __name__ == "__main__":
    unittest.main()
