# Agent instructions

These instructions apply throughout this repository.

Before starting any task, read the current versions of:

1. [MERIDIAN-WORKFLOW.md](MERIDIAN-WORKFLOW.md) for the shared 3-repository ecosystem workflow (`pkg-7f3c9a2e`, `pkg-3b9e6f20`, `probable-funicular`), `main`/`beta` channels, CI gates, and VPS constraints.
2. [CONTRIBUTING.md](CONTRIBUTING.md) for the complete working agreements.
3. [README.md](README.md), especially Development workflow, for project context
   and delivery expectations.
4. [docs/ux-guidelines.md](docs/ux-guidelines.md) for interface and accessibility
   requirements.

Use the repository's current guidance instead of relying on earlier conversations.
`CONTRIBUTING.md` and `MERIDIAN-WORKFLOW.md` are the sources of truth for the
working agreements; this file is the starting point for discovering them.

Use the applicable [work templates](docs/work-templates.md). Keep source review,
CI results and owner observations separate.

## Workflow essentials

- For every user-facing change, add a uniquely named UTF-8 `release-notes/<date>-<slug>.txt`
  entry containing accurate, concise Vietnamese descriptions of the observable changes.
  Do not include internal refactors, test details, credentials, or fixes to regressions introduced
  only within the same development work. Never edit or reuse a published note ID; add a new note
  for a new change. GitHub Actions aggregates the entries from the checked-out revision and
  sends them only with a verified publication. Official releases track the last beta promotion
  independently from the last VPS-confirmed stable commit; direct main hotfixes must not reset
  the beta promotion baseline. Preserve Git ancestry when merging beta to main. Send only new
  note files and English commit subjects and bodies not previously published on stable.
  Every commit must have a descriptive English body. The server groups
  and deduplicates notes by release version and channel. Administrators can revise the displayed
  text without changing source history.


- Before implementing any requested feature, clarify its related behavior with
  the owner. Ask one question at a time, wait for each answer, and continue until
  the behavior, scope, edge cases and acceptance criteria are clear. Summarize
  the agreed behavior and wait for explicit approval before implementation.
  Read-only investigation may support these questions. Do not treat silence or
  the initial feature request as approval of an unconfirmed design.
- On `beta`, keep the existing related-test selection, including affected
  shared behavior. On `main`, run all discovered Android unit test modules,
  repository Python tests and standalone test targets for application validation.
  GitHub Actions selects and reports coverage using `scripts/select_ci_tests.py`.
  Review the run's test-selection summary and artifact.
- Write clear code without adding code comments. Keep code identifiers,
  documentation and commit messages in English. Write new or changed interface
  text in Vietnamese; unrelated existing text does not need to be converted.
- **Branches (`main` and `beta`):**
  - `main` is the stable release branch for all users (full R8, all automated tests, mandatory lint, Store compatibility check, and direct publication to the VPS `host` channel).
  - `beta` is the fast developer testing channel (`-Pmeridian.fastBeta=true` with R8 disabled and the same signing key for in-place install, `versionCode` locked to `origin/main` commit count in `version.gradle`, and direct publication to the developer-only `/api/v1/distribution/file/update-beta.json` & `meridian-beta.apk` channel).
  - The stable version name is set in `version.gradle` (starting at `2027.1`); beta uses `<version>-dev.<sequence>`, resetting the sequence on a new base version and its promotion to main. The internal Android version code is not reset.
  - Every push to `main` is automatically synced to `beta` by `.github/workflows/sync-beta.yml`. Do not use `kich-hoat` or create pull requests/feature branches unless requested.
- **Strict publish gate:** Never publish an APK to VPS if required validation fails. Both channels keep signed APKs on the build runner and publish only after their required jobs pass; no APK is uploaded as a public Actions artifact.
- **TalkBackService dialogs:** Any `AlertDialog` opened from `TalkBackService` (non-Activity context) must use `MaterialComponentUtils.alertDialogBuilder(ContextThemeWrapper(context, R.style.TalkbackBaseTheme))` and safe error handling so it never crashes the screen reader.
- **Developer-only beta toggle:** `pref_dev_builds_key` must only be visible to accounts with the `developer` role and automatically forced off for non-developers.
- Follow CI for the pushed commit. On failure, read the [logs for the failed job](docs/ci-testing.md#failure-evidence) and job logs/annotations before diagnosing. Fix the cause, push again and follow CI until it succeeds.
- For application changes on `main` or `beta`, confirm both CI success and successful publication to the VPS for the pushed commit before reporting completion.
- Documentation-only changes need source and diff review, then confirmation that the updated files are on `main` and CI selected no application work. Do not add `[skip ci]`; the selection job skips application tests, build and release automatically.
- Follow [docs/ci-testing.md](docs/ci-testing.md) for automatic test selection, comparison baselines, broadening rules and coverage limitations.
- Create stable releases and review or synchronize upstream changes only when the owner explicitly requests them.
