# Automatic CI test selection

GitHub Actions runs a lightweight `plan` job before setting up Java or building
Android artifacts. `scripts/select_ci_tests.py` produces `test-plan.json`, the
`test-plan` artifact and the run's Test selection summary. The summary includes
the selected classes, module scopes and reasons for widening coverage.

## Additional checks for a full audit

The Android selection counts unit test classes. Main's Build workflow also runs all four standalone targets (spatial and analyzer C++, Lua memory, report worker and the issuer's complete protocol suite). These use the same checks as [Standalone tests](../.github/workflows/standalone-tests.yml), which remains available separately. Tests in androidTest still need a device.

## Comparison baseline

For a push to `main`, compare the checkout with the commit in the
authenticated VPS publication baseline. Failed publications retain the previous
baseline, so subsequent runs include all unpublished changes. Validation-only
branches have no authenticated publication baseline and broaden coverage.

For a pull request, use the merge base with its target commit. Version tags require every test module but do not publish installers. Missing or unrelated release metadata broadens
coverage to every test module. A manual run with no narrower change set also
validates every test module. A scheduled run (nightly, 02:00 Asia/Saigon)
validates all Android, Python and standalone tests and runs lint, without building
an APK, reading authenticated VPS publication data or publishing. Nightly
validation is isolated from the publishing workflow's concurrency group.

## Selection rules

Main validates every discovered test module and the repository Python suite for
application or test changes. Documentation-only changes still skip application
work when no unpublished application changes exist. The table describes the
related-test selection retained for beta and other focused validation contexts.

| Change | Selected application tests |
| --- | --- |
| Root Markdown, `docs/`, release notes and issue templates only | None; skip the application build and publication too. |
| An existing unit test class | That class; validate it without building or publishing an APK if no application code changed. |
| Test-only resources, instrumentation tests or test-selection tests | Related module tests (or all test modules for CI selector tests); do not build or publish an APK for test-only changes. |
| A test helper or removed test | Its module and dependent modules. |
| Source in a recognized feature package | Tests in its feature groups plus tests elsewhere that reference symbols from those groups. |
| Any other source file (core code, shared library code, unclassified packages) | Tests that reference the changed file's symbols; if no test references it, the owning module and modules that depend on it. |
| Component-only manifest changes | Related feature groups or references to the named components when matched. Broader changes such as permissions use module fallback. |
| Main resources | Feature hints or matching names can narrow selection. Common resources such as preferences.xml and unmatched resources use module fallback. |
| Native code and other unclassified files | The owning module and modules that depend on it. |
| Shared build files, CI configuration or test-selection scripts | Every test module. |
| A module without discoverable test coverage or known tested consumers | Broaden to every test module. |

Recognized packages currently include AI services, backup, collapse, dictation,
direct touch, granular editing, individual feedback, keyboard echo, labels,
migration, notifications, quick settings, diagnostics, scripts, sound themes,
stuck-touch handling, timers and updates. Timer and notification tests run
together, as do scripts and collapse, and sound themes and individual feedback.
Source files outside the recognized packages use the same reference-based
selection without the feature groups: only tests that mention the changed
symbols run.

The selector reads both current and removed source files. Renames contribute
both the old and new paths. Gradle project dependencies determine which modules
consume a changed library. Source selection includes both `test` and `testPhone`
unit-test source sets. Device tests remain the owner's responsibility.

## Execution and reporting

`scripts/run_ci_tests.py` checks that the downloaded plan belongs to the current
commit, then runs the planned module tasks with class filters where applicable.
Failures stop execution and block publication. If every new failing test report
identifies a Robolectric Android runtime download rejected by Maven Central with
HTTP 429, the selected tests retry once after 60 seconds; a repeated failure or
any assertion failure still blocks publication. The runtime cache restores
previous jars and saves an expanded cache after successful main-branch tests
when new jars were downloaded, instead of keeping an immutable incomplete cache.
GitHub Actions uses the [Google-hosted Maven Central mirror](https://docs.cloud.google.com/docs/buildpacks/java#google_cloud_hosted_maven_central_mirror)
for Robolectric runtime downloads; dependency coordinates and Robolectric's
integrity checks are unchanged. Local test defaults are unchanged.
Application changes cannot pass
with an empty test plan. Gradle's failure when a class filter matches no tests
is retained.

The validation job runs repository checks, the settings key contract and planned
unit tests. Main also runs the standalone targets in parallel. If only tests
change, validation runs without APK assembly or publication. Application changes
start APK assembly and main lint in parallel with validation.

Large module-wide TalkBack test selections run in two GitHub Actions shards. Each selected
TalkBack test class is assigned to one shard. Smaller module tasks run once in the final shard.
Focused selections keep a single job.

APK assembly, validation and main lint run in parallel. The build runner keeps
signed APKs locally and uploads directly to the VPS only after successful build,
signature checks and the required jobs of the same run attempt. Main requires
all standalone targets, lint and applicable artifact-cleanup jobs to pass as
well. A partial rerun
that lacks the required current-attempt results needs a full workflow rerun.
After a VPS outage, confirm publication readiness and that the catalog endpoint
is reachable before rerunning the complete workflow; an unauthenticated catalog
request must remain denied.
The beta channel skips Android tests only when the plan explicitly selects none.
No signed APK is uploaded as a GitHub Actions artifact.
Lint runs independently, uses Gradle caching on main, and records its outcome in
the Actions summary. Lint failures block main publication and retain available
reports and logs.
The selector's own Python tests run in CI when its scripts or
workflow change. Gradle caches are restored separately on each runner, so
parallelization can trade more runner usage for a shorter elapsed build time.
No builds, tests, lint or packaging run on the coding machine.

Documentation changes need no `[skip ci]` marker. The plan job confirms their
scope and skips application work automatically. A documentation commit after
an unpublished application change still validates and publishes that pending
application change.

## Limits and maintenance

Beta selection is a source-reference heuristic, not a complete runtime dependency
analysis. Reflection, script dispatch and indirect behavior can break tests that
per-change selection does not run; main application validation and nightly runs
cover every discovered test module. When introducing such a dependency,
extend the feature groups and their CI tests, or retain the module fallback.
Review the selection reasons for resource and manifest changes. The application build also runs the Spatial debug unit tests during payload verification.

The class counts in the plan describe discovered classes, not executed test
methods. Use the actual test logs and reports when reporting test results.
A focused green run verifies its selected coverage; it does not claim the
unselected tests passed. Test compilation and dependency setup can still involve
more source files than the test classes executed, and build and lint time remain.

## Failure evidence

Read the matching logs before diagnosing a failed run.

| Job | Artifact |
| --- | --- |
| Plan or build | `gradle-log-tail` |
| Tests | `gradle-log-tail-tests-shard-N` and `test-reports-shard-N` for the affected shard |
| Lint | `gradle-log-tail-lint` and the available lint reports |

Record the run, revision, selected and executed tests, any skipped work and
lint outcome in the [delivery record](work-templates.md#6-delivery-record).
The scheduled run covers discovered unit-test modules and the four standalone
targets. Device tests need separate evidence.
