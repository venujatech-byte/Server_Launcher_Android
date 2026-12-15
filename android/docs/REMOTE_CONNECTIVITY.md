# Android connections and file access

## SSH and SFTP

1. Save a Linux workspace with a hostname or IP, SSH account and port. Review the host fingerprint against a trusted, separate source before saving the key. A missing or changed fingerprint blocks sign-in. A saved legacy profile that disabled key checking must be reviewed again.
2. Configure the identity in SSH settings. An opted-in startup connection still requires a saved, pinned host with an available identity and no extra unlock requirement. Remote file access uses the same native SSH session; it does not export the identity to Termux or a viewer.
3. Open **Files → Remote → Browse SFTP**. SFTP v3 must be enabled for that account. Choose a subfolder or go up. Select a regular file to inspect its metadata and save a copy with Android’s document picker. The phone tab can select one document or browse a folder explicitly granted by the Android picker. The folder grant is not saved. Listings are limited to 512 provider entries and a depth of 64. Review the SSH endpoint and account, source, destination and name before sending.
4. To upload several documents, open **Remote → Upload** and select up to 20 in Android’s picker. The review shows the aggregate size when known, each source and its editable destination name. Duplicate or visibly occupied names must be changed first. Transfers run one at a time, with server-side name checks repeated for each item. Cancelling or encountering an error stops the queue; completed files remain. Nothing is silently overwritten.
5. **Transfers** shows acknowledged bytes, measured average throughput, waiting items and up to 20 recent results for this visit only. Keep this screen open. Closing the workspace or backgrounding the app retires its session. A disconnected operation is not retried. Check the destination before starting again: a partial Android document or a hidden, user-private `.server-launcher-….part` can remain, and a lost final response can make completion ambiguous.

File transfers use [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) grants, not direct storage paths or a broad storage permission. Names and document URIs do not go into the activity journal. Uploads use exclusive staging and SFTP v3 rename, not the overwrite extension. The server must implement standard rename semantics. Changed metadata, missing acknowledgements and short reads are rejected; metadata comparisons do **not** establish cryptographic identity or prevent every server-side race. Listings are bounded to 2,048 entries and 256 response batches. Unsupported or duplicate names and oversized listings produce a partial-listing warning. Links and special files are not downloaded.

### Returning from the Android picker

Only a random picker ticket ID enters this helper’s saved state. The activity retains the selected source metadata and returned Android document handles in memory for up to five minutes. A different SSH account, host fingerprint, key fingerprint, authentication mode or workspace cannot consume the ticket. Cancellation, another lock before completion, timeout or process death requires a new selection. No URI grant is persisted.

After unlock, review both endpoints again. Selecting a destination does not start a download. Android may already have created an empty document; cancelling leaves that document alone. The old SSH session is retired and the transfer must use a newly verified connection. A separately protected host may prompt again.

### Reviewed file actions

Tap a regular file to see the SSH address, account and path. **Preview text** reads up to 32 KiB of plain UTF-8 text without rendering markup. It verifies EOF and metadata, rejects binary data and directional overrides, and discards the preview when the app goes into the background.

- **Copy on host** sends data through this phone in 32 KiB blocks on the same verified session. This consumes network data in both directions but does not create a local document. Choose a new name. The destination starts private rather than inheriting the old mode.
- **Move or rename** uses ordinary SFTP v3 rename with a separately checked destination parent and no overwrite fallback. This may fail across file systems. A failed readback after a move does not undo the operation. Check both folders before trying again.
- **Restrict permissions** can remove grants only, retains owner read permission, and verifies the change on the already-open file handle. Hard links refer to the same file; these changes may also affect other users. Use a separate administration tool to restore permissions.

No recursive delete, ownership change or automatic retry is exposed. Some system directories are read-only and common credential/trust locations are blocked. These checks cannot recognize every secret or path alias; use a dedicated, least-privileged SFTP account with appropriate server-side permissions.

## Desktop clients

**Desktop** supports one-time RDP/VNC endpoints and up to 32 named profiles per workspace. The encrypted Android vault stores profile metadata, not a viewer password, private key, clipboard contents or a decision to trust a certificate. Profiles use the existing workspace notebook; they are not independent credential vaults. Profile updates check the original encrypted-store record and active workspace before writing.

