# Running tools on this phone

**This phone** is the non-root Android workspace. Termux is optional. An SSH workspace refers to a separate host; if its connection is missing, an action for that host must not silently switch to this phone.

## Link Termux

1. Install and open a trusted [Termux build](https://github.com/termux/termux-app#installation) using the standard `com.termux` package and paths. Complete its first start. The [RUN_COMMAND protocol](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent) requires 0.109 or later for results and standard input. Use a current compatible build.
2. In **Link Termux**, grant Server Launcher permission to run commands. If Android did not prompt, check app permissions for Server Launcher.
3. In Termux, edit `~/.termux/termux.properties` to set `allow-external-apps=true`, then run `termux-reload-settings`. This is a Termux-wide option, not an allowlist for one caller. Grant command permission only to apps you trust.
4. Tap **Check access**. The probe runs `echo launcher-ok`. Linking requires a complete matching reply and a successful exit. Recheck after updating or reinstalling Termux.

**Disconnect** retires pending replies and removes the saved link. To revoke access, also remove Android's command permission; turn off external apps in Termux if no other integration needs it. A timeout, disconnection or lock can stop the launcher waiting without stopping the external process. Check Termux before retrying.

## Choose where a project runs

- **Termux:** create the project under the Termux home directory and install its dependencies there. For example, a saved directory of `apps/docs` means `~/apps/docs`.
- **PRoot:** set up the guest separately using [PRoot Distro](https://github.com/termux/proot-distro). Refresh in the PRoot screen with a version supporting `proot-distro list --quiet`, then select an installed guest. Refresh never picks a different guest for you. The same project directory means `/root/apps/docs` inside the guest. With a project or explicit guest working directory, the guest’s /bin/sh must enter that folder before the command can run. A missing folder stops that run; the launcher does not retry in another folder. The guest root account is not Android root or an isolation boundary.
- **PRoot → Workspace:** choose the guest account’s home directory (defined by the guest) or a saved folder under /root from this phone’s projects. Choosing a project folder opens an interactive /bin/sh in that guest only after you review and confirm. It does not launch the project or copy files into the guest. Changes last only on this page and apply to one guest. Switching guests or leaving the page discards the choice.
- Review the exact target and command each time. Project plans support `npm start`, a named `npm run` script, a Node entry file or a Python static server bound to `127.0.0.1` at the saved port. A script itself decides what code runs and which addresses it listens on. Opening a terminal does not prove the server started.
- Use a separate, verified Linux host for Docker Engine and systemd. **Apps** manages Linux packages, not Android APKs. Install, upgrade and removal may run package scripts, prompt, or fail under the account's current permissions. The launcher neither elevates privileges nor supplies automatic confirmations. For local package changes and downloads, finish and check the outcome in Termux. A handoff does not prove success or return the terminal transcript.

## HTTP, files and device status

- Requests in the **HTTP** tool originate on this phone, **even in an SSH workspace**. Only HTTPS and direct HTTP on `localhost` or `127.0.0.1` are allowed. Other local apps can listen on these ports. No automatic redirect or retry. Do not put secrets in saved route names or paths. Headers, query strings, bodies and responses are not saved to the route book. A copied preview leaves the app for the Android clipboard.
- **Servers → Private HTTP preview** is separate. With a verified SSH connection and an active managed project, review a single GET of the Linux host’s loopback root at the saved port (1024 or above). Confirm that it is your service: a listener alone cannot identify the owner. The host needs Bash, head and curl 7.76+. No login, redirect, browser or new listening port. HTTP has an eight-second limit; only complete UTF-8 text up to 64 KiB is shown, never executed or saved.
- **Devices → This phone** shows Android-reported battery and storage data. Open **Hardware sensors** and start a 60-second check to see available light, proximity and acceleration magnitude readings. They stay in memory only and are cleared when the check ends or you leave the page.
- In **Devices → Files**, use Android's system pickers to choose one document or up to nine images. Preview and copy are limited to 12 MiB per item. Only one downsampled photo is decoded at a time. The chosen provider may store content in the cloud.
- **Connected** lists already authorized ADB devices from Termux or the verified host. Listing can start that runtime's ADB service. Select an online entry and review a specific model, Android release, storage or battery request. There is no automatic pairing, scanning, remote input or private message access. Calls and texts open this phone's system apps for the user to complete.
