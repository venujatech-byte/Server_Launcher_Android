# Android connections and file access

## SSH and SFTP

1. In **Add host** enter the name, address, SSH account and port. Select **Password → Verify host** or **SSH key → Check host key**. Compare the fingerprint against a trusted, independent source before approving it. The check exchanges host keys only; it does not sign in. Saving offline is also possible, but a missing, changed or previously unchecked key blocks sign-in until verified.
2. For a password, open the saved host overview, choose **Enter SSH password**, check the account and endpoint, then tap **Connect once**. On a protected host unlock the device first; an expired device authorization requires another unlock. Type the password again after disconnecting. It stays out of the saved profile, logs, backups and automatic retries. **Edit host → SSH** separately offers an optional encrypted password-file import or ED25519 key. Automatic sign-in requires opt-in, a pinned host, a stored identity and no additional unlock. Remote file access uses the same native SSH session; no identity is exported to Termux or a viewer.
3. Open **Files → Remote → Browse SFTP**. SFTP v3 must be enabled for that account. Choose a subfolder or go up. Select a regular file to inspect its metadata and save a copy with Android’s document picker. The phone tab can select one document or browse a folder explicitly granted by the Android picker. The folder grant is not saved. Listings are limited to 512 provider entries and a depth of 64. Review the SSH endpoint and account, source, destination and name before sending.
4. To upload several documents, open **Remote → Upload** and select up to 20 in Android’s picker. The review shows the aggregate size when known, each source and its editable destination name. Duplicate or visibly occupied names must be changed first. Transfers run one at a time, with server-side name checks repeated for each item. Cancelling or encountering an error stops the queue; completed files remain. Nothing is silently overwritten.
5. **Transfers** shows acknowledged bytes, measured average throughput, waiting items and up to 20 recent results for this visit only. Keep this screen open. Closing the workspace or backgrounding the app retires its session. A disconnected operation is not retried. Check the destination before starting again: a partial Android document or a hidden, user-private `.server-launcher-….part` can remain, and a lost final response can make completion ambiguous.

