# Meridian work templates

Host and meridian-data

Use only the sections that apply. A small wording fix may need a single UI row and a short handoff. Keep each decision in one place and link to it from later steps. These forms guide work. They do not change the owner’s approval process or CI configuration.

| Task | Copy these sections |
| --- | --- |
| Define a feature | 1, then 2 when a screen or spoken interaction changes |
| Fix a regression | 3 and the relevant rows from 2 |
| Select automated coverage | 4 |
| Check a build on a phone | 5 |
| Deliver a change or a package | 6 |

## 1. Feature agreement

Investigate the current behavior first. Ask one relevant question at a time and wait for each answer. Use the fields below to record the discussion. Send the completed summary for explicit approval before implementing a feature.

- **Goal** — [Who needs to do what, starting where?]
- **Scope** — [Host, data or both. Name the module, package ID, entry point and affected shared behavior.]
- **Current behavior** — [Reproduction path and source references.]
- **Approved behavior to confirm** — [Trigger → action → observable result. State what stays unchanged.]
- **Data and defaults** — [Fresh install, saved choice, upgrade, restore, cancellation and reset scope as applicable.]
- **Exceptions** — [Relevant failures, permission denial, unavailable dependencies, interruption or retry.]
- **Interaction** — [Link to section 2. Identify any proposed new gesture separately.]
- **Acceptance** — [AC1, AC2 … One observable result per criterion.]
- **Coverage** — [Existing tests to reuse, proposed additions and owner checks.]
- **Open point** — [One question that affects behavior. Omit when resolved.]
- **Decision** — [Pending / approved / needs revision. Record the exact scope and decision reference.]

If a discovery materially changes the agreed scope, return to that decision. Routine implementation choices within the agreement do not need another round.

## 2. Interface and screen-reader review

### Route and focus

- **Screen and owner** — [Route, page responsible for the setting, any search or shortcut routes.]
- **Visibility** — [Device, API, permissions, feature flags and runtime filters. Record a visible and a hidden case when relevant.]
- **First focus** — [Expected target and reason.]
- **Order** — [Forward sequence. Reverse it and check that no interactive row is skipped or visited twice.]
- **Return** — [Back, Cancel, successful action and dialog dismissal. Identify the logical item by a stable key.]
- **Changing content** — [What remains selected when a list refreshes, reorders or removes the focused item? What if the user already moved?]
- **Layout** — [Large text, long Vietnamese labels, headings, touch targets, scrolling and available space.]

For host settings, check the XML, fragment behavior and TalkBackPreferenceFilter together. Keep Updates first. The main and Navigation landing pages should contain topic links. Keep one owning page per setting. Flag any disagreement between the approved route and the current route.

### One row per control

| Order and stable ID | Visible text and accessible name in Vietnamese | Role and state | Action and result | Next focus | Extra announcement |
| --- | --- | --- | --- | --- | --- |
| [1 · ID] | [Functional name] | [Button, switch, heading, slider or other role. Include value if relevant.] | [Action → observable change] | [Target] | [Exact words, or none] |

- [ ] Each interactive element has a functional name. An icon-only control uses the action name, such as “Gửi tin nhắn”.
- [ ] Swipe once past the button. The next stop is the expected control or section. No explanatory text rows follow the button. Include a failing example with extra rows in the regression test.
- [ ] The label omits repeated role, state and instructions. Expose the actual role and state through Android accessibility semantics.
- [ ] A row with a switch has a single intentional action path. One activation changes the setting once. Review separately actionable children individually.
- [ ] A necessary message is brief, occurs once and avoids interrupting current speech. If normal focus feedback conveys the result, omit the extra announcement.
- [ ] Decorative content adds no unnecessary stops. Headings remain useful for orientation.
- [ ] Editing and cancelling preserve unrelated settings. Saving survives reopening when persistence is expected.
- [ ] Any new gesture has an explicit decision reference.

### State transitions

Keep only applicable rows. Record the actual recovery action and destination instead of writing “handles errors”.

| Starting state and action | Expected content or value | Focus and speech | Recovery or next action |
| --- | --- | --- | --- |
| [Open with saved value] | [Value shown] | [Target and state] | [Edit] |
| [Load completes after the user moves] | [Updated content] | [Expected focus retention] | [Continue] |
| [Empty or no match] | [Exact message] | [Expected announcement] | [Clear, change filter or go back] |
| [Missing permission or failed request] | [What remains available] | [Error target] | [Deny again, retry or cancel] |
| [Cancel or Back] | [State preserved] | [Return target] | [Reopen and verify] |

