# Running tools on this phone

**This phone** is the non-root Android workspace. Termux is optional. An SSH workspace refers to a separate host; if its connection is missing, an action for that host must not silently switch to this phone.

## Android command console

Open **This phone → Runtime → Android command console** on Android 10 or later. No Termux link, SSH connection or root access is needed. The console requires Android to run a new private isolated service for each command. A device can still deny it; the app reports unavailable or timed out without trying another execution route.

- Enter one of the exact read-only commands: `id`, `pwd`, `uname`, `uname -a` or `uptime`. Tap **Review**, confirm **Run on this phone?**, then tap **Run once**. **Cancel** returns to the editor without running it. The app calls a fixed Android system utility with fixed arguments, not a shell. Extra arguments, pipes and scripts are not accepted.
- **Last output** shows captured output (up to 16 KiB) and the exit status, including when there was no output. The service gives a command six seconds; the screen waits up to eight seconds including the connection. It distinguishes service refusal or disconnection, a failure to start the tool, a command timeout and a missing reply. It does not retry or use another execution route.
- **Clear output** removes the current result. **Stop waiting** requests cleanup and keeps the console open; it is not proof that the process stopped. **Close** or leaving the foreground clears the draft and result. There is no saved history, running shell, PTY, package installation, storage browsing or background mode through this console.

**Optional phone check:** In a build with this console, review `id` and cancel once, then review and run it. If Android permits execution, look for an ID and an exit status (values vary by device). Check **Clear output**, then close and reopen to verify the editor and output are empty. Enter `id -u` to verify that **Review** is unavailable. These are handset checks, not a claim of compatibility.

## Android shell (built-in preview)

Choose **This phone → Android shell** on Android 9 or later. Try `id`, check the line in **Review**, then tap **Run once**. This opens a new, private Android isolated process for one noninteractive command using the system shell. The launcher refuses to start a shell if it cannot verify isolation. No root access, SSH connection or separate app is needed. A device's execution policy can still prevent the shell from starting.

- Use short foreground commands only. Do not type passwords, start background jobs or expect working directories or variables to carry over. The input and combined output stay out of history. Only the first 16 KiB of output are displayed.
- The service requests termination six seconds after starting the direct shell. The launcher waits up to eight seconds, including binding. **Stop waiting** and leaving the foreground request cleanup; neither confirms the shell or its descendants have exited.
- This is not a Termux distribution, a login terminal or a persistent PTY. Use the linked Termux app for package installation, interactive programs and PRoot. The launcher never silently retries an isolated command through Termux, SSH or its own UID.

## Link Termux