- **Check viewers** only asks Android which installed apps accept the selected link. It is not a network test. For the matching saved Linux host, the separate SSH listeners page can inspect listening sockets. An open port does not prove a desktop is available or secure.
- **Choose a viewer** shows exported handlers by package. Select only a package you trust. The app rechecks the selected component and UID before an explicit handoff. No implicit fallback or remembered default is used. Launching a viewer is logged as **started**, not connected.
- RDP uses the [Microsoft Android URI scheme](https://learn.microsoft.com/en-us/windows-server/remote/remote-desktop-services/remote-desktop-uri). It requests [server authentication level 1](https://learn.microsoft.com/en-us/azure/virtual-desktop/rdp-properties), which refuses connection on certificate verification failure. Compatible clients can also honor audio and reduced visual effects. A different client may ignore these hints. Verify the certificate in the viewer and never bypass a warning.
- VNC uses the `vnc://` link format supported by clients such as [AVNC](https://github.com/gujjwal00/avnc/blob/master/Readme.md). Confirm an encrypted viewer connection or trusted VPN before launching. The launcher does not establish a tunnel or verify the viewer’s transport.
- **Manual connection** copies just the host and port after confirmation. The [sensitive clip flag](https://developer.android.com/reference/android/content/ClipDescription#EXTRA_IS_SENSITIVE) advises Android to suppress previews; it is not access control. No password, profile nickname or key is copied. Use this option when a trusted client cannot open these links.

### Host checks and tunnel boundaries

**Host setup and services** provides a manual checklist. For a matching, pinned SSH host, connect from its overview and select **System services** or **User services**. The app uses the existing SSH systemd inventory, filtered to familiar desktop unit names. No port discovery, software installation or service mutation is performed. An active unit does not prove a desktop protocol is reachable or secure. Review the SSH fingerprint and the viewer certificate separately. Workspace activity records profile edits and viewer handoffs, not the outcome of a login in another app.

An address such as `127.0.0.1` in an external viewer points to the **phone**, not the SSH server. For SSH workspaces, direct viewer launch is disabled for recognized phone-local literals. The launcher does not open a forwarded TCP port: even a random phone loopback port can be reached by other applications, as explained in the [Android security checklist](https://developer.android.com/privacy-and-security/security-tips). A normal `rdp://` or `vnc://` intent cannot authenticate a socket peer. Use a trusted viewer with its own private SSH integration for loopback-only services. A private in-app tunnel would require an embedded client or an authenticated IPC contract with a cooperating viewer.

### Why the Linux viewer is not embedded here

The inspected `Server_Launcher` desktop reference was `materaudit` at `1ba7a3c`. Its `shared/remote_desktop/profile.rs` separates endpoint, display, audio and sharing preferences. Android preserves that distinction for supported options without copying credential references. The desktop `shared/remote_desktop/viewer/launch.rs` depends on an eframe window and process bootstrap, and its Linux viewer uses desktop-specific clipboard/window APIs. Those are not an Android display, touch or lifecycle adapter.

This integration is an external client handoff, not an embedded RDP/VNC engine. The external client owns authentication, certificate prompts, audio, keyboard, clipboard, file redirection and display quality. An embedded port would additionally need a native rendering/input bridge, Android trust and lifecycle handling, tested protocol and codec support per ABI, and controlled end-to-end interoperability tests. No Android device, real viewer, server or live sign-in is exercised by the offline fixtures.

## Offline verification

The Kotlin unit tests exercise host syntax and opt-in policy, profile serialization and compare-and-swap, address-only copy/URI restrictions, and bounded binary document pumps. The Rust `files::` tests use paired, in-memory protocol streams. They do not dial any SSH hosts. For native profile persistence, compile `android/tools/DesktopProfilesSmoke.kt` together with `android/tools/VaultSmoke.kt`, the four data sources `DocumentPump.kt`, `RemoteEndpoint.kt`, `DesktopProfiles.kt`, `ViewerRoute.kt` and generated UniFFI bindings, using the serialization compiler plugin and JVM JNA. Run `dev.serverlauncher.data.DesktopProfilesSmoke` in two separate JVMs with the same empty temporary directory, first with `create`, then `reopen`. This uses the desktop throwaway software wrapper, not Android Keystore or production credentials.
