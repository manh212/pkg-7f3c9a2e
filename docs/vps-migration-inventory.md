# Account and distribution migration inventory

Scope of the kich-hoat branch. This is a source review and a cutover checklist. It does not indicate that a new service is live or that any records have moved.

## Service boundaries

- The VPS owns accounts, device binding, trial history, entitlement decisions, owner administration, support, announcements, discussions and private conversations. A catalog, release or GitHub outage must never decide a user's license.
- Use the approved distribution service for APK and module distribution. Never retry against the source repository. Release descriptions, in-app links, cached download jobs and the administration tools must follow the same rule.
- Keep administrative sessions separate from public clients. Do not ship an administrator credential, SSH key, database export, service account or release signing key in the APK, a release asset or source control. Existing owner signing keys stay on their devices.

## Source review

| Area | Evidence in the current sources | Change to verify |
| --- | --- | --- |
| Registration | UpdatesFragment, ActivationActivity, Enrollment | Replace device requests and name/description with a username and password. Keep a direct path to support. |
| License decisions | LicenseRecovery, DeviceLicenseManager, ActivationReminder, SyncCoordinator, CatalogPublisher | Remove catalog publication and recovery, including background jobs. Keep APK signature verification independent of the account session. |
| Community | ForumCommunityService, ForumActivity, ForumNotifications, OwnerChatActivity, ForumAdministration, ForumOwnerChat | Keep discussion and owner chat separate. Enforce authorship, moderator permissions and private mailbox ownership on the server. |
| Support | SupportClient, SupportActivity, SupportJobService, SupportDesk, SupportLogTransfer | Preserve manual consent, encrypted outbox, retries, deduplication and the 10 MiB attachment limit. Do not transfer a queued message to another account. |
| Announcements and retention | AdminAnnouncement, AnnouncementPanel, DataCleanup | Preserve audience, timestamps and read state. Provide an owner-only preview before any cleanup. |
| Shared services | activation/service-assets.gradle, shared REST and event clients, issuer workflow | Retire the old configuration and rules jobs only after all clients and admin tools have replacements. Keep independent signing, integrity and packaging checks. |

### Account contract

Use the existing account API under /api/v1/accounts. Registration and login start with an action-bound challenge. Sign the exact message using the device's Android Keystore P-256 key. Use the session challenge and session operation for refresh. Do not persist the password or bearer token. A protected operation checks its own server authorization. A legacy device token grants no account rights.

The current server starts trials at registration with an administrator-configurable duration. Keep that policy on the server. Preserve the trial ledger, account expiration and device limits across upgrades. Do not automatically reassign evicted devices. Keep basic reading, navigation and access to support when the session expires. Support for an unlicensed installation requires a separate limited identity that cannot access paid operations. A password alone must never grant access to someone else's legacy messages.

### Update paths

1. UpdateChecker and KeyboardCatalog already select data releases. Check every APK download URL, including the move and retry paths. Keep phone and watch assets separate. Accept only expected release assets. A corrupt or unavailable catalog must leave the installed build usable.
2. DistributionEndpoints, GitHubAppProtocol, BrowserConnection, GitHubConnection, StoreManagerPanel and StoreCatalogClient still contain source repository routes or permission requests. Limit store credentials and build listings to the data repository. Remove dual publishing of account records entirely.
3. The host build workflow currently publishes to the source repository before mirroring. Target only the data repository for dev, stable, host SDK and companion downloads. Maintain the build number, signing identity, hash verification, source bundles, relink instructions and attribution. Update the comparison baseline as well. Never publish a branch build over the public dev channel.
4. In the data project, scripts/verify_store_host_compatibility.py fetches the dev APK from the source project. Fetch the APK and compatibility bundle from the same data project and keep the SHA-256 match mandatory. build-features.yml and test-suite.yml separately check out host sources for integration tests. Provide versioned integration fixtures before removing these checkouts. Do not skip those tests.
5. The reviewed data releases include dev build 3738 with the APK and its companion files, plugins-v1 with catalog.json, and host-sdk-v1 with the stubs and compatibility archive. This confirms asset presence only.

## Legacy data inventory

The rule file defines 45 root namespaces. A rule does not prove that any records exist. Count records in a private, read-only export before mapping them. Never infer ownership from display name or a client-supplied device identifier.

| Group | Roots |
| --- | --- |
| Owner and announcements | admins, appAnnouncements |
| Registration and licensing | requests, decisions, licenseEvents, devices |
| Support | supportStaff, supportIndex, supportUsers, supportMessages, supportStates, supportContacts, supportAttachments, supportLogChunks |
| Discussion | forumCategories, forumTopics, forumPosts, forumTopicLikes, forumPostLikes, forumPollVotes, forumPollGuards, forumPinnedPosts, forumPinnedTopics |
| Private conversations | forumChatIndex, forumChats |
| Profiles and identity | forumProfiles, forumIdentity, forumNameHistory, forumLegacyNames, forumMigration, forumEnrollmentIndex, forumDeveloperUid, forumPublicRoles |
| Moderation and notices | forumModerators, forumDeviceBans, forumDailySlots, forumReports, forumModerationArchive, forumDeleteAudit, forumBans, forumEditAudit, forumModerationLog, forumNotices, forumAnnouncements, forumAdminRatings |

## Cutover and rollback

1. Verify the deployed account API version and trusted public HTTPS endpoint. Expose only specified user operations. Keep the management interface private. Rehearse on synthetic data with separate owner, moderator, staff, unlicensed and licensed identities.
2. Dry-run an idempotent import against a separate database. Record source-to-target identifiers, counts, attachment hashes, missing parents and conflicting identities. Require owner review for legacy grants and privileged roles. Keep unmapped private data inaccessible. Never silently issue another trial or discard a paid grant.
3. Verify backup restoration, freeze legacy writes for the final delta, and reconcile counts and hashes again. Record new writes separately during the transition. A rollback must preserve these writes for reconciliation. Do not delete or overwrite the original service as part of a source change.
4. Verify the new APK with a controlled cohort before changing distribution. Old installed clients may still contact legacy services. Retiring a hosted service or deleting production data is a separate operation.

## Acceptance checks

- From Cài đặt → Cập nhật → Tài khoản, reach Tên đăng nhập, Mật khẩu, Đăng nhập, Tạo tài khoản and Hỗ trợ in a predictable order. Return to the invoking row after Back. A pending operation cannot submit twice or steal focus after leaving. Check duplicate username, wrong password, offline use, expiry, reboot and switching devices.
- Verify trial reuse prevention, revocation, blocked devices, token isolation, staff removal, cross-user access denial, private chat separation, poll uniqueness, moderation scope and attachment retry after a lost response. Check that logs are never sent without a user action.
- Verify updates with source repository access denied, data project unavailable, wrong repository asset, old cached URL, invalid checksum and incompatible module. Confirm no source repository traffic, license catalog uploads or old service requests from either application.
- Inspect actual CI selections and reports. Separately record screen-reader observations on a phone. A source review alone is not a passing test.
