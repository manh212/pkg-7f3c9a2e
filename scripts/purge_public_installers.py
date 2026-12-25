import argparse
from datetime import datetime, timedelta, timezone
import json
import os
import re
import subprocess
import time


REPOSITORY = "manh212/pkg-7f3c9a2e"
LEGACY_RELEASE_APKS = {"dev": {"meridian.apk"}, "v1.0": {"sandfly.apk"}}
BATCH_LIMIT = 120
RATE_RESERVE = 180
GRACE_PERIOD = timedelta(hours=1)


def api(path, *, paginated=False, delete=False):
    args = ["gh", "api"]
    if paginated:
        args.extend(["--paginate", "--slurp"])
    if delete:
        args.extend(["--method", "DELETE", "--silent"])
    args.append(path)
    result = subprocess.run(args, capture_output=True, text=True, check=False)
    if delete and result.returncode != 0 and "HTTP 404" in result.stderr:
        return False
    if result.returncode != 0:
        status = re.search(r"HTTP (\d{3})", result.stderr)
        detail = f"HTTP {status.group(1)}" if status else f"exit {result.returncode}"
        raise RuntimeError(f"GitHub API request failed for {path}: {detail}")
    if delete:
        time.sleep(1)
        return True
    return json.loads(result.stdout)


def pages(path, key=None):
    result = api(path, paginated=True)
    return [item for page in result for item in (page[key] if key else page)]


def release_apk_ids(releases):
    for release in releases:
        names = LEGACY_RELEASE_APKS.get(release.get("tag_name"), set())
        for asset in release.get("assets", []):
            if asset.get("name") in names and type(asset.get("id")) is int:
                yield asset["id"]


def artifact_kind(name):
    if name == "r8-mapping" or name.startswith("r8-mapping-"):
        return 0
    if name in ("meridian-apk", "Meridian-Admin-APK"):
        return 1
    if name in ("apks", "Meridian-Beta-APK"):
        return 2
    return None


def historical_candidates(artifacts, now, current_run):
    candidates = []
    for artifact in artifacts:
        name = artifact.get("name", "")
        kind = artifact_kind(name)
        run_id = (artifact.get("workflow_run") or {}).get("id")
        asset_id = artifact.get("id")
        if kind is None or artifact.get("expired") or type(run_id) is not int or type(asset_id) is not int:
            continue
        if run_id == current_run:
            continue
        try:
            created = datetime.fromisoformat(artifact["created_at"].replace("Z", "+00:00"))
            if created.tzinfo is None:
                continue
        except (KeyError, AttributeError, ValueError):
            continue
        if kind != 0 and now - created < GRACE_PERIOD:
            continue
        candidates.append((kind, -created.timestamp(), run_id, asset_id))
    candidates.sort()
    return candidates


def report(message):
    print(message, flush=True)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as output:
            output.write(message + "\n\n")


def remaining_requests():
    return api("rate_limit")["resources"]["core"]["remaining"]


def remove_history(repo, run_id):
    root = f"repos/{repo}"
    if os.environ.get("VPS_BASELINE_VERIFIED") != "true":
        raise RuntimeError("No authenticated VPS publication baseline; keep the existing public packages.")
    if remaining_requests() <= RATE_RESERVE:
        report("Public installer cleanup deferred: GitHub API reserve reached.")
        return

    releases = pages(root + "/releases?per_page=100")
    released = sum(api(f"{root}/releases/assets/{asset_id}", delete=True)
                   for asset_id in release_apk_ids(releases))
    report(f"Removed {released} legacy public release APK attachment(s); source companions and release records retained.")

    remaining = remaining_requests()
    if remaining <= RATE_RESERVE + 100:
        report("Historical artifact cleanup deferred: GitHub API reserve reached.")
        return

    artifacts = pages(root + "/actions/artifacts?per_page=100", "artifacts")
    candidates = historical_candidates(artifacts, datetime.now(timezone.utc), run_id)
    remaining = remaining_requests()
    attempts = min(BATCH_LIMIT, max(0, (remaining - RATE_RESERVE) // 2), len(candidates))
    statuses = {}
    removed = 0
    skipped = 0
    for _, _, source_run, asset_id in candidates[:attempts]:
        if source_run not in statuses:
            statuses[source_run] = api(f"{root}/actions/runs/{source_run}").get("status")
        if statuses[source_run] != "completed":
            skipped += 1
            continue
        if api(f"{root}/actions/artifacts/{asset_id}", delete=True):
            removed += 1
    report(f"Removed {removed} obsolete APK or plaintext mapping artifact(s); "
           f"skipped {skipped} from active runs; {max(0, len(candidates) - attempts)} candidates deferred to later builds. "
           "Recent build artifacts, encrypted mappings and diagnostic reports are retained.")


def remove_published(repo, run_id, artifact_id):
    root = f"repos/{repo}"
    artifacts = pages(f"{root}/actions/runs/{run_id}/artifacts?per_page=100", "artifacts")
    matches = [artifact for artifact in artifacts if artifact.get("id") == artifact_id]
    if not matches:
        if any(artifact.get("name") == "apks" for artifact in artifacts):
            raise RuntimeError("Current published APK artifact ID does not match this workflow run.")
        report("Published APK archive is already absent.")
        return
    if len(matches) != 1 or matches[0].get("name") != "apks":
        raise RuntimeError("Refusing to delete an artifact other than the current APK archive.")
    removed = api(f"{root}/actions/artifacts/{artifact_id}", delete=True)
    report("Removed the APK archive after verified VPS publication." if removed
           else "Published APK archive is already absent.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("history", "published"))
    args = parser.parse_args()
    repo = os.environ.get("GITHUB_REPOSITORY")
    if repo != REPOSITORY or os.environ.get("GITHUB_REF") != "refs/heads/main":
        raise RuntimeError("Cleanup is restricted to the approved public application repository and branch.")
    if os.environ.get("GITHUB_EVENT_NAME") not in ("push", "workflow_dispatch"):
        raise RuntimeError("Cleanup is restricted to trusted branch runs.")
    run_id = int(os.environ["GITHUB_RUN_ID"])
    if args.mode == "history":
        remove_history(repo, run_id)
    else:
        remove_published(repo, run_id, int(os.environ["PUBLISHED_ARTIFACT_ID"]))


if __name__ == "__main__":
    main()
