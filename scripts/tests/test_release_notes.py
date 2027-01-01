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

    def test_filters_internal_commits_and_builds_beta_auto_note(self):
        subjects = [
            "Merge remote-tracking branch 'origin/main' into beta",
            "Align RefocusSearchTest timings with 50ms budget",
            "Support flagged node reads in TalkBack fixtures",
            "Document full CI retry after VPS recovery",
            "Forward speech locale tag and wrap remote speech with LocaleSpan",
            "Forward speech locale tag and wrap remote speech with LocaleSpan",
            "Trim heavy-container prefetch parcel size",
        ]
        filtered = module.filter_commit_summaries(subjects)
        self.assertEqual(filtered, [
            "Forward speech locale tag and wrap remote speech with LocaleSpan",
            "Trim heavy-container prefetch parcel size",
        ])
        note = module.build_auto_beta_note("8e16f57c237a204f2fe3268931f85a50c78699bd", filtered)
        self.assertEqual(note["id"], "auto-8e16f57c237a")
        self.assertIn("- Forward speech locale tag", note["text"])
        self.assertIsNone(module.build_auto_beta_note("abc", []))
