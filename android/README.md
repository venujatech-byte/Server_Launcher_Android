# Server Launcher for Android

## Install or build

Android 8+ (API 26 or later), **arm64-v8a** or **x86_64**. Install the standalone APK from a trusted signed release, not the AAB or an individual split. The live vault needs hardware-backed Android Keystore support. A debug build uses a separate package and data directory.

Use JDK 17, Android SDK 36, NDK 27.2.12479018, Rust with the committed lockfile, and cargo-ndk 4.1.2. Set `ANDROID_HOME` to the SDK path. From the repository root:

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --version '=4.1.2' --locked
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Find the APK at `android/app/build/outputs/apk/debug/app-debug.apk`. The build generates the Kotlin bindings and compiles Rust for both ABIs. Do not edit the generated files. For release testing, run `./gradlew :app:testReleaseUnitTest :app:bundleRelease :app:assembleRelease` from `android/`. Local release outputs are unsigned.

Before pushing, read the [release setup](../docs/releases.md). The branch request and trusted default-branch publisher produce a signed AAB, split APK set, universal APK, checksums and changelog. Configure its protected signing environment first. Do not commit a keystore or password.

## Choose a workspace

Open the Home badge or swipe right for Workspaces. Select **This phone**, **Termux** or a saved host. For an independently verified saved host, **Edit remote host → SSH → Automatic sign-in** chooses whether the foreground Home screen tries an existing saved SSH identity or Tailscale SSH. The optional reachability check uses no login credentials. Check the visible target and command before confirming a change.

