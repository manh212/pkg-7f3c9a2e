# Contributing to this fork

This repository contains the Android application.
The rules below govern all work in this fork.
They were set by the fork's owner; change them by editing this file, not by making
exceptions.

## Ground rules

1. **Language.** Code identifiers, commit messages and documentation remain in
   English. From now on, write new or changed user interface text in Vietnamese;
   an English translation is not required. Existing interface text outside the
   change's scope does not need to be converted.
2. **Comments.** Do not add comments to code. Write clear, self-explanatory code.
3. **Where changes go.** Edit upstream code directly when a feature needs it.
   There is no requirement to isolate this fork's changes into separate files or
   modules. In exchange, upstream syncs may need manual conflict resolution.
4. **Definition of done.** Write and review the code, push it, and monitor GitHub
   Actions for that commit. GitHub Actions runs the repository checks, builds,
   selected tests on beta, all automated tests and mandatory lint on main,
   signing and packaging. Do not run builds, tests,
   lint or packaging on the coding machine. If CI fails, read the failure output,
   fix the cause and push again until it succeeds. Issues already recorded in
   `lint-baseline.xml` are allowed. For `main`, completion also requires the
   APK to be published successfully to the VPS for application changes. Changes
   limited to documentation follow the exception under Test scope. Then report
   the result to the owner.
5. **Branches.** Use `beta` for approved development and testing; publish only
   to its developer-only channel. Advance `main` for official releases only
   when the owner explicitly requests it. Main synchronizes back to beta.
   Do not create feature branches or pull requests unless requested. Fix CI
   failures on the approved branch.
6. **Interface work.** Any change that adds or alters user interface must also
   follow [docs/ux-guidelines.md](docs/ux-guidelines.md).

## Release notes and commit descriptions

- For every user-facing change in this repository, write a new UTF-8
  `release-notes/<date>-<slug>.txt` entry during the work, before committing.
  Describe the observable change accurately in concise, approachable Vietnamese:
  what is new, what changed, or what existing problem was fixed. Omit internal
  implementation details, tests, and regressions introduced and fixed during
  the same work. Never reuse or edit the ID of a published note.
- Keep commit messages in English. A short subject is fine, but every commit
  must include a non-empty, concise description in its body. Describe what
  changed and, where applicable, why it matters to users, with enough context
  for AI to prepare release notes.
- These are working agreements for the host application repository only. Do
  not add a GitHub Actions check or publication gate for missing release notes.
  Stable releases maintain two independent baselines: the last VPS-confirmed
  stable commit and the last beta promotion contained in that confirmed commit.
  Before syncing main back to beta, the sync workflow records the observed
  promotion (or absence of a promotion) in an immutable Git tag keyed by the
  pushed main commit. A failed or unconfirmed publication cannot advance the
  confirmed promotion baseline, and direct main hotfixes do not move it.
  Preserve Git ancestry when promoting beta (fast-forward or true merge; do
  not squash or rebase the promoted commits). The publisher sends newly added
  note files and the subject and body of new non-merge commits, excluding
  commits already included in any previous stable publication, including
  hotfixes. If promotion records are unavailable, use the verified stable Git
  range, never guessed history. If the stable baseline cannot be verified, no
  historical content is sent. The server uses the new written Vietnamese notes
  if AI fails.

## Feature clarification and approval

Before implementing a feature requested by the owner, investigate the existing
code as needed to ask informed questions about how the feature should work.
Ask one question at a time and wait for the owner's answer before asking the
next. Clarify the relevant triggers, user actions, inputs, outputs, defaults,
settings, interactions with existing features, stored data, failure behavior,
accessibility and acceptance criteria. Cover what applies to the feature rather
than asking irrelevant questions from a fixed checklist.

Once the answers are clear, summarize the intended behavior, implementation scope
and relevant test coverage for review. Wait for the owner's explicit agreement
before writing or changing implementation code. A feature request starts this
clarification process; it is not approval of details that have not been agreed.
Silence is not agreement. If a later discovery materially changes the agreed
behavior or scope, clarify that change and obtain approval before implementing it.
Routine implementation decisions and CI fixes within the approved behavior do
not require repeated approval.

Use the relevant [work templates](docs/work-templates.md) to record decisions,
observable acceptance criteria, test evidence and device checks. Keep short
changes concise. Ask only about behavior that remains unclear.

## Test scope