1. Use the **primary Android user** for both apps. Install and open a trusted [Termux build](https://github.com/termux/termux-app#installation) using the standard `com.termux` package and paths. Complete its first start. The [RUN_COMMAND protocol](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent) requires 0.109 or later for results and standard input. Use a current compatible build.
2. In **Link Termux**, grant Server Launcher permission to run commands. If Android did not prompt, check **Server Launcher → Permissions → Additional permissions → Run commands in Termux environment**. Storage and display-over-other-apps permissions are not needed for the background check.
3. In Termux, edit one properties file:
   - Normally use `nano ~/.termux/termux.properties`. If both files exist, this file wins.
   - If **only** `~/.config/termux/termux.properties` exists, use `nano ~/.config/termux/termux.properties` instead. Creating the first file would hide those settings. [Termux 0.118.3 checks these two paths](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java#L596-L602) and [reads the first existing file](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/src/main/java/com/termux/shared/settings/properties/TermuxPropertyConstants.java#L343-L375). If it cannot read that file, the second is not a fallback.

   Keep one active line for this setting: `allow-external-apps=true` (no leading `#`). Save with Ctrl+O, Enter and Ctrl+X, then run `termux-reload-settings`. This is a Termux-wide option, not an allowlist for one caller. Grant command permission only to apps you trust.
4. Return to Server Launcher and stay on **Link Termux** after tapping **Check access**. To check the same executable, run `"$PREFIX/bin/echo" launcher-ok` in Termux. It should print `launcher-ok`. Plain `echo` may use a shell built-in instead. Linking requires a complete matching reply and a successful exit. Recheck after updating or reinstalling Termux.

If Android permission is already granted:

- **Termux blocked external commands**: follow step 3 in Termux. Changing Android permissions again will not change this setting.
- **Termux may still need first-time setup**: Termux reported a [missing file](https://github.com/termux/termux-app/blob/v0.118.3/termux-shared/src/main/java/com/termux/shared/models/errors/FileUtilsErrno.java#L19) before the check ran. Wait for the shell prompt and try step 4 in Termux. If that command fails there, resolve the Termux startup or file error first.

If Termux is installed but **RUN_COMMAND unavailable**, check that the build exposes the [external service and permission](https://github.com/termux/termux-app/blob/v0.118.3/app/src/main/AndroidManifest.xml). Never uninstall to troubleshoot without backing up Termux files first. If the check times out, open Termux to finish initial setup and check for an error notification. Neither that timeout nor a refused service start triggers an automatic retry.

**Disconnect** retires pending replies and removes the saved link. To revoke access, also remove Android's command permission; turn off external apps in Termux if no other integration needs it. A timeout, disconnection or lock can stop the launcher waiting without stopping the external process. Check Termux before retrying.

## Choose where a project runs

- **Termux:** create the project under the Termux home directory and install its dependencies there. For example, a saved directory of `apps/docs` means `~/apps/docs`.
- **PRoot:** set up the guest separately using [PRoot Distro](https://github.com/termux/proot-distro). Use [PRoot-Distro 5.1 or later](https://github.com/termux/proot-distro/releases/tag/v5.1.0). This is a separate package in Termux, not the Android app version. Run **Refresh** on the PRoot screen, then select an installed guest. This reads only `proot-distro list --quiet`, not a catalog, and never chooses a guest for you. The same project directory means `/root/apps/docs` inside the guest. With a project or explicit guest working directory, the guest’s /bin/sh must enter that folder before the command can run. A missing folder stops that run; the launcher does not retry in another folder. The guest root account is not Android root or an isolation boundary.
- **Opening a guest shell or project:** after you review the launch, tap **Open Termux** on the receipt. This opens the existing app without sending the command again. Termux owns the terminal; check its output there. If the receipt was dismissed or Android blocks the switch, open Termux from the Android launcher. No overlay permission or visible notification is required.
- **Long guest names:** names of 251–255 ASCII characters are visible but cannot be launched. [PRoot-Distro](https://github.com/termux/proot-distro/blob/v5.11.0/proot_distro/locking.py#L152-L154) adds a five-character suffix to its lock filename. Choose a guest with at most 250 characters. Names are never shortened or changed.
- **Older guests:** v4 and 5.0 cannot supply that quiet list. After upgrading, an older guest can be absent until its first [manual login in Termux](https://github.com/termux/proot-distro/blob/v5.11.0/README.md#legacy-migration), which can move files and rewrite links. Back up first. Migrate only if you choose, then refresh. An empty list does not prove a guest was deleted.
- **PRoot → Workspace:** choose the guest account’s home directory (defined by the guest) or a saved folder under /root from this phone’s projects. Choosing a project folder opens an interactive /bin/sh in that guest only after you review and confirm. It does not launch the project or copy files into the guest. Changes last only on this page and apply to one guest. Switching guests or leaving the page discards the choice.
- Review the exact target and command each time. Project plans support `npm start`, a named `npm run` script, a Node entry file or a Python static server bound to `127.0.0.1` at the saved port. A script itself decides what code runs and which addresses it listens on. Opening a terminal does not prove the server started.
- Use a separate, verified Linux host for Docker Engine and systemd. **Apps** manages Linux packages, not Android APKs. Install, upgrade and removal may run package scripts, prompt, or fail under the account's current permissions. The launcher neither elevates privileges nor supplies automatic confirmations. For local package changes and downloads, finish and check the outcome in Termux. A handoff does not prove success or return the terminal transcript.

## HTTP, files and device status

- Requests in the **HTTP** tool originate on this phone, **even in an SSH workspace**. Only HTTPS and direct HTTP on `localhost` or `127.0.0.1` are allowed. Other local apps can listen on these ports. No automatic redirect or retry. Do not put secrets in saved route names or paths. Headers, query strings, bodies and responses are not saved to the route book. A copied preview leaves the app for the Android clipboard.
- **Servers → Private HTTP preview** is separate. With a verified SSH connection and an active managed project, review a single GET of the Linux host’s loopback root at the saved port (1024 or above). Confirm that it is your service: a listener alone cannot identify the owner. The host needs Bash, head and curl 7.76+. No login, redirect, browser or new listening port. HTTP has an eight-second limit; only complete UTF-8 text up to 64 KiB is shown, never executed or saved.
- **Devices → This phone** shows Android-reported battery and storage data. Open **Hardware sensors** and start a 60-second check to see available light, proximity and acceleration magnitude readings. They stay in memory only and are cleared when the check ends or you leave the page.
- In **Devices → Files**, use Android's system pickers to choose one document or up to nine images. Preview and copy are limited to 12 MiB per item. Only one downsampled photo is decoded at a time. The chosen provider may store content in the cloud.
- **Connected** lists already authorized ADB devices from Termux or the verified host. Listing can start that runtime's ADB service. Select an online entry and review a specific model, Android release, storage or battery request. There is no automatic pairing, scanning, remote input or private message access. Calls and texts open this phone's system apps for the user to complete.