File transfers use [Storage Access Framework](https://developer.android.com/training/data-storage/shared/documents-files) grants, not direct storage paths or a broad storage permission. Names and document URIs do not go into the activity journal. Uploads use exclusive staging and SFTP v3 rename, not the overwrite extension. The server must implement standard rename semantics. Changed metadata, missing acknowledgements and short reads are rejected; metadata comparisons do **not** establish cryptographic identity or prevent every server-side race. Listings are bounded to 2,048 entries and 256 response batches. Unsupported or duplicate names and oversized listings produce a partial-listing warning. Links and special files are not downloaded.

### Authentication and overview limits

**Password** uses [standard SSH password authentication](https://www.rfc-editor.org/rfc/rfc4252#section-8). A server that only offers keyboard-interactive cannot use this field even if its prompt looks like a password. Keyboard-interactive prompts, OTP challenges and required multi-method sequences are not supported. Use an authentication method the server already permits or a client that supports its policy.

A verified sign-in does not require an unrestricted shell. If the account cannot run the overview probe or the probe times out while the same SSH session remains active, the overview may have no metrics. SFTP remains available when the server authorizes that subsystem for the same session.

### Tailscale SSH

1. Sign in and connect this phone in the [official Android Tailscale app](https://tailscale.com/docs/install/android). The server must have [Tailscale SSH](https://tailscale.com/docs/features/tailscale-ssh) enabled and its tailnet policy must permit the requested account. Ordinary SSH over the VPN still uses the normal key or password controls.
2. In **Add host**, choose **Tailscale**, enter the server’s Tailscale IP or MagicDNS name, port **22** and Linux username. Tap **Verify host** and compare its SSH host fingerprint independently. For an existing host, use the verified profile on port 22. Select **Overview → Use Tailscale SSH**. No saved key or password is required. **Open Tailscale app** is a separate shortcut for joining the tailnet, not an SSH approval.
3. Review the account and host, then choose **Connect with Tailscale**. If the server requires a check, select **Open Tailscale login** on this phone. Only the recognized official HTTPS check at `login.tailscale.com/a/…` is supported. No arbitrary server link, password fallback or automatic browser launch is allowed. Check the destination and requested host in your trusted browser, then return here and press **Continue** after SSH accepts the connection. No extra page opens when policy allows the connection directly.

The check expires after three minutes. Returning from a browser alone never grants access. Cancelling, leaving the workspace, changing the trusted host, locking or closing the app discards the attempt. If App Lock locks on exit, unlock and start a fresh connection after approval; for per-connection checks keep Server Launcher visible in split screen. Self-hosted login providers and unrecognized banners cannot launch links.

### Returning from the Android picker

Only a random picker ticket ID enters this helper’s saved state. The activity retains the selected source metadata and returned Android document handles in memory for up to five minutes. A different SSH account, host fingerprint, key fingerprint, authentication mode or workspace cannot consume the ticket. Leaving the screen inside Server Launcher also discards the request, even if you return with Back. Cancellation, another lock before completion, timeout or process death requires a new selection. No URI grant is persisted.

When prompted after a picker, use the same verified account and sign-in method: **Enter SSH password** for a one-time password, **Use Tailscale SSH** for a Tailscale session, or **Reconnect to verified SSH** for a saved identity. You do not need to store a new credential. One-time and Tailscale selections are discarded when the app locks or the connection owner changes.

With App Lock off, **Open Tailscale login** can hold the unconsumed SFTP or PNG picker result during one browser check. Return and tap **Continue** to finish connecting before the document is reviewed. The original five-minute selection deadline and three-minute login deadline still apply. A prepared PNG or approved transfer never carries through a browser check.

SFTP retires the previous session even if the picker stayed in split screen. After signing in, review both endpoints and confirm the transfer. Selecting a destination does not start a download. Android may already have created an empty document; cancelling leaves that document alone.

### Reviewed file actions

Tap a regular file to see the SSH address, account and path. **Preview text** reads up to 32 KiB of plain UTF-8 text without rendering markup. It verifies EOF and metadata, rejects binary data and directional overrides, and discards the preview when the app goes into the background.

- **Copy on host** sends data through this phone in 32 KiB blocks on the same verified session. This consumes network data in both directions but does not create a local document. Choose a new name. The destination starts private rather than inheriting the old mode.
- **Move or rename** uses ordinary SFTP v3 rename with a separately checked destination parent and no overwrite fallback. This may fail across file systems. A failed readback after a move does not undo the operation. Check both folders before trying again.
- **Restrict permissions** can remove grants only, retains owner read permission, and verifies the change on the already-open file handle. Hard links refer to the same file; these changes may also affect other users. Use a separate administration tool to restore permissions.

No recursive delete, ownership change or automatic retry is exposed. Some system directories are read-only and common credential/trust locations are blocked. These checks cannot recognize every secret or path alias; use a dedicated, least-privileged SFTP account with appropriate server-side permissions.

## Desktop clients

**Desktop** supports one-time RDP/VNC endpoints and up to 32 named profiles per workspace. The encrypted Android vault stores profile metadata, not a viewer password, private key, clipboard contents or a decision to trust a certificate. Profiles use the existing workspace notebook; they are not independent credential vaults. Profile updates check the original encrypted-store record and active workspace before writing.

### Private RDP over an existing SSH session

1. **Before connecting**, ask the trusted server owner, through a separate trusted channel, for the SHA-256 of the **entire DER-encoded RDP leaf certificate** in use on this server. It is not a Windows SHA-1 thumbprint, an SSH fingerprint, a public-key digest or a hash of PEM text. Get a fresh fingerprint from the owner after renewal or rotation. Do not trust a value supplied only by the endpoint you are checking.
2. Verify the SSH host key and sign in, then open **More → Desktop → RDP** (or use the **Desktop** shortcut in Overview). Keep **Copy address only** off. Use the saved host address or `127.0.0.1`, port **3389**. Select **Open built-in RDP**. No separate Android viewer is needed. The SSH server must allow a channel to **its own** `127.0.0.1:3389`. No port opens on the phone.
3. Keep **TLS + NLA** (the default on every review) for servers supporting CredSSP with NTLM. Only for a trusted **xrdp** server without NLA, deliberately select **xrdp TLS only**. This sends the password to that server in the RDP Client Info message inside pinned TLS over SSH. Neither mode uses plaintext RDP security, retries with another mode or hands off to another app on failure.
4. Enter 64 hex digits, optionally separated by colons between each byte pair. Compare **all** displayed bytes with the independent value. Select **I verified this RDP fingerprint**. The fingerprint is the trust anchor, not a hostname or public CA lookup. The TLS peer must prove possession of the matching key and the certificate must match the pin and pass validity and usage checks. If the check fails, stop and contact the owner.
5. Enter the masked RDP account (`name`, `DOMAIN\name` or `name@domain`) and password. The app does not save them. Changing the mode or certificate clears the login and requires a new review. Choose 800 × 600, 1024 × 768 (default) or 1280 × 720, then **Connect view only**. Turn on **Allow input** first only if you want the limited controls described below. A connection is not proof that the remote OS accepted the account.

**Play remote sound** is optional for each RDP connection, including view-only. It needs server support for the sound channel and 16-bit PCM, mono or stereo, at 44.1 or 48 kHz. Playback starts only after a visible frame and an audio focus grant. **Mute**, leaving the viewer, losing focus or removing an output device stops playback. Reconnect and opt in again to resume. Audio is never written to a file; no microphone is requested. Late or excess samples can be dropped to keep sound responsive.

The private client requests a fixed, 32-bit lossless bitmap display. It has no dynamic resizing, advanced graphics pipeline, KDC/web sign-in, auto-reconnect or writable drive mapping. The optional text clipboard and remote image preview require the RDP clipboard channel and server policy support. External viewer options do not change this. Zoom, on-screen keys and disconnect follow the same rules as VNC below. Servers that require incompatible authentication or graphics features are not supported. Do not weaken server security for compatibility.

### Share one read-only file with the RDP server

Keep sharing off unless you trust the **server**, not just the desktop account. The server can keep a copy. This is an in-memory snapshot, not a mounted phone folder or an SFTP upload.

1. Start with a verified SSH connection. In the private RDP panel, choose **Choose one read-only file** and select one local document (1 byte to 1 MiB). The picker can end SSH; reconnect to the same verified host if prompted. If App Lock discards the selection, choose it again. Never disable a security control to keep a file selected.
2. Within two minutes of preparing the snapshot, verify the RDP certificate and account. Check the SSH endpoint, RDP mode, certificate fingerprint and file size. Only **Share and connect** offers the snapshot to that login. Changing the approved certificate or route requires a new review.
3. When supported by the server, look for **Shared.bin** on **SHARED**. Windows normally exposes it at `\\tsclient\SHARED\Shared.bin`. The xrdp location depends on its configuration. No original name, URI, folder or provider access is redirected. The server cannot save changes back to the phone.

The share requires the file-redirection channel and a server logon signal. A server can send that signal without a visible desktop, so consent must come before connecting. A successful connection is not proof of file access or delivery. Remote policy can block sharing. Focus loss ends the sharing session, but it cannot recall bytes already sent.

### Private VNC over an existing SSH session

1. Verify the SSH host key and sign in to that workspace. The viewer does not connect or reconnect to SSH for you.
2. In **More → Desktop → VNC**, leave **Copy address only** off. Enter the saved host address or `127.0.0.1` and the VNC service port (5900–5999). **Open built-in VNC** always targets **that SSH server’s** own `127.0.0.1`, never another address, phone port or third-party app. Check the account, SSH fingerprint and service port.
3. The host must already permit this SSH channel and run an [RFB 3.8](https://www.rfc-editor.org/rfc/rfc6143) service supporting raw pixels and VNC password authentication. The separate VNC password must be 1–8 printable ASCII characters. The field is masked, not saved or automatically retried. Never reuse the SSH or vault password. Classic VNC authentication is weak: keep the service private and trust the SSH host. Do not relax the server’s security settings to make this work.
4. Select **Connect view only**. For control, explicitly turn on **Allow input** before connecting. Tap for a click, press and hold for a right-click, or use one of the named keys. There is no background keyboard capture, automatic clipboard synchronization, recording, audio or file redirection. An input sent while the prior one is pending is ignored rather than queued.
5. Use **Zoom 2×**, **Zoom 4×**, then **Fit screen**. Drag to pan at higher zoom. Use **Disconnect** or Back to leave. Pausing the app, leaving the screen or retiring the SSH session also ends the viewer. A new connection requires a fresh review.

The private viewer accepts a fixed screen up to 4,096 pixels on each axis and at most 2,359,296 pixels in total. Each update is limited to 1,024 rectangles and the same aggregate pixel bound. Android reuses one display bitmap and a stripe buffer of at most 256 KiB, updating only received rectangles. Polling is capped at 25 updates per second, not a guaranteed frame rate. Unsupported authentication, protocol responses, image sizes and interrupted sessions fail closed. The SSH host controls which process owns the loopback service; an SSH pin does not verify a separate VNC server identity.

### Type ordinary text in a private session

RDP input requires server support for Fast-Path input. Without the optional Unicode capability, clicks and named keys still work but **Type text** is unavailable. With **Allow input** on, focus the correct field in the remote desktop first. Select **Type text** in the viewer controls, check the destination and draft, then choose **Send** once. The visible draft accepts one line of up to 128 Unicode characters. Controls and hidden direction marks are rejected. This is not a password channel. The remote app and keyboard may handle characters differently. There is no automatic Enter, retry, paste or background key listener. The viewer rejects concurrent input while a send is pending. Discarding, leaving the screen or pausing clears the draft; text already sent cannot be recalled.

### Transfer one line of text in a private RDP or VNC session

**Text clipboard** is off until you enable **Allow input** and then this separate switch before connecting. Turning input off clears that choice. There is no clipboard watcher, automatic paste, background transfer or app history. Losing window focus ends a sharing session. Do not transfer secrets: clipboard contents may be visible to other apps. Neither disconnect nor expiry can recall an item already transferred.

- **Phone → remote:** Choose **Clipboard → Read text from phone**. Check the destination and full preview. Only a single unstyled plain text item is accepted, not a sensitive-marked clip, attached URI, file, HTML or intent. For VNC choose **Send to remote**. For RDP choose **Offer to remote**: an accepted offer permits one Unicode text request within 30 seconds, not proof of delivery. A remote app may read it before you paste, or another clipboard update can replace it. Paste manually.
- **Remote → phone:** On RDP, copy remotely **first**, then choose **Clipboard → Request remote text**. Only the current Unicode text format is requested, once, with a 20-second deadline. An old reply must clear before another request. On VNC, choose **Clipboard → Wait for remote copy** **before** copying on the remote desktop within 20 seconds. In both cases, the remote server controls which text it sends. Inspect the one-shot preview, then **Copy to phone** to replace the phone clipboard. The [sensitive flag](https://developer.android.com/reference/android/content/ClipDescription#EXTRA_IS_SENSITIVE) suppresses many previews but is not access control.

A preview expires in 30 seconds. Each transfer accepts 1–4,096 characters on a single line without controls or hidden direction marks. [Classic VNC](https://www.rfc-editor.org/rfc/rfc6143#section-7.5.6) is limited to Latin-1. Unrepresentable characters are rejected, not substituted. No image or file formats are offered.

### Preview one remote RDP clipboard image

During the built-in RDP connection review, after verifying the certificate, turn on **Allow input** and separately enable **Allow remote image preview**. This does not enable text clipboard. Copy an image on the remote desktop, then choose **Remote image → Request image preview**. The same authenticated RDP connection requests the supported format once. A preview is visible only in the protected viewer for at most 30 seconds and is discarded on close or loss of focus, connection or workspace. Nothing is copied to the phone clipboard, saved, shared or sent back. An incomplete request may end the viewer rather than retry.

The remote server controls what it returns. Both the RDP clipboard channel and a compatible remote clipboard are required: uncompressed 24- or 32-bit CF_DIB, up to 2,048 pixels per side, 1,000,000 pixels total and a 4 MiB channel message. PNG, DIBv5, file clipboard and VNC images are not supported by this preview. The opt-in is not offered in a PNG export or RDP shared-file review.

## Save one private viewer frame

1. **Before connecting**, select **Prepare a PNG export → Choose PNG** and create a new local PNG with the [system document picker](https://developer.android.com/training/data-storage/shared/documents-files#create-file). The picker can end SSH and lock the app. Unlock normally and sign back in with the same method if prompted. The picker can leave an empty document even if you cancel.
2. Start a private RDP or VNC review for this account within five minutes. Selecting a destination does not connect, capture or save anything by itself. The app does not save the document grant, and it does not open the picker while viewing: leaving the app ends that session.
3. After the first screen arrives, choose **Review PNG**. This freezes a separate copy of the **entire remote frame**, even when zoomed, not the phone screen. Check the image, account, filename and provider. Choose **Discard frame** to return without writing, or **Save PNG** for one attempt. A PNG is **not encrypted** by this app; use a trusted location. An interrupted save can leave an empty or partial file. Check it yourself before sharing.

View-only does not enable input. There is no background capture, automatic screenshot, clipboard copy, app cache image or folder permission. A single temporary review bitmap uses at most 9 MiB of pixels. The encoder streams to a newly created empty, size-reporting document without requesting truncation. Cancellation blocks subsequent writes but cannot recall bytes already sent to a provider.

### External viewers

- **Check viewers** only asks Android which installed apps accept the selected link. It is not a network test. For the matching saved Linux host, the separate SSH listeners page can inspect listening sockets. An open port does not prove a desktop is available or secure.
- **Choose an external viewer** is optional and shows exported handlers by package. Select only a package you trust. The app rechecks the selected component and UID before an explicit handoff. No implicit fallback or remembered default is used. Launching a viewer is logged as **started**, not connected.
- RDP uses the [Microsoft Android URI scheme](https://learn.microsoft.com/en-us/windows-server/remote/remote-desktop-services/remote-desktop-uri). It requests [server authentication level 1](https://learn.microsoft.com/en-us/azure/virtual-desktop/rdp-properties), which refuses connection on certificate verification failure. Compatible clients can also honor audio and reduced visual effects. A different client may ignore these hints. Verify the certificate in the viewer and never bypass a warning.
- VNC uses the `vnc://` link format supported by clients such as [AVNC](https://github.com/gujjwal00/avnc/blob/master/Readme.md). Confirm an encrypted viewer connection or trusted VPN before launching. An external viewer receives no launcher tunnel and must provide its own secure transport.
- **Copy address only** copies just the host and port after confirmation. The [sensitive clip flag](https://developer.android.com/reference/android/content/ClipDescription#EXTRA_IS_SENSITIVE) advises Android to suppress previews; it is not access control. No password, profile nickname or key is copied. Use this option when a trusted client cannot open these links.

### Host checks and tunnel boundaries

**Host setup and services** provides a manual checklist. For a matching, pinned SSH host, connect from its overview and select **System services** or **User services**. The app uses the existing SSH systemd inventory, filtered to familiar desktop unit names. No port discovery, software installation or service mutation is performed. An active unit does not prove a desktop protocol is reachable or secure. Review the SSH fingerprint and the viewer certificate separately. Workspace activity records profile edits and viewer handoffs, not the outcome of a login in another app.

An address such as `127.0.0.1` in an external viewer points to the **phone**, not the SSH server. For SSH workspaces, direct viewer launch is disabled for recognized phone-local literals. The launcher does not open a forwarded TCP port: even a random phone loopback port can be reached by other applications, as explained in the [Android security checklist](https://developer.android.com/privacy-and-security/security-tips). A normal `rdp://` or `vnc://` intent cannot authenticate a socket peer. Use a built-in private route above for compatible services. All external clients need their own secure transport.

### How this differs from the Linux viewer

The inspected `Server_Launcher` desktop reference was `materaudit` at `1ba7a3c`. Its `shared/remote_desktop/profile.rs` separates endpoint, display, audio and sharing preferences. Android preserves that distinction for supported options without copying credential references. The desktop `shared/remote_desktop/viewer/launch.rs` depends on an eframe window and process bootstrap, and its Linux viewer uses desktop-specific clipboard/window APIs. Those are not an Android display, touch or lifecycle adapter.

Android shares a limited in-app renderer for RDP and VNC instead of the desktop windowing stack. An explicitly selected external client owns authentication, certificate prompts, audio, keyboard, clipboard, file redirection and display quality for that handoff.

## Offline verification

Android 36 Robolectric tests use synthetic document metadata, bitmap rectangles and UniFFI `NoHandle` fakes for the review, view-only default, input opt-in and teardown paths. They are not a physical device, a real viewer, a live server or an interoperability test. The Kotlin unit tests exercise host syntax and opt-in policy, profile serialization and compare-and-swap, address-only copy/URI restrictions, and bounded binary document pumps. The Rust `files::` tests use paired, in-memory protocol streams. They do not dial any SSH hosts. For native profile persistence, compile `android/tools/DesktopProfilesSmoke.kt` together with `android/tools/VaultSmoke.kt`, the four data sources `DocumentPump.kt`, `RemoteEndpoint.kt`, `DesktopProfiles.kt`, `ViewerRoute.kt` and generated UniFFI bindings, using the serialization compiler plugin and JVM JNA. Run `dev.serverlauncher.data.DesktopProfilesSmoke` in two separate JVMs with the same empty temporary directory, first with `create`, then `reopen`. This uses the desktop throwaway software wrapper, not Android Keystore or production credentials.