### Worked example A · Search for a command

**Example only.** Start in the host command list with the full group selected. Reuse CommandsSearchTest and the filtering behavior in CommandsFragment.

| ID | Action | Expected result | Evidence to collect |
| --- | --- | --- | --- |
| A1 | Enter “ứng dụng gần đây”, then repeat with “ung dung gan day”. | The previous and next recent-app commands are visible. The previous and next window commands are hidden. | Assert isVisible on matching and unrelated rows. |
| A2 | Enter “khongco-ketqua-123456”, then clear it. | The no-results row appears and then disappears. The available command list returns. | Check the empty row and visible results after each change. |
| A3 | With a query and the assigned-only filter active, recreate the activity. | The query and filter survive. Check visible results against the saved filter. | Extend the existing recreation test where needed. |
| A4 | Use the screen reader while composing Vietnamese text. | Proposed criterion for approval — typing retains focus in the search field, hidden results are skipped and no duplicate prompt interrupts input. | Owner records the focus path and speech heard on the dev APK. |

An object can still be present in the preference tree while hidden. Pair a positive visibility assertion with a negative one. Keep existence checks when the row is actually inserted or removed.

## 3. Regression report

- **Issue and affected version** — [Short title, host build, package ID and version, last known good version if known.]
- **Environment** — [Android version, device, reader state, input method and relevant permissions. Use synthetic data.]
- **Reproduce** — [Starting state → numbered actions → first unexpected change.]
- **Expected** — [Link to a decision or acceptance criterion.]
- **Observed** — [Exact visible result, focus destination and spoken words. Include frequency, for example 2 of 3 attempts.]
- **Impact** — [What the user cannot complete, any data change and available recovery.]
- **Evidence** — [Redacted excerpt, run or artifact. Remove personal data and credentials.]
- **Regression guard** — [Existing test to extend or proposed method. Identify the assertion that would expose the issue.]
- **Retest** — [Fixed build, observed result and remaining uncertainty.]

### Worked example B · Return to a scrolled Launcher drawer

Use this as a test design. It does not report a confirmed defect.

1. Open a long drawer and scroll until a specific application below the first screen is visible. Record its stable identity and scroll position.
2. Launch it, return to Launcher and confirm that the drawer restores the same item and scroll position. Back should then show Home.
3. Repeat with an explicit Home action. The drawer should stay closed.
4. Repeat from a filtered result using “cai dat”. The query should survive the return. Back clears the filter and restores the full drawer.
5. On a phone, separately record the item spoken after returning. A visible item alone cannot establish accessibility focus.

Reuse LauncherDrawerTraversalTest with LauncherDrawerQueryTest fixtures. LauncherDrawerReturnTest covers return-state logic. Record the Robolectric cases as **unverified** until an execution report names them.

## 4. Automated test plan and evidence

Use existing tests first. Keep execution in GitHub Actions. Name the class and method or module task, its selection mechanism and the evidence that it actually ran.

| Criterion | Starting data and action | Expected observable result | Test and runner | How CI selects it | Actual result and report |
| --- | --- | --- | --- | --- | --- |
| [AC1] | [Arrange and act] | [One precise assertion] | [Full class or script] | [Changed path, task, explicit filter or missing step] | [Pending, passed, failed, skipped or blocked + link] |

- **Shared impact** — [Affected callers, features, consumers, stored keys or migrations. Give a reason for widening.]
- **Boundary** — [One relevant negative case, interruption, stale callback or permission transition.]
- **Coverage gap** — [Existing test without a runner, device-only behavior or untested configuration.]
- **Failure evidence** — [Run, job, shard, first useful error and artifact. If inaccessible, record what was unavailable.]

### Pick the relevant execution path

| Change | Evidence to inspect |
| --- | --- |
| Host code or resource | Selection summary, test-plan artifact, selected tasks, actual per-shard reports and any additional build checks. Reconcile differences. |
| Host documentation or tests only | Check the actual comparison baseline. Unpublished application changes can broaden the plan. Avoid a skip marker. |
| Data app or keyboard | Confirm the selected package, checked-out or archived source, test commands, report and compatibility check in build-plugins. |
| Launcher | Inspect the dedicated build-launcher workflow. Confirm the named test is reached there, including any required Android fixtures. |
| Feature or shared runtime | Inspect build-features, selector and payload tests, consumer set, module results and any host integration tests. Record both revisions when they interact. |

