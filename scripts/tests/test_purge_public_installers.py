from datetime import datetime, timedelta, timezone
import os
from pathlib import Path
import sys
import unittest
from unittest.mock import call, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import purge_public_installers as cleanup


class PublicInstallerCleanupTests(unittest.TestCase):
    def test_only_approved_legacy_release_apks_are_removed(self):
        releases = [
            {"tag_name": "dev", "assets": [
                {"name": "meridian.apk", "id": 1},
                {"name": "meridian-codec-sources.zip", "id": 2},
                {"name": "meridian-spatial-relink.zip", "id": 3},
                {"name": "spatial-sources.sha256", "id": 4},
            ]},
            {"tag_name": "v1.0", "assets": [{"name": "sandfly.apk", "id": 5}]},
            {"tag_name": "v2.0", "assets": [{"name": "meridian.apk", "id": 6}]},
        ]
        self.assertEqual([1, 5], list(cleanup.release_apk_ids(releases)))

    def test_historical_filter_protects_current_recent_diagnostic_and_encrypted_artifacts(self):
        now = datetime(2026, 12, 23, 0, 0, tzinfo=timezone.utc)

        def artifact(identifier, name, run_id=1, hours=2, expired=False):
            return {
                "id": identifier,
                "name": name,
                "workflow_run": {"id": run_id},
                "created_at": (now - timedelta(hours=hours)).isoformat(),
                "expired": expired,
            }

        items = [
            artifact(1, "apks"),
            artifact(2, "meridian-apk"),
            artifact(3, "r8-mapping-example", hours=0),
            artifact(4, "encrypted-r8-mapping-example"),
            artifact(5, "test-reports-shard-1"),
            artifact(6, "apks", hours=0),
            artifact(7, "apks", run_id=42),
            artifact(8, "apks", expired=True),
            artifact(9, "gradle-log-tail"),
            artifact(10, "Meridian-Admin-APK", hours=3),
            artifact(11, "Meridian-Admin-APK", hours=0),
            artifact(12, "Meridian-Admin-APK-notes"),
            artifact(13, "Meridian-Beta-APK"),
            artifact(14, "Meridian-Beta-APK", hours=0),
            artifact(15, "Meridian-Beta-APK-notes"),
        ]
        result = cleanup.historical_candidates(items, now, 42)
        self.assertEqual([3, 2, 10, 1, 13], [item[-1] for item in result])

    def test_history_refuses_to_delete_without_authenticated_vps_baseline(self):
        with patch.dict(os.environ, {"VPS_BASELINE_VERIFIED": "false"}):
            with patch.object(cleanup, "api") as api:
                with self.assertRaises(RuntimeError):
                    cleanup.remove_history(cleanup.REPOSITORY, 42)
                api.assert_not_called()

    @patch.object(cleanup, "report")
    def test_history_never_deletes_artifact_of_active_run(self, report):
        root = f"repos/{cleanup.REPOSITORY}"
        with patch.dict(os.environ, {"VPS_BASELINE_VERIFIED": "true"}):
            with patch.object(cleanup, "pages", return_value=[]):
                with patch.object(cleanup, "remaining_requests", return_value=1000):
                    with patch.object(cleanup, "historical_candidates", return_value=[
                        (2, 0, 1, 11), (2, 0, 2, 22),
                    ]):
                        with patch.object(cleanup, "api", side_effect=[
                            {"status": "in_progress"}, {"status": "completed"}, True,
                        ]) as api:
                            cleanup.remove_history(cleanup.REPOSITORY, 42)
                        self.assertEqual([
                            call(f"{root}/actions/runs/1"),
                            call(f"{root}/actions/runs/2"),
                            call(f"{root}/actions/artifacts/22", delete=True),
                        ], api.call_args_list)

    @patch.object(cleanup, "report")
    def test_published_archive_must_belong_to_current_run_and_have_expected_name(self, report):
        root = f"repos/{cleanup.REPOSITORY}"
        with patch.object(cleanup, "pages", return_value=[{"id": 9, "name": "test-plan"}]):
            with patch.object(cleanup, "api") as api:
                with self.assertRaises(RuntimeError):
                    cleanup.remove_published(cleanup.REPOSITORY, 42, 9)
                api.assert_not_called()
        with patch.object(cleanup, "pages", return_value=[{"id": 8, "name": "apks"}]) as pages:
            with patch.object(cleanup, "api", return_value=True) as api:
                cleanup.remove_published(cleanup.REPOSITORY, 42, 8)
            pages.assert_called_once_with(f"{root}/actions/runs/42/artifacts?per_page=100", "artifacts")
            api.assert_called_once_with(f"{root}/actions/artifacts/8", delete=True)


if __name__ == "__main__":
    unittest.main()
