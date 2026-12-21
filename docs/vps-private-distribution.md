# Private VPS distribution cutover (kich-hoat)

Owner decision: keep both development repositories, but remove them from
customer distribution. Server version 8 is installed, with the Store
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

The old public commit-based CI planning baseline is no longer available
after server v8. Missing baseline deliberately broadens test selection.
A separate authenticated CI-only baseline can restore narrow selection.
