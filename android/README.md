# Server Launcher for Android

## Offline spike

Use JDK 17, Android SDK 36, NDK 27.2.12479018 and Rust with cargo-ndk 4.1.2. Set ANDROID_HOME to the SDK path.

```sh
rustup target add aarch64-linux-android x86_64-linux-android
cd android
./gradlew assembleDebug
```

The build compiles both native targets and generates Kotlin under app/build. Launch app/build/outputs/apk/debug/app-debug.apk on an Android 8+ device after installation. Run `adb shell am start -n dev.serverlauncher.debug/dev.serverlauncher.MainActivity --ez gallery true` to open the debug gallery. It displays “Offline SSH key check passed” after the UniFFI checks. It never contacts a host.

See [decisions](docs/DECISIONS.md) for the dependency exception. This is a development spike. Live SSH, Termux, release behavior and performance are unverified.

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
