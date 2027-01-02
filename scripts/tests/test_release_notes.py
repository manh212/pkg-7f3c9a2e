import importlib.util
from pathlib import Path
import subprocess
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

    def test_stable_input_only_contains_new_beta_commits_and_new_notes(self):
        with TemporaryDirectory() as d:
            root = Path(d)

            def git(*args):
                return subprocess.run(["git", *args], cwd=root, check=True,
                                      capture_output=True, text=True).stdout.strip()

            git("init", "-b", "main")
            git("config", "user.name", "Release Test")
            git("config", "user.email", "release-test@example.invalid")
            git("config", "commit.gpgsign", "false")
            note_dir = root / "release-notes"
            note_dir.mkdir()
            old = note_dir / "old.txt"
            old.write_text("Nhật ký bản cũ", encoding="utf-8")
            git("add", ".")
            git("commit", "-m", "Old feature", "-m", "Old description must not be sent.")
            baseline = git("rev-parse", "HEAD")

            git("checkout", "-b", "beta")
            old.write_text("Nội dung ID cũ không được phát lại", encoding="utf-8")
            (note_dir / "new-a.txt").write_text("Sửa nhập liệu", encoding="utf-8")
            git("add", ".")
            git("commit", "-m", "Fix keyboard", "-m", "Keep keyboard focus in TikTok.")
            (note_dir / "new-b.txt").write_text("Cải thiện giọng đọc", encoding="utf-8")
            git("add", ".")
            git("commit", "-m", "Improve speech", "-m", "Use a clearer voice for short announcements.")
            git("checkout", "main")
            git("merge", "--no-ff", "beta", "-m", "Promote beta")
            notes, summaries = module.collect_stable_release_inputs(baseline, root)
            self.assertEqual(notes, [
                {"id": "new-a", "text": "Sửa nhập liệu"},
                {"id": "new-b", "text": "Cải thiện giọng đọc"},
            ])
            self.assertEqual(summaries, [
                "Title: Fix keyboard Description: Keep keyboard focus in TikTok.",
                "Title: Improve speech Description: Use a clearer voice for short announcements.",
            ])
            self.assertEqual(module.collect_stable_release_inputs(git("rev-parse", "HEAD"), root), ([], []))
            self.assertEqual(module.collect_stable_release_inputs(None, root), ([], []))
            self.assertEqual(module.collect_stable_release_inputs("f" * 40, root), ([], []))

    def test_long_commit_descriptions_are_split_without_losing_words(self):
        body = " ".join("detail" + str(i) for i in range(140))
        chunks = module.pack_commit_details([("Describe new changes", body)])
        self.assertTrue(all(0 < len(chunk) <= 500 for chunk in chunks))
        self.assertEqual(" ".join(chunks), "Title: Describe new changes Description: " + body)
        self.assertEqual(module.pack_commit_details([("Legacy title", "")]), ["Title: Legacy title"])
        self.assertEqual(module.pack_commit_details([("Change " + str(i), "") for i in range(201)]), [])
