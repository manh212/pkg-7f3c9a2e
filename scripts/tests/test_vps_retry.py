import hashlib
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
import vps_ci

def response(data):
    stream=io.BytesIO(data)
    stream.headers={"Content-Length":"4"}
    return stream

@patch.object(vps_ci.time,"sleep")
class DownloadTest(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name)
        self.target=self.root/"test.mpk"
        self.target.write_bytes(b"old")
        env=patch.dict(vps_ci.os.environ,MERIDIAN_VPS_CACHE_DIR="")
        env.start()
        self.addCleanup(env.stop)

    def download(self):
        return vps_ci.download(self.target.name,self.root,hashlib.sha256(b"good").hexdigest(),4)

    def test_retry(self,sleep):
        with patch.object(vps_ci,"request",side_effect=[response(b"go"),TimeoutError(),response(b"good")]):
            self.assertEqual(self.download().read_bytes(),b"good")
        self.assertEqual(sleep.call_count,2)

    def test_exhaustion(self,sleep):
        with patch.object(vps_ci,"request",side_effect=lambda _:response(b"go")) as request:
            with self.assertRaises(vps_ci.IncompleteRead):
                self.download()
            self.assertEqual(request.call_count,3)
        self.assertEqual(self.target.read_bytes(),b"old")
        self.assertEqual(list(self.root.iterdir()),[self.target])

    def test_bad_digest(self,sleep):
        with patch.object(vps_ci,"request",return_value=response(b"oops")):
            with self.assertRaises(ValueError):
                self.download()
        sleep.assert_not_called()
        self.assertEqual(self.target.read_bytes(),b"old")
