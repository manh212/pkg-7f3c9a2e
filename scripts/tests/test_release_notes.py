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

    def test_promotion_marker_survives_direct_main_hotfixes_and_failed_publication(self):
        with TemporaryDirectory() as d:
            root = Path(d) / "work"
            remote = Path(d) / "origin.git"
            root.mkdir()

            def git(*args):
                return subprocess.run(["git", *args], cwd=root, check=True,
                                      capture_output=True, text=True).stdout.strip()

            def change(name, subject):
                (root / "release-notes" / (name + ".txt")).write_text(name, encoding="utf-8")
                git("add", ".")
                git("commit", "-m", subject, "-m", "Details for " + subject)
                return git("rev-parse", "HEAD")

            git("init", "--bare", str(remote))
            git("init", "-b", "main")
            git("config", "user.name", "Release Test")
            git("config", "user.email", "release-test@example.invalid")
            git("config", "commit.gpgsign", "false")
            git("remote", "add", "origin", str(remote))
            (root / "release-notes").mkdir()
            base = change("base", "Old release")

            git("checkout", "-b", "beta")
            first_beta = change("first-beta", "First beta release")
            git("checkout", "main")
            git("merge", "--no-ff", "beta", "-m", "Promote first beta")
            first_stable = git("rev-parse", "HEAD")
            module.record_beta_promotion(base, first_stable, "beta", root)
            git("fetch", "origin", "--tags")
            self.assertIsNone(module.latest_beta_promotion(base, root))
            self.assertEqual(module.latest_beta_promotion(first_stable, root), first_beta)

            git("checkout", "beta")
            change("beta-one", "New beta input")
            change("beta-two", "New beta speech")
            git("checkout", "main")
            hotfix = change("hotfix", "Direct stable hotfix")
            module.record_beta_promotion(first_stable, hotfix, "beta", root)
            git("fetch", "origin", "--tags")
            self.assertEqual(module.latest_beta_promotion(hotfix, root), first_beta)
            notes, summaries = module.collect_stable_release_inputs(first_stable, root)
            self.assertEqual([note["id"] for note in notes], ["hotfix"])
            self.assertEqual(summaries, ["Title: Direct stable hotfix Description: Details for Direct stable hotfix"])

            git("checkout", "beta")
            git("merge", "--no-ff", "main", "-m", "Sync hotfix to beta")
            module.record_beta_promotion(first_stable, hotfix, "beta", root)
            self.assertFalse(git("ls-remote", "--refs", "origin", module.PROMOTION_REF + hotfix))
            final_beta = change("beta-three", "New beta navigation")
            self.assertEqual(module.latest_beta_promotion(final_beta, root), first_beta)
            git("checkout", "main")
            git("merge", "--ff-only", "beta")
            promotion = git("rev-parse", "HEAD")

            git("checkout", "beta")
            change("next-cycle", "Future beta work")
            git("checkout", "main")
            module.record_beta_promotion(hotfix, promotion, "beta", root)
            git("fetch", "origin", "--tags")

            self.assertEqual(module.latest_beta_promotion(hotfix, root), first_beta)
            self.assertEqual(module.latest_beta_promotion(promotion, root), final_beta)
            notes, summaries = module.collect_stable_release_inputs(hotfix, root)
            self.assertEqual([note["id"] for note in notes], ["beta-one", "beta-three", "beta-two"])
            self.assertEqual(summaries, [
                "Title: New beta input Description: Details for New beta input",
                "Title: New beta speech Description: Details for New beta speech",
                "Title: New beta navigation Description: Details for New beta navigation",
            ])

            second_hotfix = change("hotfix-two", "Another direct stable hotfix")
            module.record_beta_promotion(promotion, second_hotfix, "beta", root)
            git("fetch", "origin", "--tags")
            self.assertEqual(module.latest_beta_promotion(second_hotfix, root), final_beta)
            notes, summaries = module.collect_stable_release_inputs(promotion, root)
            self.assertEqual([note["id"] for note in notes], ["hotfix-two"])
            self.assertEqual(summaries, ["Title: Another direct stable hotfix Description: Details for Another direct stable hotfix"])

    def test_hotfix_sync_second_parent_is_not_a_beta_promotion(self):
        with TemporaryDirectory() as d:
            root = Path(d)

            def git(*args):
                return subprocess.run(["git", *args], cwd=root, check=True,
                                      capture_output=True, text=True).stdout.strip()

            git("init", "-b", "main")
            git("config", "user.name", "Release Test")
            git("config", "user.email", "release-test@example.invalid")
            git("config", "commit.gpgsign", "false")
            git("commit", "--allow-empty", "-m", "Stable")
            stable = git("rev-parse", "HEAD")
            git("checkout", "-b", "beta")
            git("commit", "--allow-empty", "-m", "Pending beta")
            git("checkout", "main")
            git("commit", "--allow-empty", "-m", "Hotfix")
            hotfix = git("rev-parse", "HEAD")
            git("checkout", "beta")
            git("merge", "--no-ff", "main", "-m", "Sync main")
            self.assertIsNone(module.beta_promotion_candidate(stable, hotfix, "beta", root))
