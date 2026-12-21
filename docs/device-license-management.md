# Account activation on the VPS

The user opens Cài đặt → Cập nhật → Tài khoản. Registration and explicit login use a username, password and single-use device proof. The service refreshes the account session using the Android Keystore key. Only the device identifier and username are stored in app preferences. The server controls trials and license expiry. Never transfer a paid account based on a display name. Basic reading and touch navigation do not require a network connection.

## Configuration

The kich-hoat pilot profile uses the IP HTTPS origin verified by the owner on the phone. The address is public configuration. Keep the account pilot closed until the owner is ready to test from the same trusted network. For other environments set MERIDIAN_API_ORIGIN to the verified HTTPS origin in the build environment or Actions variables. This is a public endpoint, never a credential. A build with the reserved invalid hostname refuses network access. Configure the origin before producing an installable integration build. Never put credentials or private keys in that file. The community service uses separate limited sessions. Install the server module and test trust, account, access revocation and recovery before distributing an APK.

Meridian VPS Manager administers accounts. Use the community administration page over the existing private connection to authorize the UID copied on the Meridian Admin phone. Only authorize a key you control. For support staff use the separate support role. Community credentials have no VPS management rights.

No GitHub repository provides account data. The meridian-data project is the only source for application release and Store downloads. Keep current installations and signing identities until a restored backup and a verified migration have been demonstrated.

See [migration checks](vps-migration-inventory.md).

Version 4 accepts new usernames and passwords of 3–30 characters. Preserve login for historical longer credentials. The server applies account-level attempt throttling. The public service can be enabled permanently by the owner; access can be paused in Meridian VPS Manager.
