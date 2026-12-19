# Android releases from a branch push

## Before the first push

1. Protect the default branch (`main`) and review changes to both workflows and
   `scripts/release`. Use GitHub-hosted runners. Enable Actions and permit the
   repository token to create annotated tags and releases from the publisher.
   Keep any required repository or organization rules in force.
2. In **Settings → Environments**, create **android-release**. Under deployment
   branches, select **only the default branch**. The signing controller runs there,
   not in the source branch. **Every writer to any branch can submit code for
   signing.** Only use automatic approval if every branch writer is trusted to
   ship the app. Otherwise require an environment reviewer to check the source
   SHA and branch shown in the workflow run name before signing. Do not add the
   keystore or passwords as repository-level secrets.
3. Reuse your release signing key for updates. If this is the first distribution
   and you do not have a key yet, create one **outside the checkout** on a trusted
   machine, and back it and its password up separately. For example:

   ```sh
   keytool -genkeypair -keystore server-launcher.p12 -storetype PKCS12 \
     -alias serverlauncher -keyalg RSA -keysize 3072 -validity 10000
   keytool -exportcert -keystore server-launcher.p12 -alias serverlauncher | sha256sum
   ```

   Put these four **secrets** in the environment:
   - `ANDROID_KEYSTORE_BASE64`: single-line Base64 of the binary keystore, not its path.
   - `ANDROID_KEY_ALIAS`: for the example, `serverlauncher`.
   - `ANDROID_STORE_PASSWORD` and `ANDROID_KEY_PASSWORD`: one line each.
     For the example PKCS12 file use the same password in both.

   Add `ANDROID_CERT_SHA256` as an environment **variable**: the 64 hex digits
   from the second command (or the SHA-256 certificate fingerprint with colons).
   Never paste keys or passwords into an issue, workflow, commit or chat.
4. Keep both workflows and `scripts/release/` on the protected default
   branch. Signing and publishing use only that branch's scripts.
   Merge the current default branch into older source branches before pushing.
   Each source branch needs `.github/workflows/android-push.yml`, the Gradle
   properties `releaseVersionCode` and `releaseVersionName`, and up-to-date
   `android/tools/` and `scripts/release/`. Before uploading the unsigned AAB,
   the build runs `android/tools/vault-smoke.sh release` (`VaultSmoke.kt` and
   `ProtectionSmoke.kt`) and `check_archive` from `scripts/release/package.py`
   at the pushed commit. This job receives no signing credentials.

## What ships

A push to any branch, including names with slashes, requests a build. Pull
requests, deletions and tag pushes do not. The **Build and publish Android**
controller uses the default branch's trusted scripts. It assigns the next global
`0.0.N` tag and Android versionCode `N`, beginning at `0.0.1`/1 in an empty
history. It runs Rust and Kotlin tests and builds the exact source SHA on an
isolated runner with read-only repository access and no signing credentials.
Before signing, the generated Kotlin bindings must also pass fresh host-JVM
create and reopen checks for both Android vault formats. To run these locally
after building the release, use `sh android/tools/vault-smoke.sh release`.
The script uses the Gradle wrapper's compiler and a SHA-256 pinned JNA 5.17.0
host jar. For an offline run set `GRADLE_LIB` to the Gradle 8.13 lib directory
and `JNA_JAR` to the same pre-downloaded jar.

Before artifact upload and again before signing, archive checks reject known
keystore, SSH private key and local configuration filenames. This catches
accidental packaging, not renamed secrets. Keep credentials outside the source tree.
A fresh protected job accepts the unsigned bundle as data, checks the app ID,
version, release manifest and both native ABIs, verifies the pinned bundletool
digest, signs the AAB and generates APKs from that same AAB. Only the base
module is supported. The merged permission list is limited to network and
Termux command access, biometric authentication and the app's private
AndroidX receiver permission. Review any change to that list before signing. Each APK must
pass the certificate and [16 KiB ZIP alignment](https://developer.android.com/tools/zipalign)
checks. ZIP alignment does not prove a native library runs on a device with
16 KiB pages. The publisher
rechecks the allocation, creates an annotated tag on the pushed SHA, and
verifies the draft's asset digests before publishing. Only default-branch
releases are eligible to become **Latest**. No fallback to debug signing.

Each GitHub release has:

- `server-launcher-0.0.N.apk`: the standalone APK to install on a compatible
  arm64-v8a or x86_64 phone/emulator (Android 8.0+).
- `server-launcher-0.0.N-arm64-v8a.apk`: standalone signed ARM64 APK for 64-bit ARM devices.
- `server-launcher-0.0.N.apks`: signed device splits. Use
  `java -jar bundletool.jar install-apks --apks=server-launcher-0.0.N.apks`
  with an authorized device. Do not install an individual split.
- `server-launcher-0.0.N.aab`: the signed Android App Bundle, not a standalone APK.
- `SHA256SUMS`: verify all four downloads with `sha256sum -c SHA256SUMS`.
- `CHANGELOG.md`: commit subjects and short hashes since the highest earlier
  published Android tag that is an ancestor of the exact pushed commit. Tags
  from other branches still reserve global version numbers but do not cut
  this branch's history until merged. If no published tag is an ancestor, the
  notes explicitly list the full reachable history. Retries keep the original
  annotated notes. Large histories use the attached file for the full list.

## Retries and checks

- Watch **Request Android release** and then **Build and publish Android**.
  [GitHub's queue](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency)
  serializes versions and permits 100 pending runs. Re-run the request for a
  canceled push. A queued release is not a published one.
- If signing is not configured, the signer stops before publishing. The job
  summary points to the unverified `unsigned-*.aab` under Actions **Artifacts**
  (two days). It is for inspection only, not an installable APK or a release.
- After fixing signing configuration or an interrupted build, re-run **all
  jobs** of the controller. An existing successful push is skipped. A prior
  annotated tag for the same push can resume its own unpublished draft.
  Keep the exact pushed commit reachable from a branch or tag until publication.
  A retry uses the original source and controller revisions; send a new push
  after fixing source or workflow code. If a prior published tag is missing,
  invalid or inconsistent with its recorded push, inspect it rather than
  force-moving or deleting it. A failed publication can reserve a number.
- From the repository root, use Python 3.11 or later to run
  `python3 -B -m unittest discover -s scripts/release -v`.
  These tests use temporary Git fixtures and mocked GitHub operations.
  They do not exercise your signing key or publish a release.
- To check a real unsigned bundle locally, run the following from the repository
  root with JDK 17, Linux `readelf`, Python 3.11+, `ANDROID_HOME` containing
  Build Tools 36.0.0 and [bundletool 1.18.3](https://github.com/google/bundletool/releases/tag/1.18.3).
  Pass the exact `0.0.N` used for the build (defaults to `0.0.1`).

  ```sh
  python3 -B scripts/release/smoke.py android/app/build/outputs/bundle/release/app-release.aab /path/to/bundletool.jar 0.0.1
  ```

  This offline check creates a disposable key outside the checkout, rejects a
  wrong certificate, then signs and checks the real split set and universal APK.
  It verifies app identity, R8, baseline profile, both JNI bridges, matching
  native payloads, [16 KiB ELF alignment](https://developer.android.com/guide/practices/page-sizes)
  and SHA-256 sums. It removes its temporary output and does not publish,
  install, touch your production key or run the app on a device.
- References: [bundletool](https://developer.android.com/tools/bundletool),
  [signing](https://developer.android.com/studio/publish/app-signing),
  [workflow_run](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_run),
  [environment protections](https://docs.github.com/en/actions/how-tos/deploy/configure-and-manage-deployments/manage-environments).
