# Interface and experience guidelines

These rules govern every new or changed piece of user interface in this fork of
Meridian. A feature that breaks them is not done, even if it builds.

## Clarify behavior before implementation

For a requested feature, ask the owner about the relevant actions, navigation,
feedback, defaults, accessibility and failure behavior one question at a time.
Wait for each answer, then summarize the agreed behavior and acceptance criteria.
Begin implementation only after explicit approval, as required by
[CONTRIBUTING.md](../CONTRIBUTING.md#feature-clarification-and-approval).
Choose only tests relevant to the approved change and its affected interactions.

## Settings organization

- Keep Updates first on the main settings screen.
- The main screen contains navigation entries only. Controls belong inside their
  related settings pages.
- The Navigation landing page also contains topic links only. Do not mix direct
  controls with links to other navigation topics.
- Keep backup, restore and application reset together under **Nâng cao → Sao lưu và đặt lại**. Keep a single link there.
- Place each setting with the task it affects. Avoid catch-all screens such as
  Verbosity when their controls belong to several different tasks.
- A nested page must configure its parent topic directly. Remove pages that only
  add an unnecessary navigation step.

## Labels

- Every interactive element **must** have an accessibility label. No exceptions:
  a feature whose controls are missing labels is not finished.
- A label is a **name only**, and the name must fully express the element's
  function.
- Do **not** add a separate description or hint that repeats what the name
  already says. Verbose, redundant descriptions are a defect, not a help.

Examples:

- Right: a button named "Gửi tin nhắn".
- Wrong: a button named "Máy bay giấy" — the name describes the icon, not the
  function.
- Wrong: a button named "Gửi tin nhắn" plus a description "Nút gửi tin nhắn,
  chạm để gửi tin nhắn" — the description only repeats the name.

## Button acceptance tests

Use one button for one action. A text button uses its visible functional name.
Leave duplicate descriptions, hints, tooltips and instructional suffixes out
of the accessibility node. When a compact caption is abbreviated, a single
short accessible name may expand it. Icon-only actions need a functional name.
Keep useful state on controls such as switches separate from the name.

Check what follows the button as well. Move directly to the next action,
input, or distinct section. Do not follow a button with a paragraph, a
stack of captions, or a second focus stop explaining its purpose. Give
necessary status changes their own semantics. Keep help in a separate
help screen when it is needed.

For each new or changed screen, test the expected Vietnamese names and order
on actual accessibility nodes. Verify the number of actionable stops, check
the result of one activation, and check focus after Back or dismissal. Use
CommandsSearchTest, ClipboardHistoryDialogTest and the data repository's
SettingsScreenTest as examples. The XML check covers static attributes only.
The owner verifies actual spoken output and swipe traversal on a phone.

## Spoken announcements

- Keep announcements to the minimum. Announce only when it is truly necessary.
- Keep each announcement as short as possible.
- Never talk over content the user is currently hearing.

## Focus order

- Moving through a screen sequentially must follow the screen's logical reading
  order.
- Review the source of every new or changed screen for logical focus order.
- The owner checks focus order and screen reader behavior on a phone after the
  dev build is available. The coding agent does not perform device testing.

## Gestures

- Add new gestures only within the behavior explicitly approved by the owner.

## State and recovery

Use the [interface review template](work-templates.md#2-interface-and-screen-reader-review).
Record the route, runtime visibility, first focus, forward and reverse order,
and return target. For dynamic lists, preserve the user's current position
when possible. Check dismissal, cancellation and delayed updates. Avoid taking
focus back after the user has moved. Expose roles, checked states and values
through accessibility semantics. Keep them out of the action name.

## Checklist for interface work

- [ ] Every interactive element has a name-only label that fully states its function.
- [ ] No redundant descriptions or hints anywhere.
- [ ] Announcements are minimal and short.
- [ ] Source reviewed for logical focus order, including Back and dismiss.
- [ ] The current value is exposed once. Check saving, cancelling and reopening.
- [ ] Relevant empty, failure and permission states have an accessible next action.
- [ ] Long Vietnamese labels and enlarged text leave controls reachable.

The owner performs the on-device checks after receiving the dev build.
