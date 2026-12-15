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
