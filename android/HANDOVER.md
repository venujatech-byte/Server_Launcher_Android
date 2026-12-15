# Server Launcher Android handover

> **Historical prototype notes.** The branch, scope, build sizes and test results below describe an older checkout. Use the [current Android guide](README.md) for setup, supported destinations and verification.

Updated 2026-12-15. The last application commit tested was `d90008ad` on `android-app`. Both APKs finished building successfully. No build needs resuming. The most important remaining work is device verification.

## Start here

- Workspace is `/home/venujasilva/Documents/Coding/Server_Launcher_Android`. Run commands from this root unless noted. Read [README](README.md), [decisions and historical evidence](docs/DECISIONS.md) and the [15 references](docs/ui-reference/). This report supersedes older build sizes, test counts and pending release build notes.
- Base is desktop `depthaudit` at `2612fe67`. Sparse checkout exposes `android/`, `crates/android_core/` and `.gitignore`. Preserve it. The PC source at `../Server_Launcher` is for reference. Leave desktop crates and shared/docker alone.
- Keep local. Do not push or publish desktop history. The local tracking ref for origin/android-app was at `331c246e` before the last feature commit. Recheck Git status before editing. No push was issued during this work.
- The user approved Android native and debug builds and explicitly declined live SSH tests. Do not contact hosts, operate remote power or execute Termux projects on their behalf. The user should verify these on their own equipment. Never request credentials in chat.
- Keep only the 15 specified screens. Other destinations share “Not built yet”. Keep samples in debug builds and generated bindings under build/. Commit each logical step locally with a conventional title and actual LOC delta.

## What is connected

Android source starts at `android/app/src/main/java/dev/serverlauncher/`. The isolated Rust cdylib is in `crates/android_core/src/`.

| Area | Code and current behavior |
| --- | --- |
| Shell | LiveLauncher.kt opens the vault. ui/nav/Shell.kt and Workspaces.kt own typed routes, selection, drawer and persistent bottom tabs. Visible SSH rows request handshake checks, bounded to four with a 30-second cache. |
| Hosts | General.kt, Ssh.kt, Check.kt, Trust.kt and Overview.kt call store.rs and ssh.rs. Host CRUD, ED25519 generation, encrypted and plain OpenSSH import, password file import, pin review, replacement confirmation and directory selection are wired. Test connection inspects a key. Login requires a saved identity. |
| Storage | data/Storage.kt and Unlock.kt plus store.rs and gate.rs handle XChaCha20-Poly1305, hardware-backed Keystore wrapping, authenticated per-host encryption and format 2 migration with five encrypted backup slots. Imports leave original files in place. Existing identities cannot be overwritten. |
| SSH data | data/Connection.kt shares the active session. Home consumes metrics.rs samples every two seconds with a 60-sample history. Overview loads Linux stats. Listeners uses fixed ss output. Power previews fixed systemctl commands and requires confirmation. Cancellation propagates to pending native tasks. |
| Projects | Home adds, edits and deletes workspace projects. Local status tests loopback TCP. SSH status matches listening ports. Neither proves process ownership. Quick Launch searches local projects and persists three recent IDs. Review is keyed by workspace and port. Remote entries are monitoring and editing only. |
| Termux | data/Termux.kt and termux.rs handle permission, explicit service intents, one-shot echo verification, Debian detection and foreground Run once. Review uses the saved directory by default. Allowed scripts are npm start or npm run followed by one validated script name. The npm script itself determines network exposure. Debian uses the PRoot root account. |
| Build | build-core.sh preserves native symbols through UniFFI generation, then Android strips packaged libraries. rules.pro keeps JNI and JNA and scopes four missing-class warnings to desktop AWT. Release R8, shrinking, vital lint and baseline profile packaging succeeded. |

## Verified at this checkpoint