- **This phone:** an isolated [Android command console](docs/LOCAL_TOOLS.md#android-command-console) on supported Android 9+ devices, device status, system document pickers, selected media and phone-originated HTTP requests. Calls and messages open the system app; the launcher does not send them for you.
- **Termux or PRoot:** follow [local setup](docs/LOCAL_TOOLS.md). Termux must be installed, allowed by Android and explicitly linked. Choose an installed guest for PRoot. A guest's root account is not Android root.
- **SSH:** add a host, compare the presented fingerprint through an independent channel, then open the host overview. Use **Enter SSH password** for one connection or **Use Tailscale SSH** for an authorized tailnet host on port 22. To save an identity instead, open SSH settings and import an authorized identity or generate a key and register its public half. Recheck changed keys rather than accepting them automatically. [Connections, transfer and viewer controls](docs/REMOTE_CONNECTIVITY.md) describe the boundaries.

## Use the tools

The [capability matrix](docs/CAPABILITIES.md) maps the 177 design references to current tools and limitations. For supported project commands, [see Servers and Linux services](docs/PROJECTS.md).

| Screen | What to do |
| --- | --- |
| Home | One page for the active workspace. Phone tools and settings are on Home; remote Home shows verified host status and Files, Desktop, Listeners, HTTP, Services and Ports. Open the left Workspaces panel to add or switch hosts. |
| Servers | Save a project, home-relative folder, TCP port and supported npm, Node or Python launch. Review the selected runtime. A listening port does not prove which process owns it. |
| Console | Review commands, scripts and their target. A local Console command needs Termux (the separate built-in Android shell does not); a remote command needs the matching verified SSH session. On a verified remote workspace, **Interactive SSH terminal** opens a separate basic foreground shell after review. Tap to type directly or use the on-screen terminal keys. There is no application clipboard access or full-screen emulation. Close or loss of focus ends the channel, not necessarily any remote job. |
| Docker | Use the selected remote Linux Docker Engine for containers, images, volumes, networks, Compose, build jobs and disk usage. Dockerize previews Vite/npm files; review the build context and ignore rules before building. |
| Appearance | Choose a preset theme or enter an opaque six-digit hex accent. Preview it, then tap **Use custom accent**; **Use preset accent** restores your prior preset. Button labels and link shades are adjusted for contrast. |
| Sensors and Apps | Open either directly from the bottom bar. Metrics depend on the selected workspace. Apps handles supported Linux packages, not silent Android APK installs. |
| Desktop | Built-in RDP and VNC travel through verified SSH. Choose available non-secret defaults in **Edit remote host → RDP or VNC**; credentials, certificate and sharing still require their own session review. |
| Activity logs | Filter and export bounded per-workspace event metadata. Command output stays in its own tool, not in the activity history. Opt in to encrypted retention if needed. |
| Security and backups | Start on **This phone** with no work in flight. Read [backup scope and recovery](../docs/android-vault.md) before enabling a passphrase, replacing data or resetting the device. An Android portable document is not a desktop backup. |

## Screenshots and safe diagnostics

The normal app allows Android screenshots on ordinary screens by default, including Home and Settings after unlocking. Sensitive views such as passwords, the recovery key, remote desktop content and terminal output stay protected. **Settings → Security → Block ordinary screenshots** opts out for ordinary screens too. An existing enabled capture preference is kept. After a recovery-key review, close and reopen the app to take screenshots again.

Open **Home → Settings → Diagnostics → Open screenshot-safe report**. The separate window shows the same app version and Android release/SDK rows as Diagnostics, without workspace or connection status, commands, paths or logs. You can take a normal Android screenshot there. Opening the report does not change capture protection elsewhere. Close it with **Close report** or Back; leaving the app closes the report. If App Lock is on, returning can require unlocking as usual.

If the launcher catches a required-component failure, its blocked startup screen can open the same report with a fixed error category. Workspace access stays blocked for the current app process. No vault reset, export, or alternative unlock is performed.

**Keyboard shortcuts** and the **Appearance** presets also have **Open screenshot view** when App Lock and the vault password are off. The separate screen reuses the actual layouts read-only. It excludes the custom color editor, search text, startup choices and all workspace details, and closes if its window loses focus or you leave it. These read-only views do not override your capture preference on the live screens.

Android 13 and later suppress task-switcher snapshots independently of normal screenshots. On older Android versions, ordinary or screenshot-safe screens may appear in the task switcher. Sensitive screens still use Android’s secure window flag. No in-app screenshot view can help with a crash that prevents the app from opening.

## Offline verification

From the repository root, after the debug build:

```sh
cargo fmt --manifest-path crates/android_core/Cargo.toml --check
cargo test --manifest-path crates/android_core/Cargo.toml --locked --lib
cargo clippy --manifest-path crates/android_core/Cargo.toml --locked --lib --tests -- -Dwarnings
python3 -B -m unittest discover -s scripts/release
sh android/tools/vault-smoke.sh debug
```

The vault smoke checks use two fresh host JVMs per format with disposable software keys. They do not verify Android Keystore. For the optional Android 36 Compose/lifecycle checks, use JDK 21. The host-native cases need the **host** library from the same source, not an Android .so. On Linux:

```sh
cargo build --manifest-path crates/android_core/Cargo.toml --locked --lib
export LAUNCHER_HOST_CORE="$(realpath "${CARGO_TARGET_DIR:-crates/android_core/target}/debug/libserver_launcher_core.so")"
(cd android && ./gradlew -PlauncherUiTests=true :app:testDebugUnitTest)
```

The first run requires dependency access. Without the opt-in flag, ordinary debug tests exclude Robolectric. Without the host library, host-native cases can be skipped. Check the XML results rather than assuming all cases ran.

## Device checks before distribution

1. On disposable data, verify cold launch, rotation, background lock, credential cancellation, storage provider behavior and reopening after changes. Test recovery and restore separately.
2. Try the isolated phone shell on a supported device. Confirm its UID is not the launcher’s, app data is inaccessible and a blocked start has no fallback. Test denied permission, linked and disconnected Termux, a disabled external-command policy and an installed PRoot guest. Confirm a single approval dispatches at most once.
3. Use an authorized test host to verify fingerprint mismatch, one-time passwords, Tailscale SSH with and without an additional check, browser return, SFTP after a picker return, status, Docker and service errors. Check that the reviewed SSH terminal sends typed text and accessory keys in order, refuses an application paste, and closes when focus is lost. Check that entering the verified host attempts only the chosen sign-in, browser return does not start another attempt, and Refresh does not reconnect a retired peer. Compare Docker Attachments with the selected local engine, and keep reported whole disks separate from mounted space. Inspect and cancel power or destructive changes unless the test explicitly requires them.
4. Verify built-in RDP certificate mismatch refusal, NLA and explicit xrdp mode on suitable hosts, VNC password handling, interactive opt-in, frame export and disconnect on background. Test a non-sensitive one-line clipboard item in both directions, RDP sound mute and focus loss, and one disposable read-only RDP file. Verify no clipboard use or file sharing when disabled. Check any external viewer separately.
5. With a compatible verified RDP test host only, try the separately enabled image preview using a non-sensitive supported bitmap. Initially it must not request an image. Request it, then close the preview or leave the window and confirm it clears. Confirm the Android clipboard is unchanged. This is not a test of sending images or of VNC image transfer.
6. Validate text scaling, accessibility, idle battery, memory and smooth scrolling on the actual device. Compare viewer responsiveness at the same resolution and network path. Desktop or host-simulation tests are not hardware verification.

## Debug UI preview

After the vault opens, a fresh launch shows your chosen start page (Home by default). Use `adb shell am start -n dev.serverlauncher.debug/dev.serverlauncher.MainActivity --ez preview true` for sample data. On Home, tap the server badge or swipe right across the content to open Workspaces. Open the Atlas card for the SSH screens. Tap a server to review its sample command. In normal mode, Add host, Save host, workspace selection and confirmed deletion use the encrypted Rust vault. Preview mode keeps sample data isolated from the vault. The release source set supplies no sample hosts.

## Reference comparison

Install the debug APK and run the capture activity on an unlocked arm64 or x86_64 Android device. It draws Compose at density 3 with a 412 × 892 dp viewport without changing system settings. Wait for the current process to log “Rendered 15” before pulling the results. Run these commands from android/ with a single connected device.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.serverlauncher.debug/dev.serverlauncher.MainActivity --ez capture true
adb logcat -s LauncherCapture:I
```

After the last render, stop logcat with Ctrl+C. The comparison requires Python 3 and Pillow.

```sh
mkdir -p app/build/renders
for i in $(seq 0 14); do
  adb exec-out run-as dev.serverlauncher.debug cat "cache/screen-$i.png" > "app/build/renders/screen-$i.png"
done
python3 tools/compare.py app/build/renders
```

The paired images in docs/ui-reference/diff/ place the reference on the left. Difference images include system chrome, which Compose does not draw. Mean color error does not measure the 2 dp layout tolerance.
