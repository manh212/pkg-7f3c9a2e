import importlib.util
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

spec=importlib.util.spec_from_file_location("vps_ci",Path(__file__).resolve().parents[1]/"vps_ci.py")
module=importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class ReleaseNotesTests(unittest.TestCase):
    def test_aggregates_vietnamese_entries_in_stable_order(self):
        with TemporaryDirectory() as d:
            root=Path(d)
            (root/"20270102-b.txt").write_text("Sửa giọng đọc",encoding="utf-8")
            (root/"20270101-a.txt").write_text("Thêm hướng dẫn",encoding="utf-8")
            self.assertEqual(module.collect_release_notes(root),[
                {"id":"20270101-a","text":"Thêm hướng dẫn"},
                {"id":"20270102-b","text":"Sửa giọng đọc"}])

    def test_rejects_empty_or_invalid_notes(self):
        with TemporaryDirectory() as d:
            root=Path(d)
            (root/"invalid.txt").write_text(" ",encoding="utf-8")
            with self.assertRaises(ValueError):
                module.collect_release_notes(root)
