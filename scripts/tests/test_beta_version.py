from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from beta_version import development_index


class BetaVersionTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.git("init", "--initial-branch=main")
        self.git("config", "user.name", "CI test")
        self.git("config", "user.email", "ci@example.invalid")
        self.set_version("26.1")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("checkout", "-b", "beta")

    def git(self, *args):
        return subprocess.check_output(
            ["git", *args], cwd=self.root, text=True, stderr=subprocess.DEVNULL
        ).strip()

    def set_version(self, value):
        (self.root / "version.gradle").write_text(f'ext {{\n    meridianVersion = "{value}"\n}}\n')
        self.commit(f"Version {value}")

    def commit(self, message):
        self.git("add", ".")
        self.git("commit", "--allow-empty", "-m", message)

    def test_increment_is_deterministic_and_not_a_version_code(self):
        self.assertEqual(0, development_index(self.root, "26.1"))
        self.commit("First development revision")
        self.assertEqual(1, development_index(self.root, "26.1"))
        self.assertEqual(1, development_index(self.root, "26.1"))
        self.commit("Second development revision")
        self.assertEqual(2, development_index(self.root, "26.1"))

    def test_new_main_version_resets_at_merge(self):
        self.commit("Beta change")
        self.git("checkout", "main")
        self.set_version("26.1.1")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("checkout", "beta")
        self.git("merge", "--no-edit", "main")
        self.assertEqual(0, development_index(self.root, "26.1.1"))
        self.commit("New development revision")
        self.assertEqual(1, development_index(self.root, "26.1.1"))

    def test_prepared_version_resets_after_main_promotion_and_sync(self):
        self.set_version("26.1.1")
        self.commit("Beta validation")
        self.assertEqual(1, development_index(self.root, "26.1.1"))
        self.git("checkout", "main")
        self.git("merge", "--no-ff", "--no-edit", "beta")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("checkout", "beta")
        self.git("merge", "--no-edit", "main")
        self.assertEqual(0, development_index(self.root, "26.1.1"))
        self.commit("First change after promotion")
        self.assertEqual(1, development_index(self.root, "26.1.1"))

    def test_fast_forward_promotion_resets_from_the_main_tip(self):
        self.set_version("26.1.1")
        self.commit("Beta validation")
        self.git("checkout", "main")
        self.git("merge", "--ff-only", "beta")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("checkout", "beta")
        self.assertEqual(0, development_index(self.root, "26.1.1"))
        self.commit("First change after promotion")
        self.assertEqual(1, development_index(self.root, "26.1.1"))

    def test_main_sync_without_version_change_does_not_reset(self):
        self.commit("Beta development")
        self.git("checkout", "main")
        self.commit("Main maintenance")
        self.git("update-ref", "refs/remotes/origin/main", "HEAD")
        self.git("checkout", "beta")
        self.git("merge", "--no-edit", "main")
        self.assertEqual(2, development_index(self.root, "26.1"))

    def test_rejects_wrong_base_version(self):
        with self.assertRaises(ValueError):
            development_index(self.root, "26.1.1")


if __name__ == "__main__":
    unittest.main()