- On beta, run only tests related to the approved change, including regression
  coverage for affected shared behavior. Broaden only for relevant dependencies,
  failures or shared changes. A focused green run is not a full-suite result.
- Main application validation requires all discovered Android unit-test modules,
  repository Python tests and standalone test targets. Main publication also
  requires lint and every applicable build, compatibility and security check.
  A failed, cancelled, missing or unexpectedly skipped required job blocks release.
- Keep automated execution in GitHub Actions. Do not run tests, builds, lint or
  packaging on the coding machine. App builds, signing and publication still
  follow the existing delivery rules for application changes.
- GitHub Actions uses `scripts/select_ci_tests.py` to select tests automatically.
  Review its summary and `test-plan` artifact after pushing. Uncertain changes
  automatically broaden to the affected modules and their consumers. Shared
  build and CI changes can require every test module. See
  [Automatic CI test selection](docs/ci-testing.md) for the rules and limits.
- Documentation-only edits do not require application tests, an APK build or a
  dev release. Review their content, links and diff, push them to `main` and
  verify the published files and the CI selection result. Do not add `[skip ci]`:
  CI automatically skips application work for documentation-only changes.
  Unpublished application changes from an earlier push still need validation
  and publication even when the newest commit changes only documentation.

## Working agreements

- After the required feature approval, review the code and diff, push to the
  approved branch and monitor CI and its channel publication. Never promote
  beta to main without the owner's explicit approval. Read failure evidence and
  fix forward on the approved branch.
- GitHub Actions runs `scripts/pre-push-check.sh` and
  `scripts/check_settings_key_contract.py` for pushes to `main` and pull
  requests when application work is selected. These checks are not required on
  the coding machine. Fix failures reported by CI and push
  the correction.
- Reading the failure log is automatic, never optional, on every failed
  build — on a branch or on `main`. Before diagnosing or changing
  anything, read the failed job's [diagnostic artifacts](docs/ci-testing.md#failure-evidence),
  any applicable pull request failure summary, and the job log or annotations
  when the tail does not establish the cause. Never guess at a cause while a log
  exists unread, and never re-run blind. If a needed log is genuinely
  unreachable from where you work, say exactly that in your handoff
  instead of speculating. Never add temporary hooks or workflow steps to
  extract logs; the artifact is the standing route.
- When removing a string resource, delete it from every locale file (all
  `values-*` directories), or the `ExtraTranslation` lint fails. New or changed
  interface strings only need Vietnamese. Keep default resources valid and
  satisfy the Vietnamese coverage check without requiring English wording;
  record missing translations for other languages in `lint-baseline.xml`.
- When counting or auditing settings rows, reconcile the XML with the runtime
  `TalkBackPreferenceFilter`: some rows are hidden at runtime, so XML alone
  gives the wrong count.
- After any scripted bulk edit, inspect the actual diff and confirm it contains
  only the intended change. If a script misfires, rebuild the file from the
  original and re-apply the change with exact-match replacements.
- After a failed or interrupted merge attempt, verify the pull request state
  and the head of `main` before retrying.

## Syncing with upstream

- Review upstream changes and sync only when the owner requests it. Do not
  initiate upstream syncs automatically. When requested, prefer small steps
  rather than one large jump.
- After every sync, verify that `.github/workflows/build.yml` still carries this
  fork's own `SANDFLY_CERT_SHA256` value, and that the Actions secrets
  `SANDFLY_KEYSTORE_BASE64` and `SANDFLY_KEY_PASSWORD` are still set.
- The signing keystore and its password are never committed to this repository.

## Builds and releases

- Pushing application changes to `main` builds the app in GitHub Actions and
  publishes the verified APK to the VPS using OIDC after all required checks.
  Beta publishes only to the developer channel; other branches and version tags
  validate without publishing installers. Scheduled validation never publishes
  or accesses VPS publication APIs.
- A successful application task delivers the VPS build. Create a stable release
  only when the owner explicitly requests it.
- The stable version name starts at `2027.1` and changes only when the owner
  changes `meridianVersion` in `version.gradle`. Beta uses
  `<version>-dev.<sequence>` derived from first-parent Git history, beginning at
  zero on a new version and its promotion to main. Rebuilding a commit with the
  same main baseline gives the same sequence; unbuilt commits can cause gaps.
  The internal Android version code remains cumulative and is never reset.
- Builds are signed with this fork's own signing key (stored as Actions secrets),
  so published builds update in place on a device.
