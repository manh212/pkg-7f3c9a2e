# Private VPS distribution (main)

Owner decision: keep both development repositories, but remove them from
customer distribution. The protocol introduced in server version 8 uses the Store
Ed25519 public key fingerprint
8e28b5dbac8c5a5353c36b158a745112b88fa7860da3fb99d75101cc7ebc9927.

The phone updater selects the VPS version code, verifies the version-bound
signed manifest bytes with the pinned public key, and checks every APK
byte against the signed size and SHA-256. It checks the official APK signing
certificate and the archive's version before handing the result to Android.
The current VPS publication protocol publishes one phone channel; no watch
APK is offered and the server does not yet deliver release-note text.

The Store verifies signed catalog metadata and re-fetches signed file
metadata immediately before each MPK transfer, uses a current account
session, refuses redirects and checks the downloaded bytes. The currency
model uses the same authenticated distribution route. Existing installed
features and user data are not deleted. Public APK checks do not depend on an
active account. An unavailable or revoked account cannot download Store files.
The existing public source and relink companion access remains separate.

CI tests run for the source changes. The package audit scans APK entries for
the two known development repository identifiers, including the legacy
encoded Data identifier. It does not prove that a source repository cannot
be discovered through old APKs, old public releases, source archives, forks
or third-party caches. Before making repositories private, verify all
remaining resource and companion URLs, archive any required matching
license/source materials, verify a signed build published to the VPS,
test account and Store transfers on a phone, and test private cross-repo CI.
Do not delete repository history or disable old download paths prematurely.

The trusted branch retrieves the published baseline through the authenticated
VPS CI route. Missing or unrelated baselines deliberately broaden test selection.
Other branches validate without VPS publication or GitHub release fallback.

## Public development repository cleanup

The owner keeps the Android source repository public for Actions capacity.
Only `main` publishes builds through OIDC. Validation branches and tags
do not upload APK archives or publish APKs or host SDK assets to GitHub Releases.
The Build workflow does not upload the redundant `meridian-apk` archive.
The legacy administrator application is built and verified in its own workflow
but is not uploaded as a public APK archive. Meridian Manager on the server is
unaffected. Its `apks` archive has a one-day expiry and is removed
after successful, verified VPS publication; unsuccessful uploads retain the
archive for diagnostics and recovery.

After confirming an authenticated published VPS baseline, the historical
cleanup job deletes only the old APK attachments from public `dev` and
`v1.0` releases, plus obsolete `apks`, `meridian-apk`, `Meridian-Admin-APK` and plaintext R8 mapping
artifacts from completed runs. Recent APK artifacts get a one-hour grace
period. The bounded cleanup honors GitHub API rate limits and continues on
subsequent trusted branch builds. It reports deleted and deferred counts.
Source/relink companion assets, Git tags, source history, encrypted mappings,
test plans and diagnostic reports remain intact. Cleanup is limited to the
public host repository and does not modify the VPS, signing keys or either
private repository.

The public repository, historical commits, release records and external
copies can still expose project identifiers; cleanup is not a mechanism
for making public source confidential.


## Branch migration

The owner-approved migration uses `main` as the sole OIDC publication
branch after the server version 38 update is verified. `beta` preserves the
previous `master` history and is validation-only; `kich-hoat` retains
historical source. Branch migration updates the publication workflow, CI
client, cleanup guard and version checks together, without changing the
build-number base or signing keys. Do not delete any old ref or declare the
migration complete before verified publication from `main`.
