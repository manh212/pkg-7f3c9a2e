import hashlib
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import vps_ci


class Response(io.BytesIO):
    def __init__(self, data):
        super().__init__(data)
        self.headers = {"Content-Length": str(len(data))}


class ContentCacheTests(unittest.TestCase):
    def test_cached_file_requires_exact_size_and_digest(self):
        payload = b"sample package bytes"
        checksum = hashlib.sha256(payload).hexdigest()
        with tempfile.TemporaryDirectory() as root:
            cache = Path(root) / "cache"
            cache.mkdir()
            (cache / checksum).write_bytes(payload)
            with patch.dict(os.environ, {"MERIDIAN_VPS_CACHE_DIR": str(cache)}):
                with patch.object(vps_ci, "request", side_effect=AssertionError("network called")):
                    target = vps_ci.download("example-1.mpk", Path(root) / "first", checksum, len(payload))
                    self.assertEqual(payload, target.read_bytes())
                (cache / checksum).write_bytes(b"x" * len(payload))
                with patch.object(vps_ci, "request", return_value=Response(payload)) as request:
                    target = vps_ci.download("example-1.mpk", Path(root) / "second", checksum, len(payload))
                    request.assert_called_once_with("/file/example-1.mpk")
                    self.assertEqual(payload, target.read_bytes())
                    self.assertEqual(payload, (cache / checksum).read_bytes())

    def test_wrong_download_is_not_cached(self):
        payload = b"expected"
        checksum = hashlib.sha256(payload).hexdigest()
        with tempfile.TemporaryDirectory() as root:
            cache = Path(root) / "cache"
            with patch.dict(os.environ, {"MERIDIAN_VPS_CACHE_DIR": str(cache)}):
                with patch.object(vps_ci, "request", return_value=Response(b"tampered")):
                    with self.assertRaises(ValueError):
                        vps_ci.download("example-1.mpk", Path(root) / "output", checksum, len(payload))
            self.assertFalse((cache / checksum).exists())


if __name__ == "__main__":
    unittest.main()