- Gradle assembled debug and unsigned release together in 7m 24s. The debug APK signature verified. tools/check_apk.py passed for both APKs, including packaged manifests, native libraries for both ABIs and JNI exports. Release also passed the profile and known debug marker checks. This does not verify runtime behavior.
- Rust formatting, Clippy with warnings denied and all 13 offline tests passed. The two-JVM vault smoke test passed with software keys, including reopen, denied key access, preservation of identity and separate projects on the same port. The test passed again on d90008ad. Android Keystore still requires a device.
- Earlier device builds exercised the offline public-key check, drawer, gallery and temporary host save/reopen/delete. The P3 comparison images under [diff](docs/ui-reference/diff/) are from those earlier debug fixtures. They are not current APK captures.
- Source totals from wc -l are 2,517 Kotlin app lines and 1,812 Rust lines including tests and bindgen. The standalone JVM test and generated bindings are excluded from app LOC.

| APK under android/app/build/outputs/apk/ | Bytes | SHA-256 |
| --- | ---: | --- |
| debug/app-debug.apk | 36,328,548 | 4a6e1b46927d028b8fcd0dcaac75c822b7f9a65bed3877529495e73e2c974769 |
| release/app-release-unsigned.apk | 6,936,500 | 1e785b9326d8358100b366674af047078cfb3096532b7c037bb3cba82141935c |

Use the debug APK for testing. The release artifact is unsigned. APKs are ignored build outputs.

## Reproduce locally

Use JDK 17, SDK 36, NDK 27.2.12479018 and cargo-ndk 4.1.2. This machine had about 3.5 GB free during the last build. Avoid parallel Gradle builds. The offline commands assume cached dependencies.

```sh
git status -sb
export ANDROID_HOME="$HOME/Android/Sdk"
(cd crates/android_core && cargo fmt --check && cargo test --locked --offline --lib && cargo clippy --locked --offline --lib --tests -- -D warnings)
(cd android && CARGO_BUILD_JOBS=2 ./gradlew assembleDebug assembleRelease --offline --max-workers=1)
python3 android/tools/check_apk.py debug
python3 android/tools/check_apk.py release
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify android/app/build/outputs/apk/debug/app-debug.apk
GRADLE_LIB=$(echo "$HOME"/.gradle/wrapper/dists/gradle-9.8.2-bin/*/gradle-*/lib) sh android/tools/vault-smoke.sh
"$ANDROID_HOME/platform-tools/adb" devices -l
```

The JVM test uses an auxiliary compiler and JNA jar already on this machine. The app uses its own pinned Gradle wrapper. The package checker requires apkanalyzer and readelf on PATH.

## Next work, in order

1. **UNVERIFIED current device build.** The supplied device is `R9WN40N10DJ`. The last ADB inventory was empty and no emulator was configured. When reconnected, preserve existing app data. Normal launch may auto-connect to a trusted saved host. Use explicit debug preview or capture mode for offline UI work. Follow the README capture procedure and compare all 15 renders at 1236 × 2676.
2. **Visual accuracy.** Older captures still have subtitle offsets, line wrapping, switch, chart and system chrome differences. Inspect the SSH breadcrumbs on 004, 011, 012, 014 and 015 first. The full 2 dp tolerance is unproven. Verify predictive back, drawer gestures, tab selection and bottom bar access on hardware.
3. **Device storage and routing.** Verify Keystore creation, failed and successful prompts, background relocking, migration and restart using disposable data. Confirm same-port projects stay separate across Phone and Termux. Verify selecting one in Quick Launch reaches the expected directory and Cancel does nothing.
4. **User-run integrations.** Check Termux permission denial, external apps setting, Check access, Debian detection, one visible foreground session and disconnect. Live SSH, changed-key handling against a real endpoint, metrics, listeners, folder selection and power permission failures remain unverified. Review power and cancel unless intentionally operating a disposable host.
5. **Remaining limits.** Confirm cold start, idle CPU, battery and profile effect on hardware. Review pinned prerelease SSH transitive crates before distribution. Check legacy protected host entries, which may need resaving with unlock enabled. Directory listing is capped at 512 paths within two levels of home. The Termux project picker uses saved paths. Full arbitrary commands and desktop backup import are unsupported. Do not expand placeholder screens without new scope.
