# Android vault, recovery and backups

The Android formats are separate from desktop backups. The Android device
lock, optional vault passphrase and portable-document password are different
protections. **Make a separate encrypted document before enabling a passphrase,
uninstalling the app, changing devices, resetting the phone or changing the
device lock.** Losing access to the Android Keystore can make the local copies
unreadable even with a recovery key.

## Before making changes

1. In Data & backups, create an encrypted document and choose its destination
   with Android's document picker. Keep its password separately. A success
   message means that the app could read back the same encrypted bytes, not
   that a cloud provider has finished syncing them.
2. Switch to **This phone**, disconnect remote sessions and finish pending
   jobs. This is the only workspace for restore reviews, restores and changes
   to vault protection. A Termux or SSH workspace cannot be the destination.
3. To check a backup, open it for review, verify the summary, then cancel.
   Review alone changes nothing. The confirmation expires after three minutes;
   leaving the screen or switching workspaces requires a new review.

## Optional passphrase

The original SLA1 vault already wraps its data key with a hardware-backed
Android Keystore key. Enabling the optional passphrase creates an SLA2
generation with a new random data key. A fresh device verification and the
passphrase are needed to unlock. There is no in-app control to downgrade SLA2.

Write the 32-character, single-display recovery key down while offline and
verify it in full. Do not send it to anyone. The review expires after three
minutes. A cancellation, challenge failure or mismatched code does not
activate a staged key. A replacement keeps the old key valid until the new
key is confirmed. A password change leaves the recovery key intact.

From the locked screen, recovery checks that same installation's recovery
key and device authentication before replacing the password slot. Recovery
does not open a session. Use the new passphrase for a normal login. After an
uncertain write, keep both sets of credentials and check access.

## What is and is not backed up

- **Daily device copies:** opt-in; triggered on a successful unlock, no more
  often than every 24 hours. Seven verified copies are retained. Restore
  saves a separate encrypted pre-restore copy, not part of the seven.
  These files are private to the installation, not portable or independent
  recovery methods.
- **Enabling SLA2:** reseals verified managed copies and the pre-restore file
  under the new data key before promotion. A malformed managed file prevents
  activation. The previous active SLA1 file is retired. Earlier encrypted
  migration files, older copies and external documents keep their own
  protection; they are not securely erased by this operation.
- **Portable Android SLAB v1:** up to 16 MiB; includes supported hosts,
  projects, commands and scripts. Launcher navigation shortcuts are local
  preferences, not part of this export. Identity credentials are
  excluded by default, with separate opt-in at export and import. Saved
  commands, paths and text can still be sensitive. Excludes device keys,
  trust grants, logs, desktop destinations, Docker state, HTTP history and
  unrelated preferences. It does not copy a server's files or installed
  Termux packages. Keep original document passwords after rotating factors.
- **Restore:** replaces rather than merges, resets to the phone workspace,
  clears recent actions and requires renewed SSH trust. It never executes
  imported commands. Review any restored text before running it. No backup
  stores the SLA2 password/recovery slot file. Older snapshots cannot
  directly restore a retired passphrase.

## Implementation and checks

The fixed [Argon2id profile](https://www.rfc-editor.org/rfc/rfc9106.html#section-4)
uses 64 MiB, three iterations, four lanes and independent 128-bit salts.
SLA2 supplies a separate random secret through the Argon2 library's secret
parameter, wrapped using an authentication-required hardware-backed
[Android Keystore](https://developer.android.com/privacy-and-security/keystore)
key. XChaCha20-Poly1305 protects the data and the two role-bound key slots.
The slot index is separately authenticated. Activating the new private
directory is a single rename; missing, damaged or unknown protected files
never select the legacy opener. This is not a hardware rollback counter
against an attacker able to replace the entire app-private filesystem.

Run the core Rust tests and `sh android/tools/vault-smoke.sh` after the debug
bindings have been built. The latter uses disposable software AES keys in
separate host JVMs and cannot certify Android hardware. It also checks that a
review created on This phone cannot be used after switching to Termux.

For the optional Android 36 host UI tests, set `LAUNCHER_HOST_CORE` to the
absolute path of the matching host-built Rust library (never the Android
library). With JDK 21 and the Android toolchain available, run from `android/`:

```sh
./gradlew -PlauncherUiTests=true :app:testDebugUnitTest \
  --tests '*VaultUnlockRoboTest' --tests '*BackupRoboTest'
```

The backup fixture uses a simulated picker and an unopened vault. Without
the host library that fixture is skipped. On a disposable device, check:

- Enrollment, cancellation, expiration, full key re-entry and fresh unlock.
- Password changes and recovery rotation, including refusal of old factors.
- Background, rotation and task-switcher privacy during entry and reveal.
- Auth cancellation, a device without a secure lock, and a denied or
  unavailable storage provider. Confirm no credentials appear in logs.
- Export and restore with and without identities, followed by fresh unlock
  and renewed host trust. Do not use real credentials for these checks.
