# Distribution hardening

Both APKs enable R8 in debug and release builds. The distributed debug APKs are not debuggable. Licensing, shared protocol and administration implementation classes can be renamed, optimized or removed. The main APK also obfuscates its update implementation. Android entry points, framework callbacks and the settings fragment loaded by name are preserved. Existing keep rules outside these areas remain in place to protect reflection and native integrations.

The source profile at `activation/assets/meridian-service.json` remains editable. Both builds generate an encoded asset instead of packaging that plaintext profile. Repository and service addresses use a runtime decoder; its keep rule prevents optimization from folding decoded values into constants while allowing its name to change. The encoding is reversible XOR masking with Base64 transport, not secret-key encryption.

CI inspects DEX mappings and rejects exposed implementation names, plaintext distribution addresses and an unencoded or mismatched service asset before publishing. R8 mapping files are not included in APKs or public artifacts. Tests cover endpoint reconstruction, service configuration validation and existing licensing protocols.

The repository is public. Encoding increases the work needed for a static string search, but URLs remain observable at runtime and in network inspection. A repository rename does not erase Git history, upstream fork relationships, indexed copies or GitHub redirects. It does not provide authorization or replace signature verification. TLS validation, signed policy checks, administrator permissions and APK signing identities remain unchanged.

Update both APKs after a repository rename, especially the administrator app, whose credential-bearing API requests intentionally do not follow redirects. Already installed APKs cannot acquire new endpoint constants without an update. Do not reuse the old repository name while old links depend on GitHub redirects. See [owner setup](activation-recovery.md) and [device administration](device-license-management.md).

## Private R8 mapping retention

The public repository no longer uploads plaintext R8 mapping artifacts. CI deletes older
artifacts whose names begin with `r8-mapping-` on pushes to `master`. CI continues to
use `mapping.txt` locally to verify obfuscation before publishing the APK.

To retain deobfuscation capability for future crash reports, generate a dedicated OpenPGP
key pair on a trusted machine, keep the private key and passphrase outside GitHub, and
configure repository Actions variable `R8_MAPPING_PUBLIC_KEY_B64` with the Base64-encoded
armored public key. For example, export the public key using
`gpg --armor --export <fingerprint> | base64 -w0`. The CI runner then uploads only an
OpenPGP-encrypted `encrypted-r8-mapping-<commit>` artifact, retained for 30 days.
Download it while it is available and store it in a private archive if a longer retention
period is needed. Recover the original mapping offline with
`gpg --decrypt mapping-<commit>.txt.gpg > mapping.txt` and use that exact build's mapping
with Android retrace or crash tooling. Without the public key variable, CI does not
publish or retain a mapping artifact; keep a private archive if deobfuscation is required.

Never store the private key in this public repository or an Actions artifact. Encrypting
mapping does not replace symbol stripping, signature checks or R8. The optional public
key config is intentionally separate from the APK signing key.
