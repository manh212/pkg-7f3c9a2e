# Feedback, manual diagnostics and support roles

The application settings have a main navigation entry named **Nhật ký và báo lỗi**.
It contains the existing debug logging switch, local diagnostics export, copy and
delete actions, plus feedback composition, **Gửi nhật ký mới nhất**, the support
inbox and the pending outbox. These diagnostics controls no longer live in Help.
The registration screen also opens the support inbox. A valid license is not
required: new, expired, suspended and revoked installations can contact support.

## Sending and replying

Users enter a subject and feedback or bug description. Reproduction steps are
optional. The app includes its version, Android version and the stable hashed
device request, so the administrator can relate the report to a license without
publishing the person's name on GitHub. The display name is remembered locally.

Attaching diagnostics is manual. The attachment switch starts off for ordinary
feedback. **Gửi nhật ký mới nhất** opens a composer with attachment selected;
it still requires the user to press **Gửi**. Users can preview the attachment.
There are no automatic crash uploads or background log collection for support.

The attachment is exactly the UTF-8 output of the existing full diagnostics
export, without an additional content filter, trimming or silent truncation.
The file limit is 10 MB (10,485,760 UTF-8 bytes), not a character count. A larger
export is rejected with an explanation; the user can still use the existing
local export action. Full diagnostics can include spoken text, screen content,
identifiers, credentials appearing in log messages and other personal information.
The composer explains this before the user chooses to send and offers a paginated
preview. The existing export's own collection behavior remains unchanged.

A larger unfiltered export retains the available diagnostic history; it cannot
reconstruct an error that was never logged. For troubleshooting, enable debug
logging, reproduce the issue and prepare/send diagnostics promptly. This change
does not introduce automatic recording or uploading of new kinds of screen data.

Pressing Send persists the explicitly selected content in an AES-GCM encrypted
outbox protected by Android Keystore. Large attachments are encrypted in separate
private files, while preferences and saved activity state contain only file IDs.
It holds up to 20 pending messages. Abandoned temporary files older than one day
are cleaned up, while queued attachments and the active composer file are retained. Android
JobScheduler retries that content when a network becomes available, including
after a restart. A user can cancel a waiting item; an attempt already sending
cannot be cancelled. Cancelling a future retry does not recall data that the
server already accepted. Stable message IDs prevent duplicate messages after a
lost response. A failed attempt keeps the local content and displays its error.

Users see only their own conversations and may reply. While the application
accessibility service is active, a separate installation key session polls for new replies. The community service checks ticket ownership, support roles and attachment access on each request. Only the owner can assign staff. Staff can reply and update a case but cannot use the owner cleanup operation.
