import argparse
import json
from pathlib import Path
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def parse_shard(spec):
    if not spec:
        return 1, 1
    parts = spec.split("/")
    if len(parts) != 2:
        raise ValueError(f"Invalid shard spec: {spec}")
    index, total = int(parts[0]), int(parts[1])
    if total < 1 or index < 1 or index > total:
        raise ValueError(f"Invalid shard bounds: {spec}")
    return index, total


def build_gradle_invocations(commands, shard_index=1, shard_total=1):
    """Combines module test commands into minimal Gradle invocations, with optional sharding."""
    if not commands:
        return []

    if shard_total == 1:
        # Combine all commands into a single Gradle invocation so configuration runs once
        # and independent modules execute in parallel under org.gradle.parallel=true.
        combined = ["./gradlew"]
        for command in commands:
            argv = command["argv"]
            # argv is ["./gradlew", "<task>", "--console=plain", ("--tests", cls)...]
            combined.append(argv[1])
            combined.extend(token for token in argv[2:] if token != "--console=plain")
        combined.append("--console=plain")
        return [combined]

    combined = ["./gradlew"]
    has_tasks = False
    for command in commands:
        argv = command["argv"]
        task = argv[1]
        classes = command.get("classes", [])
        if command["module"] == "talkback" and command["scope"] == "module" and len(classes) >= shard_total:
            # Interleaved slicing balances Robolectric and pure JVM tests evenly across shards.
            shard_classes = classes[shard_index - 1 :: shard_total]
            if shard_classes:
                has_tasks = True
                combined.append(task)
                for cls in shard_classes:
                    combined.extend(["--tests", cls])
        elif shard_index == shard_total:
            # Run smaller/secondary modules (such as :utils) once on the final shard alongside talkback.
            has_tasks = True
            combined.append(task)
            combined.extend(token for token in argv[2:] if token != "--console=plain")
    if not has_tasks:
        return []
    combined.append("--console=plain")
    return [combined]


def robolectric_download_rate_limited(root, argv, started_ns):
    failures = []
    for arg in argv:
        if not arg.startswith(":"):
            continue
        parts = arg[1:].split(":")
        if not parts[-1].startswith("test"):
            continue
        reports = root.joinpath(*parts[:-1], "build", "test-results", parts[-1])
        for report in reports.glob("TEST-*.xml"):
            try:
                if report.stat().st_mtime_ns < started_ns:
                    continue
                document = ET.parse(report)
            except (OSError, ET.ParseError):
                return False
            for tag in ("failure", "error"):
                failures.extend(
                    (item.get("message", "") + "\n" + (item.text or ""))
                    for item in document.iter(tag)
                )
    return bool(failures) and all(
        "Failed to fetch maven artifact org.robolectric:android-all-instrumented:" in failure
        and "Server returned HTTP response code: 429" in failure
        for failure in failures
    )


def run_plan(plan, root, shard_index=1, shard_total=1):
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    if plan["head"] != head:
        raise ValueError("The test plan belongs to a different commit")
    if plan["application"] and not plan["commands"]:
        raise ValueError("Application validation cannot omit all tests")
    invocations = build_gradle_invocations(plan["commands"], shard_index, shard_total)
    for argv in invocations:
        label = f"shard {shard_index}/{shard_total}" if shard_total > 1 else "all selected modules"
        print(f"Running unit tests ({label})", flush=True)
        started_ns = time.time_ns()
        try:
            subprocess.run(argv, cwd=root, check=True)
        except subprocess.CalledProcessError:
            if not robolectric_download_rate_limited(root, argv, started_ns):
                raise
            print("Maven Central rate-limited an Android test runtime download; retrying once in 60 seconds.", flush=True)
            time.sleep(60)
            subprocess.run(argv, cwd=root, check=True)


def main(argv=None):
    parser = argparse.ArgumentParser()
    parser.add_argument("plan_path")
    parser.add_argument("--shard", default="1/1", help="Shard spec in <index>/<total> form")
    args = parser.parse_args(argv)
    index, total = parse_shard(args.shard)
    run_plan(
        json.loads(Path(args.plan_path).read_text()),
        Path(__file__).resolve().parent.parent,
        shard_index=index,
        shard_total=total,
    )


if __name__ == "__main__":
    main()
