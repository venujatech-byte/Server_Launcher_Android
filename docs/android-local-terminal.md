# Local terminal feasibility

The SSH terminal and the local Android command console are different. The SSH tabs run programs on an already verified remote host. The local console runs selected checks on this phone without root, Termux, or SSH. It is not an interactive POSIX shell, a Linux distribution, or a package manager.

## Check a stock Android phone

In **This phone → Runtime → Android command console**, enter and review each command separately:

1. **pipe-check** tests two fixed input lines and one fixed reply from the stock Android shell, through ordinary process pipes. No typed shell input or command is passed through. If unavailable, the phone's runtime or policy may block this shell path.
2. **pty-check** checks whether the isolated process can pass fixed bytes in both directions over a fresh PTY without launching a program. Opening the pair alone does not pass this check. A successful PTY probe does not prove process attachment, job control, or cleanup.

Report the Android version and the result of each check, not logs, account data, keys, or system paths.

## Why both checks matter

Android's isolated service runs without launcher permissions. It is private to this app, does not receive storage grants or credential descriptors, and has no fallback to the launcher's UID. [Android Service manifest docs](https://developer.android.com/guide/topics/manifest/service-element#isolated) describe this isolation. The app's numeric UID and Binder sender checks remain required.

Stock policy is version-dependent: [Android 14 AOSP](https://android.googlesource.com/platform/system/sepolicy/+/android14-release/private/app.te) and [Android 16 AOSP](https://android.googlesource.com/platform/system/sepolicy/+/android16-release/private/app.te) differ in isolated-app execution allowances. A portable Java ProcessBuilder API does not guarantee an OEM or Android release will allow the process. Default PTY access and the activity lifecycle do not, by themselves, prove an arbitrary child process tree will terminate.

If pipes work, a future no-PTY command shell could be considered only after proving isolation and cancellation of every descendant on stock Android. If PTY access also works, terminal attachment and job control still need device testing. On platforms that deny native shell execution, an app-owned isolated interpreter could provide a limited local command language, not a substitute for device shell or Termux package support.

## Stock-device instrumentation gate

Run `LocalConsoleDeviceTest` only on a new disposable Android 9+ emulator or test phone with the OS unmodified, enforcement on, no root, and no previous debug-app vault. Prefer an untouched Android 14 and an Android 16 image in separate runs, and record the image/version and whether it is a user or userdebug build. Do not weaken SELinux, replace the app's Keystore requirements, run the app probes as the ADB shell user, or connect an actual user phone or server for this test. The app fixture has no hosts or credentials and will refuse to open pre-existing app data. The debug app and test package are only for the disposable target; release builds and signing are unchanged.

With exactly one authorized disposable emulator booted, verify `adb shell getenforce` reports `Enforcing` and `adb shell id -u` reports `2000`. Those read-only checks describe the test environment; they do not run any app probe. Then run from the `android` directory with the already documented Gradle, SDK and Rust/NDK toolchain:

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.disposableLocalConsole=true \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.serverlauncher.LocalConsoleDeviceTest
```

GitHub Actions also offers a manual **Verify local console on stock Android** workflow. Opt in with `disposable_probe`; it uses fresh Google Play release-key Android 14 and 16 x86_64 images, requires unprivileged ADB and SELinux enforcement, and closes each emulator afterward. It uses no signing secrets, release task, or publication or artifact upload. [Android virtual device guide](https://developer.android.com/studio/run/managing-avds) and [AndroidJUnitRunner guide](https://developer.android.com/training/testing/instrumented-tests/androidx-test-libraries/runner) describe these test surfaces.

Each workflow job summary reports whether the debug app reached the console and the result of each probe. If one probe interrupts the UI flow, earlier observations remain visible and later probes read **Not run**. No valid receipt or a failed Gradle run never counts as a pass. On an authorized disposable test target, inspect only the structured test tag with `adb logcat -d -v raw -s LocalConsoleDeviceTest:I '*:S'`; do not collect general logcat or command output.

The test uses the production activity and presses **Review → Run once** separately for `id`, `pty-check` and `pipe-check`. Its result distinguishes vault startup blocking, isolated UID, fixed two-way PTY bytes without a child, and stock child execution through ordinary pipes. An unsupported result fails the readiness gate; it is not a pass and does not justify changing platform policy. A positive result in all three still does **not** prove that a child can be attached to a PTY, that resize or terminal job control works, or that PRoot or Termux is available. A future child-terminal gate must independently prove supported attachment, bidirectional I/O, cleanup and isolation on the stock target before any interactive mode is enabled.
