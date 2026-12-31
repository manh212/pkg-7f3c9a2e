from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import call, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import wait_vps_validation as gate


class VpsValidationGateTests(unittest.TestCase):
    repo = "manh212/pkg-7f3c9a2e"
    run_id = 42
    attempt = 2
    sha = "a" * 40
    standalone = {"standalone (audio)", "standalone (luamemory)",
                  "standalone (report-worker)", "standalone (protocols)"}
    cleanup = {"purge-exposed-r8-mappings", "purge-public-installers"}
    required = {"plan", "tests (1)", "tests (2)", "lint"} | standalone | cleanup

    def job(self, name, **overrides):
        return {
            "name": name,
            "run_id": self.run_id,
            "run_attempt": self.attempt,
            "head_sha": self.sha,
            "head_branch": "main",
            "workflow_name": "Build",
            "status": "completed",
            "conclusion": "success",
            **overrides,
        }

    def run_record(self, **overrides):
        return {
            "id": self.run_id,
            "run_attempt": self.attempt,
            "head_sha": self.sha,
            "head_branch": "main",
            "repository": {"full_name": self.repo},
            "head_repository": {"full_name": self.repo},
            "path": ".github/workflows/build.yml",
            "event": "push",
            "status": "in_progress",
            **overrides,
        }

    def payload(self, *jobs):
        return {"jobs": list(jobs), "total_count": len(jobs)}

    def pending(self, *jobs):
        return gate.pending_jobs(
            self.payload(*jobs), self.required, self.run_id, self.attempt, self.sha, "main"
        )

    def wait(self, timeout=900):
        return gate.wait(
            self.repo, self.run_id, self.attempt, self.sha, "main", "push", self.required, timeout
        )

    def test_required_jobs_follow_plan_and_channel(self):
        self.assertEqual(self.required, gate.required_jobs("main", "true", [1, 2], "push", "true"))
        self.assertEqual({"plan", "tests (1)", "lint"} | self.standalone | self.cleanup,
                         gate.required_jobs("main", "true", [1], "push", "true"))
        self.assertEqual({"plan", "tests (1)", "lint"} | self.standalone,
                         gate.required_jobs("main", "true", [1], "workflow_dispatch", ""))
        self.assertEqual({"plan", "tests (1)"}, gate.required_jobs("beta", "true", [1], "push", "true"))
        self.assertEqual({"plan"}, gate.required_jobs("beta", "false", [1], "push", ""))
        for args in (("main", "false", [1]), ("beta", "", [1]), ("beta", "true", [])):
            with self.subTest(args=args), self.assertRaises(gate.ValidationBlocked):
                gate.required_jobs(*args, "push", "")

    def test_accepts_all_exact_successful_jobs(self):
        self.assertEqual(set(), self.pending(*(self.job(name) for name in self.required)))

    def test_missing_and_running_jobs_do_not_allow_publication(self):
        pending = self.pending(self.job("plan"), self.job("tests (1)", status="in_progress", conclusion=None))
        self.assertEqual(self.required - {"plan"}, pending)

    def test_required_test_and_lint_fail_closed(self):
        for name in ("tests (1)", "lint", *self.standalone, *self.cleanup):
            for conclusion in ("failure", "cancelled", "skipped", "neutral", "timed_out"):
                with self.subTest(name=name, conclusion=conclusion), self.assertRaises(gate.ValidationBlocked):
                    self.pending(self.job(name, conclusion=conclusion))

    def test_duplicates_and_prior_attempts_fail_closed(self):
        with self.assertRaises(gate.ValidationBlocked):
            self.pending(self.job("tests (1)"), self.job("tests (1)"))
        for fields in (
            {"head_sha": "b" * 40},
            {"run_attempt": 1},
            {"run_id": 41},
            {"head_branch": "beta"},
            {"workflow_name": "Different Workflow"},
        ):
            with self.subTest(fields=fields), self.assertRaises(gate.ValidationBlocked):
                self.pending(self.job("tests (1)", **fields))

    def test_unexpected_test_job_and_incomplete_list_fail_closed(self):
        with self.assertRaises(gate.ValidationBlocked):
            self.pending(self.job("tests (3)"))
        with self.assertRaises(gate.ValidationBlocked):
            gate.pending_jobs(
                {"jobs": [self.job("plan")], "total_count": 2},
                self.required, self.run_id, self.attempt, self.sha, "main",
            )

    def test_beta_no_android_tests_only_when_plan_explicitly_skips(self):
        checks = gate.required_jobs("beta", "false", [1], "push", "")
        plan = self.job("plan", head_branch="beta")
        skipped = self.job("tests", head_branch="beta", conclusion="skipped")
        self.assertEqual(set(), gate.pending_jobs(
            self.payload(plan, skipped), checks, self.run_id, self.attempt, self.sha, "beta",
        ))
        with self.assertRaises(gate.ValidationBlocked):
            gate.pending_jobs(
                self.payload(plan, self.job("tests", head_branch="beta", conclusion="failure")),
                checks, self.run_id, self.attempt, self.sha, "beta",
            )

    def test_api_error_or_timeout_fails_closed(self):
        for exc in (subprocess.CalledProcessError(1, "gh"), subprocess.TimeoutExpired("gh", 10)):
            with (
                self.subTest(exc=type(exc).__name__),
                patch.object(gate.subprocess, "run", side_effect=exc),
                self.assertRaises(gate.ValidationBlocked),
            ):
                gate.api("repos/example/example/actions/runs/42")
        with patch.object(gate, "api", side_effect=[self.run_record(), self.payload(self.job("plan"))]):
            with self.assertRaisesRegex(gate.ValidationBlocked, "Validation timed out"):
                self.wait(timeout=0)

    def test_checks_active_run_before_and_after_current_attempt_jobs(self):
        jobs = self.payload(*(self.job(name) for name in self.required))
        with patch.object(gate, "api", side_effect=[self.run_record(), jobs, self.run_record()]) as api:
            self.wait()
        root = f"repos/{self.repo}/actions/runs/{self.run_id}"
        self.assertEqual([call(root), call(root + "/attempts/2/jobs?per_page=100"), call(root)], api.call_args_list)
        for changed in (
            {"status": "completed", "conclusion": "cancelled"},
            {"run_attempt": 3},
            {"head_sha": "b" * 40},
            {"event": "pull_request"},
        ):
            with self.subTest(changed=changed), patch.object(
                gate, "api", side_effect=[self.run_record(), jobs, self.run_record(**changed)]
            ):
                with self.assertRaises(gate.ValidationBlocked):
                    self.wait()


if __name__ == "__main__":
    unittest.main()
