# Android implementation notes

> **Historical prototype notes.** The branch, scope, build sizes and test results below describe an older checkout. Use the [current Android guide](../README.md) for setup, supported destinations and verification.

## P0

- Base is Server_Launcher depthaudit at 2612fe67. The Android origin had only main. Keep local to avoid publishing desktop history.
- All 15 supplied RGB PNGs are 1236 × 2676. Compared the copied files byte for byte. They stay outside app resources.
- Nested Cargo workspace isolates the Android profile, dependency graph and lockfile. No desktop crate or shared/docker changes. The PC listener parser in shared/remote/listeners.rs shares a module with desktop process execution. Extract pure logic before reusing it.
- JDK 17, Gradle 8.13, Android plugin 8.13.2, Kotlin 2.2.20, SDK 36 and NDK 27.2.12479018. cargo-ndk 4.1.2 uses uppercase -P for API level. Both Android targets built in the initial experiment.
- Rejected russh 0.60.3 for production. cargo tree showed prerelease crypto dependencies and [GHSA-fw5c-8223-6h42](https://github.com/advisories/GHSA-fw5c-8223-6h42) affects this release.
- Offline check uses an Ed25519 public test vector. Expected SHA256 was independently computed over the decoded SSH wire blob. No credentials, host login or remote command. Live SSH deliberately skipped by request.
- Offline spike only uses russh 0.66.1 with ring 0.17.14, Tokio 1.54.1 and UniFFI 0.33.0. The arm64 Cargo tree contains ssh-key 0.7.0-rc.13, ssh-cipher 0.4.0-rc.0 and ssh-encoding 0.4.0-rc.2. These indirect prereleases are locked, pending review before live SSH or release. No private key or password input exists.
- The desktop remote module aliases shared/docker/transport/command.rs quote_posix. Do not copy it or edit Docker. Resolve shared extraction before command composition.
- ./gradlew assembleDebug succeeded. The debug APK was 20,929,274 bytes. Compared both ABI copies of libserver_launcher_core.so and libjnidispatch.so against the Gradle packaging inputs. All four matched.
- P0 source lines counted with wc -l excluding generated bindings, Gradle and lockfiles are 47 Kotlin and 67 Rust (including 3 for bindgen). After reconnecting the arm64 device, ADB installed and launched the debug APK. LauncherSpike logged “Offline key checks passed”. This exercises public key fingerprinting and invalid input handling, not a network handshake.

## P1

- Run python3 android/tools/measure.py with Pillow. Icon samples from 001 give blue #75B4FF, orange #F7BC66, purple #B7A1FF and green #53E0B2. Rounded top edge insets are 24 dp for the hero, 18 dp for quick tiles and 20 dp for lists. List height is 8 + 64 dp per row, search and buttons 48 dp, tabs 46 dp, tiles 84 dp and banners 86 dp.
- Inter comes from the PC shared/log_fonts directory. Extracted 43 individual Lucide outlines with fontTools from the PC assets/fonts/lucide.ttf and info.json. Both licenses are in app assets. No desktop module dependencies.
- P1 net change is +425 Kotlin lines and +0 Rust (472 Kotlin and 67 Rust cumulative). assembleDebug passed, debug APK 20,932,766 bytes. ADB installed the gallery after reconnection. Inspected a foreground screenshot at 800 × 1280, 213 dpi. This validates rendering only. Reference-size calibration remains pending.

## P2

- Navigation Compose 2.9.0 uses a serializable Route with a page and selected tab. Workspaces uses the Material drawer inside Scaffold, with the bar outside it. Persist only the local workspace identifier in preferences pending vault integration.
- Launch the debug-only gallery with the boolean gallery extra. Only the debug launcher supplies host fixtures.
- P2 adds 168 Kotlin lines, 640 cumulative. Gradle clients disconnected during compilation under memory pressure. Direct Kotlin compilation and ./gradlew assembleDebug --offline --max-workers=1 succeeded.
- ADB confirmed the shell process was running. A right swipe from x=210 to 770 at y=550 opened Workspaces and a foreground screenshot showed all five bottom tabs below it. Predictive back and exact reference dimensions remain unverified.

## P3

- 001 Home compiled against debug fixtures. Release does not supply sample hosts, metrics or servers. Live data is pending.
- 002 uses the P2 drawer. 003–015 and the debug-only capture mode compiled with assembleDebug. P3 adds 791 Kotlin lines for a cumulative 1,431 Kotlin and 67 Rust lines. The debug APK is 19,731,923 bytes. Generated Kotlin and Gradle sources are excluded from these counts.
- Capture uses Compose graphics layers from the debug activity at 3x and fixed insets. No global density override. The device disconnected before capture installation. Reference-size rendering, diffs, layout tolerance, predictive back and full navigation are UNVERIFIED.
- Known preview gaps include simulated status, unconnected actions, the setup step, project selection, unsaved edit fields across tabs, system chrome, sparkline values and listener totals. No live host, Termux, vault, release hardening or performance validation yet.
- Subsequent device capture succeeded twice. Corrected section labels by 9 dp, header placement, form heights, and fixture details. The 15 pairs and 15 absolute RGB differences under ui-reference/diff are from the calibrated P3 debug build. Sampling x=114,315,600,936 px for non-background runs over 110 px shows matching main block tops and heights on all 15. This does not verify every text or icon bound within 2 dp. Remaining differences include system chrome absent in layer renders, glyphs, text wrapping, switches and sparkline data. Calibrated P3 totals 1,447 Kotlin (+807 from P2), 67 Rust.

## P4 — saved hosts

- Normal debug and release launches now open live storage. Fixture routes require explicit debug extras. The vault stores host configuration, SSH preferences, the active workspace and optional fingerprint. It does not yet provision credentials. The unlock preference is stored only, no gated authentication is available yet.
- Rust generates a random 32-byte data key. Android supplies an initialized Keystore AES-GCM Cipher to a narrow JNI bridge. Rust invokes doFinal on that object, clears temporary plaintext Java arrays and keeps the zeroizing key in process memory. No key value is returned to Kotlin. The single file includes the versioned header, IV, wrapped key and a fresh XChaCha20-Poly1305 nonce per write. The header is AAD. The app requests StrongBox on API 28+ with hardware-backed fallback and checks KeyInfo. See https://developer.android.com/privacy-and-security/keystore . The actual hardware tier was not measured.
- cargo test --lib exercised wrong key, modified header/nonce/tag, truncation, nonce changes, permissions, unknown field preservation and endpoint changes. Both ABI builds and assembleDebug passed. On the supplied device, added a temporary .invalid host, force-stopped and reopened the app, checked the same active host and details, then deleted that entry and confirmed zero hosts. The app-private vault mode was 0600 before and after. No SSH connection was attempted.
- First live storage step totals 1,602 Kotlin (+155) and 438 Rust (+371) including tests and bindgen.
- Manual SSH inspection is wired to Test connection and overview refresh. It performs key exchange only. It rejects the connection before authentication, returns a public fingerprint with measured elapsed handshake time, and uses an opaque Rust object for trust. A change requires a second confirmation and stale replace attempts fail. The offline test covers change rejection, confirmed replacement and stale approval. assembleDebug passed. No live SSH test was requested or attempted. Pinned russh transitive prereleases remain a release review item. Totals 1,693 Kotlin and 552 Rust.
- Identity generation and descriptor-based import add 56 Kotlin and 124 Rust lines. The native vault accepts unencrypted OpenSSH ED25519 keys and single-line password files. Encrypted-key import is pending. UI sees only public material and password presence. No automatic overwrites. Rust test round-trips an ED25519 identity and refuses duplicate generation.
- Saved SSH sessions and summary add 125 Kotlin and 251 Rust lines. Snapshot totals are 1,874 Kotlin and 927 Rust. One active connection is owned by the workspace lifecycle, released on stop and host changes. Automatic overview auth needs a pin and credentials. Unchecked connections require explicit confirmation. Unlock-required logins fail closed pending device authentication. The russh password API consumes an owned String. Transient library-managed copies are not guaranteed to be wiped. Both offline Rust tests and assembleDebug passed. No live host verification.
- Listeners (+38 Kotlin, +88 Rust) retain address and transport. The desktop implementation in shared/remote/listeners.rs mixes process execution and parsing and collapses ports across transports, which loses information needed by 015. Android parses the fixed ss output separately. Power (+34 Kotlin, +29 Rust) previews and sends the same fixed command after confirmation. Parser and command mapping tests passed. No power command was executed.
- Home metrics (+38 Kotlin, +108 Rust) use one SSH channel, with a two-second Linux /proc loop. The local shell emitted two valid ten-field rows. Offline tests cover delta calculation, reset, malformed counts and overflow. Memory displays decimal GB from KiB. The collector drops the stream on drawer open, navigation or lifecycle stop. Running totals 1,984 Kotlin and 1,152 Rust. Remote behavior and battery use remain UNVERIFIED.
- Workspace probes (+57 Kotlin, +2 Rust) are handshake only. The drawer schedules visible rows, limits parallelism to four, and caches for 30 seconds. Already-started handshakes can finish within their five-second timeout after dismissal. A probe measures SSH reachability and key exchange, not login. Changed pins show a warning. Live timing UNVERIFIED.
- Quick Launch (+7 Kotlin, +30 Rust) stores up to three unique action IDs in the encrypted vault. Old vaults default to empty history. Previews use a separate fixed order. Six offline Rust tests and assembleDebug passed. Totals 2,048 Kotlin and 1,184 Rust.
- Saved servers (+74 Kotlin, +96 Rust) are scoped to a workspace. Local status checks a loopback TCP port. SSH status matches the port against the listener snapshot. Neither proves process ownership. Remote rows edit the saved record and cannot dispatch a local command. Running P4 totals 2,122 Kotlin and 1,280 Rust. Offline tests cover isolation, path rejection and duplicate ports.

## P5 — Termux

- The command builder adds 104 Rust lines. The supported actions are npm start and npm run dev. Direct argv avoids shell interpolation, with project paths relative to the selected home. Test cases include quotes, dollar substitution, backticks, newline, leading dash, traversal and Unicode. No SSH credential or project label is an argument. npm scripts can execute project code, so review the project before running it.
- Link and permission UI (+159 Kotlin) uses the [RUN_COMMAND documentation](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent) and [Termux constants](https://github.com/termux/termux-app/blob/master/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java). Check access expects exit code zero and a known stdout line via an explicit, one-shot result broadcast to a non-exported receiver. Timeout is 15 seconds. The setting is inferred from the last successful check. Disconnect clears local link state. Revoke the Android permission separately in system settings. Device operation UNVERIFIED.
- PRoot and project selection add 33 Kotlin lines. The [PRoot-Distro manual](https://github.com/termux/proot-distro) documents list --quiet and login with --user, --work-dir and --. Detection looks for an exact debian container name. The shell uses root inside PRoot. The displayed ABI is the phone ABI. Other container names and legacy list formats are unsupported. The directory picker lists saved project paths for this workspace. Its override lasts for this app session.
- Run once adds 26 Kotlin lines. A local saved server opens review. The command path and arguments shown are from the same Rust spec passed to the explicit service, foreground only, without a result callback. A successful service request dismisses review and does not establish process success. Eight Rust tests and assembleDebug passed. P5 totals 2,340 Kotlin and 1,384 Rust. ADB reported no attached devices at the latest check. Termux, PRoot and current user flows are UNVERIFIED.

## P6 — security and performance

- Destination changes (+5 Kotlin, +11 Rust) require verified strict trust when a credential exists. Explicitly request secure windows for identity and replacement dialogs. Offline test rejects credential redirection without review.
- Unlock (+90 Kotlin, +125 Rust) uses a second hardware-backed AES-GCM Keystore key with user authentication required. The host ID is AAD. Rust encrypts the password and private key together under that key inside the vault. Only the public identity remains accessible outside this inner layer. API 30+ uses AndroidX Biometric 1.1.0 with strong biometric or device credential. Older Android uses device credentials. The validity interval is 15 seconds for authentication and credential updates, following the [Android authentication guide](https://developer.android.com/identity/sign-in/biometric-auth). Existing sessions close on app stop. Earlier experimental entries flagged for unlock must be saved again with the option on to seal them before first login. Loss of Keystore keys can make protected data unrecoverable.
- Offline tests reject protection without Keystore. assembleDebug passed. Current totals 2,435 Kotlin and 1,520 Rust. Prompt success, cancellation, device lock changes and key invalidation are UNVERIFIED.
- Format 2 (+77 Rust) is written only after preserving the encrypted format 1 file. Backup slots vault.bak.1 through vault.bak.5 reside in noBackupFilesDir. Tests cover six upgrades, five retained copies, unchanged bytes on a blocked backup and refusal of a newer version. Backup files can retain previous credentials protected by the original vault key. There is no restore UI.
- The merged manifest initially included an exported AndroidX profile installer receiver protected by DUMP. Removed it while keeping the initializer. An XML assertion confirmed only the launcher remains exported and backup and cleartext flags are false. Added [manual baseline rules](https://developer.android.com/topic/performance/baselineprofiles/manually-create-measure) for five startup methods using javap descriptors from the build. Release profile packaging and benefit are UNVERIFIED.
- Folder selection (+30 Kotlin, +32 Rust) uses the current SSH session and fixed find arguments. It lists up to 512 absolute paths within two levels of the home directory, with NUL separation. Manual input remains available for other paths. Offline parser tests include spaces, Unicode and embedded newline rejection.
- Encrypted key import (+19 Kotlin, +62 Rust) uses the locked russh key-encryption feature. Cargo added 16 transitive dependencies. Accept only ED25519 OpenSSH keys. Limit bcrypt KDF rounds to 256 and salt length to 64 bytes to bound imported work. A separate document descriptor supplies a single-line passphrase. Original documents remain outside the app. Offline tests encrypt a generated key and verify correct, incorrect and missing passphrases.
- Power uses the number of login records reported by who when available. This can omit SSH connections without a terminal. Home links authentication errors to overview. Added 4 Kotlin and 8 Rust lines.

## P7 — local build verification

Cumulative lines from wc -l across app/src Kotlin files and android_core Rust sources including bindgen and tests, excluding generated code and build scripts.

| Phase | Kotlin | Rust |
| --- | ---: | ---: |
| P0 | 47 | 67 |
| P1 | 472 | 67 |
| P2 | 640 | 67 |
| P3 | 1,447 | 67 |
| P4 | 2,122 | 1,280 |
| P5 | 2,340 | 1,384 |
| P6 | 2,488 | 1,699 |
| P7 | 2,488 | 1,699 |

The local Android debug build passed. APK size was 36,295,308 bytes. SHA256 was 9c63888afabd4ca9596f3a9d5c9f59e486dd97c7f3e91cc376a03c33c5e8bb45. apksigner verified v2. ZIP integrity passed and both architecture copies of the Rust and JNA libraries matched Gradle's stripped inputs. The merged manifest passed the export, backup and cleartext assertions. All 11 offline tests, rustfmt and Clippy with warnings denied passed. The diff from depthaudit contains no changes to desktop code or shared/docker.

The last two ADB checks returned an empty device list. See the [device checklist](../README.md#verification-checklist) for UNVERIFIED flows. No live SSH host, power operation or Termux command was used in validation. Startup, idle CPU, release size and updated screenshot deltas are unmeasured.

## Host JVM integration check

The standalone test in tools/VaultSmoke.kt uses a temporary software AES key and the real debug UniFFI classes. It does not use Android Keystore or SSH. Two separate JVMs created and reopened the vault, generated an ED25519 key, rejected an unlock error without changing the file, recovered the same identity after allowing key use and verified the project arguments. The test is outside all app source sets.

After assembleDebug, run `sh android/tools/vault-smoke.sh` from the repository root. It uses the wrapper compiler and a checksum-verified JVM JNA jar. See [release checks](../../docs/releases.md) for offline inputs.
