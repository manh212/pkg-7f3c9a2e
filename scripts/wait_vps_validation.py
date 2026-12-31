import json
import os
import re
import subprocess
import time


class ValidationBlocked(RuntimeError):
    pass


def required_jobs(branch, validation, shards, event, baseline_verified):
    if (
        branch not in {"main", "beta"}
        or event not in {"push", "workflow_dispatch"}
        or baseline_verified not in {"", "true", "false"}
        or shards not in ([1], [1, 2])
        or any(type(shard) is not int for shard in shards)
    ):
        raise ValidationBlocked("Unexpected validation plan")
    required = {"plan"}
    if validation == "true":
        required.update(f"tests ({shard})" for shard in shards)
    elif not (branch == "beta" and validation == "false" and shards == [1]):
        raise ValidationBlocked("Tests were not selected for this publication")
    if branch == "main":
        required.update({"lint", "standalone (audio)", "standalone (luamemory)",
                         "standalone (report-worker)", "standalone (protocols)"})
        if event == "push":
            required.add("purge-exposed-r8-mappings")
        if baseline_verified == "true":
            required.add("purge-public-installers")
    return required


def api(path):
    try:
        response = subprocess.run(
            ["gh", "api", path],
            check=True,
            capture_output=True,
            text=True,
            timeout=10,
        )
        result = json.loads(response.stdout)
    except (OSError, subprocess.SubprocessError, ValueError) as exc:
        raise ValidationBlocked("GitHub Actions validation status could not be read") from exc
    if not isinstance(result, dict):
        raise ValidationBlocked("Invalid GitHub Actions validation response")
    return result


def verify_run(run, repo, run_id, attempt, sha, branch, event):
    expected = {
        "id": run_id,
        "run_attempt": attempt,
        "head_sha": sha,
        "head_branch": branch,
        "path": ".github/workflows/build.yml",
        "event": event,
        "status": "in_progress",
    }
    if (
        any(run.get(key) != value for key, value in expected.items())
        or (run.get("repository") or {}).get("full_name") != repo
        or (run.get("head_repository") or {}).get("full_name") != repo
    ):
        raise ValidationBlocked("Expected active Build workflow attempt was not found")


def pending_jobs(payload, required, run_id, attempt, sha, branch):
    jobs = payload.get("jobs")
    if not isinstance(jobs, list) or payload.get("total_count") != len(jobs):
        raise ValidationBlocked("Incomplete GitHub Actions jobs response")
    pending = required.copy()
    seen = set()
    for job in jobs:
        name = job.get("name")
        if name not in required:
            if name == "tests" or (isinstance(name, str) and name.startswith("tests (")):
                if not (branch == "beta" and required == {"plan"}
                        and job.get("status") == "completed" and job.get("conclusion") == "skipped"):
                    raise ValidationBlocked("Unexpected test job outside the validation plan")
            continue
        if name in seen or any(
            job.get(key) != value
            for key, value in (
                ("run_id", run_id),
                ("run_attempt", attempt),
                ("head_sha", sha),
                ("head_branch", branch),
                ("workflow_name", "Build"),
            )
        ):
            raise ValidationBlocked(f"Ambiguous or stale validation job: {name}")
        seen.add(name)
        if job.get("status") == "completed":
            if job.get("conclusion") != "success":
                raise ValidationBlocked(f"Required job did not pass: {name} ({job.get('conclusion')})")
            pending.remove(name)
        elif job.get("status") not in {"queued", "in_progress", "pending", "waiting", "requested"}:
            raise ValidationBlocked(f"Unknown status for required job: {name}")
    return pending


def wait(repo, run_id, attempt, sha, branch, event, required, timeout=900):
    path = f"repos/{repo}/actions/runs/{run_id}"
    verify_run(api(path), repo, run_id, attempt, sha, branch, event)
    deadline = time.monotonic() + timeout
    print("Required validation jobs: " + ", ".join(sorted(required)), flush=True)
    while True:
        jobs = api(f"{path}/attempts/{attempt}/jobs?per_page=100")
        pending = pending_jobs(jobs, required, run_id, attempt, sha, branch)
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            names = ", ".join(sorted(pending or required))
            raise ValidationBlocked(f"Validation timed out: {names}. Rerun all jobs before publishing.")
        if not pending:
            verify_run(api(path), repo, run_id, attempt, sha, branch, event)
            print(f"VPS validation gate passed for run {run_id}, attempt {attempt}", flush=True)
            return
        time.sleep(min(15, remaining))


def main():
    repo = os.environ["GITHUB_REPOSITORY"]
    sha = os.environ["GITHUB_SHA"]
    ref = os.environ["GITHUB_REF"]
    event = os.environ["GITHUB_EVENT_NAME"]
    run_id = int(os.environ["GITHUB_RUN_ID"])
    attempt = int(os.environ["GITHUB_RUN_ATTEMPT"])
    if (
        repo != "manh212/pkg-7f3c9a2e"
        or ref not in {"refs/heads/main", "refs/heads/beta"}
        or event not in {"push", "workflow_dispatch"}
        or not re.fullmatch(r"[0-9a-f]{40}", sha)
        or min(run_id, attempt) < 1
    ):
        raise ValidationBlocked("Unapproved VPS publication context")
    branch = ref.removeprefix("refs/heads/")
    jobs = required_jobs(
        branch,
        os.environ["MERIDIAN_CI_VALIDATION"],
        json.loads(os.environ["MERIDIAN_CI_SHARDS"]),
        event,
        os.environ["MERIDIAN_CI_BASELINE_VERIFIED"],
    )
    wait(repo, run_id, attempt, sha, branch, event, jobs, timeout=1800 if branch == "main" else 900)


if __name__ == "__main__":
    try:
        main()
    except (ValidationBlocked, KeyError, ValueError) as exc:
        raise SystemExit(f"VPS publication blocked: {exc}") from None
