# Server Launcher for Android

## Build

Use JDK 17, Android SDK 36, NDK 27.2.12479018 and Rust with cargo-ndk 4.1.2. Set ANDROID_HOME to the SDK path.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cd android
./gradlew assembleDebug
```

The build compiles both native targets and generates Kotlin under app/build. Launch app/build/outputs/apk/debug/app-debug.apk on an Android 8+ device after installation. Run `adb shell am start -n dev.serverlauncher.debug/dev.serverlauncher.MainActivity --ez gallery true` to open the debug gallery. It displays “Offline SSH key check passed” after the UniFFI checks. It never contacts a host.

See [decisions](docs/DECISIONS.md) for the dependency exception. This is a local debug build. Read the [verification checklist](#verification-checklist) before connecting a host.

## Use the live app

Swipe right or tap the server badge on Home to change workspaces. The normal app opens with your saved data. The drawer checks visible SSH endpoints without sending credentials. Selecting a previously verified host with saved credentials can connect automatically.

1. Add a host with its address, port and account. Test connection checks the presented host key. Compare its fingerprint through an independent channel before saving. A changed key blocks strict authentication until you confirm replacement.
2. Reopen the host card and select Edit remote host → SSH. Generate an ED25519 key and copy its public half to your authorized account, or import an OpenSSH key. For password authentication or an encrypted key, the picker accepts a separate single-line secret file. Choose only trusted documents. The originals stay in their original location. The UI cannot replace an existing identity.
3. Keep Check host key enabled. Require vault unlock adds a hardware-backed, user-authenticated encryption layer. On protected hosts use Refresh in SSH overview to unlock. Losing the Keystore keys can make the vault permanently unreadable.
4. On a connected Linux host, Home streams CPU and memory. Overview shows a snapshot of uptime and running services. Listeners reads the host socket table. The folder picker lists home and up to two levels of subfolders. A dash means the statistic was unavailable. Power options can actually restart or shut down the remote machine after confirmation.
5. For local projects choose This phone or Termux. On Home use Add server to save a project path relative to home, a TCP port and an npm script. The gear edits or removes the entry. The status reflects a listening port and cannot identify the process. SSH workspace entries are for monitoring only.
6. Open More → Local runtime. Install Termux from a trusted source, grant command access and follow the instructions for external apps. Check access sends one fixed echo command. Opening PRoot checks the installed container names. The supported container is named debian and uses its internal root account.
7. Tap a saved local server, check the displayed executable, arguments and working directory, then choose Run once for a foreground request. The project must already have npm and its dependencies installed. Review its scripts and network binding first. A service request does not guarantee the project started. Disconnect forgets the link. To revoke access also remove the command permission in Android settings.

## Verification checklist

Run the Rust suite from the repository root with `cargo test --manifest-path crates/android_core/Cargo.toml --locked --lib`. No SSH host is needed. The app and vault are still under development. Use disposable test data.

- **UNVERIFIED on the current APK** — Restart after saving a local project, confirm the active workspace and recent actions persist, and check drawer gestures, predictive back and layout on the device. Confirm the unlock prompt rejects cancellation and that protected hosts require a new unlock after backgrounding.
- **UNVERIFIED SSH** — On an authorized test host, check the fingerprint, authentication, CPU and memory, listeners, directory picker, permission failures and changed-key blocking. No live SSH was attempted. Inspect power review and cancel unless intentionally operating a disposable host.
- **UNVERIFIED Termux** — Test denied permission, access verification, PRoot detection and foreground Run once. Verify that Cancel launches nothing and one tap opens a single session. Check Disconnect and permission revocation.
- **UNVERIFIED release and performance** — R8, baseline profile packaging, startup time, battery and idle CPU require release and device measurements. The screenshot comparisons reflect the earlier debug fixture pass. Full text bounds within 2 dp remain unverified.

## Debug UI preview

Normal launch opens the encrypted workspace list. Use `adb shell am start -n dev.serverlauncher.debug/dev.serverlauncher.MainActivity --ez preview true` for sample data. Swipe right from the content area for Workspaces. Open the Atlas card for the SSH screens. Tap a server to review its sample command. In normal mode, Add host, Save host, workspace selection and confirmed deletion use the encrypted Rust vault. Preview mode keeps sample data isolated from the vault. The release source set supplies no sample hosts.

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