For a failing run, inspect the matching logs before diagnosing or retrying. For the host, test failures use gradle-log-tail-tests-shard-N, selection or build failures use gradle-log-tail, and lint failures use gradle-log-tail-lint. A green selection job alone gives no execution count.

## 5. Owner’s phone check

Send only the scenarios relevant to the change. The owner supplies the actual observations. Leave the status pending until evidence is available.

- **Build under test** — [Dev link and build number. Include Store package, version and required host API where relevant.]
- **Setup** — [Android version, device, reader, language, text size, input or output device, starting data and permissions.]
- **Reset between attempts** — [How to restore the starting state without deleting unrelated data.]

| ID | Steps | Expected focus, words and data | Actual observation | Status |
| --- | --- | --- | --- | --- |
| [AC1] | [Open, swipe forward and back] | [Sequence and state] | [Owner fills in] | Pending |
| [AC2] | [Activate once, leave and reopen] | [One action and correct stored value] | [Owner fills in] | Pending |
| [AC3] | [Cancel, deny or retry if relevant] | [Recovery path and no unintended change] | [Owner fills in] | Pending |

Use Passed, Failed, Blocked or Not applicable with a reason. On failure, record what was heard verbatim and the first unexpected focus target. Link the regression report.

## 6. Delivery record

Use one line per repository and one row per output. Mark device checks separately from source review and CI.

- **Agreed scope** — [Decision reference, brief change and unaffected behavior.]
- **Source review** — [Repository, branch, commit link, diff reviewed, key files and UI review outcome.]
- **CI** — [Run link per revision, selected tests, actual results, skipped work, lint status and coverage limits.]
- **Cross-repository dependency** — [Host SHA or published SDK, pinned or current data SHA, minimum compatible API and consumer IDs.]

| Output | Required evidence | Actual result |
| --- | --- | --- |
| Host application | Successful CI and published dev release matching the reviewed commit | [Links and build number] |
| Host documentation | Published files on master and plan outcome, including any pending application work | [Links and explanation] |
| Tests only | Validation evidence and publication decision | [Run link and outcome] |
| Data module | Selected ID, source revision, package version, compatibility verification and catalog entry | [Package and catalog, or documented unchanged payload where supported] |

- **Owner verification** — [Pending / completed, device build and relevant steps from section 5.]
- **Remaining decisions or risks** — [Only unresolved items, each with its consequence.]

A task can have a published dev build while phone observations are still pending. Do not describe the phone checks as passed until the owner confirms them.

## Reference points

- [Host agreements](https://github.com/manh212/pkg-7f3c9a2e/blob/master/CONTRIBUTING.md), [interface rules](https://github.com/manh212/pkg-7f3c9a2e/blob/master/docs/ux-guidelines.md) and [test selection](https://github.com/manh212/pkg-7f3c9a2e/blob/master/docs/ci-testing.md).
- [Command visibility cases](https://github.com/manh212/pkg-7f3c9a2e/blob/master/talkback/src/test/java/com/google/android/accessibility/talkback/commands/CommandsSearchTest.kt#L121-L133) and [DocBao screen assertions](https://github.com/manh212/meridian-data/blob/master/apps/meridian_docbao/src/test/java/com/audiobook/blind/SettingsScreenTest.java#L80-L163).
- [Launcher return and filter cases](https://github.com/manh212/meridian-data/blob/master/apps/meridian_launcher/src/test/java/com/ngocnhi/meridian/LauncherDrawerTraversalTest.java#L107-L161) and [Launcher workflow](https://github.com/manh212/meridian-data/blob/master/.github/workflows/build-launcher.yml#L28-L88).
- [Feature selection](https://github.com/manh212/meridian-data/blob/master/scripts/select_feature_targets.py), [plugin validation](https://github.com/manh212/meridian-data/blob/master/.github/workflows/build-plugins.yml) and [device scenarios for live assistants](https://github.com/manh212/meridian-data/blob/master/docs/live-assistants.md).

Check the current revisions before applying a template to a release.
