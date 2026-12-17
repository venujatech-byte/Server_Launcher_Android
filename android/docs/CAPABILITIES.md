# What works where

Match the numbered [Android reference screens](https://github.com/venujatech-byte/server_launcher_ui) to an actual destination below. One live view often covers a group of examples. A reference is not an extra permission, a hardware test, or a claim that all desktop integrations ship on Android.

**Choose a workspace first.** This phone uses Android APIs. Termux runs local commands only after linking. PRoot runs a Linux user space, not a privileged Android service manager. SSH means an account on a separate Linux host with a verified key. The app does not silently switch targets or elevate privileges.

For desktop differences, see [Linux feature parity](LINUX_PARITY.md). For the runtime design and source comparisons, see [Local console and embedded Linux boundaries](EMBEDDED_RUNTIME_BOUNDARIES.md).

## Home and Linux workspaces

| Reference | Open | Available and not available |
| --- | --- | --- |
| 001–005 | Home, Workspaces, Quick launch | Switch targets in the left drawer. Home contains the selected workspace’s tools and settings. Home, Servers, Console, Docker, Sensors and Apps open directly from the bottom bar. Quick launch searches saved projects or command names; opening a match starts review, not execution. |
| 006–009 | [Local tools](LOCAL_TOOLS.md) | On this phone, the [Android command console](LOCAL_TOOLS.md#android-command-console) runs one reviewed command from a fixed read-only list (9+, device policy permitting), replacing the experimental Android shell preview. Optional linked Termux/PRoot remain separate. No automatic fallback, Android root or bundled Linux distribution. |
| 010–014 | SSH host, Security, Power | Verify the SSH host key before using a one-time password, saved identity or [Tailscale SSH](REMOTE_CONNECTIVITY.md#tailscale-ssh) on port 22. The foreground Home can attempt the separately chosen saved mode once; it never guesses Tailscale. Review restart or shutdown on that host. A socket count cannot establish project ownership or all pending jobs. Check work before disconnecting. |
| 015–016 | Ports | Inspect the SSH host’s TCP/UDP listeners with `ss`, or `netstat` when `ss` is absent. A label is one process name visible to `ss` or a conventional name based on the port. Other socket holders may be missing. A saved TCP port match does not prove process ownership, health or external reachability. |
| 017–025 | [Servers](PROJECTS.md) | Manage launch plans, folders, groups and links. Review a supported Node, npm or Python start. Managed remote services support lifecycle actions, status and journal. Groups are for browsing, not bulk execution. No startup hooks or arbitrary environment injection. |
| 026–028 | HTTP, Servers → Private HTTP preview | Phone-originated HTTPS or explicit loopback HTTP. A separate reviewed host preview returns one limited, inert text response from an active managed project. It is not an embedded browser, a public link or a tunnel. |
| 029–035 | Console, Commands, Scripts | Review one command or script and see bounded results. **Interactive SSH terminal** opens a basic foreground shell on the exact verified host after separate review; typed input goes directly to the reviewed host. The keyboard and accessory keys send ordered input; if the bounded input queue fills, the shell closes instead of skipping keystrokes. SSH transport fragments do not create extra display line breaks. No full-screen emulation, app clipboard access, persistence or reattachment. The phone command console and interactive Termux are separate. |
| 036–042 | Services | See loaded and installed system/user services, status, paths, dependencies and recent journal. **Check manager** reads the selected manager’s readiness; it does not grant access or start a service. In **Links**, read a directly linked eligible service’s current status in the same verified scope. Other relationships remain reference-only. Create a user service or review an allowed action. No automatic sudo, raw system unit editor or timer administration. |
| 043–046 | Apps | Linux packages on the selected supported runtime. Review changes and complete interactive local steps in Termux. No persistent job queue or Android APK installer. |
| 047–052 | System monitor → Processes | SSH process snapshots, descriptor numbers, memory totals and cumulative I/O. The I/O tab’s **Review I/O rate** asks you to review the current name, PID, account IDs and start marker, then measure one short stretch of kernel-accounted storage I/O. A reused PID, missing counters, or invalid interval is unavailable, not zero. No raw memory contents, memory map dump, process arguments, polling or kill control in this check. |
| 053–061 | System monitor | On SSH, inspect available CPU, memory, graphics, storage, wireless, network, power, Bluetooth and thermal readings. CPU can show reported logical-CPU clocks. A separate **Logical CPU usage** view samples each reported CPU for about one second on the verified SSH host only when requested. It reports execution as a share of the measured interval; idle, I/O wait and time unavailable to a virtual CPU are not execution. Missing counters, resets and changed CPU IDs are never shown as zero. **Reported whole disks** is a separate, manually opened Linux kernel inventory, not mounted-space totals or proof the devices are physical. Phone mode is limited to Android-reported CPU, memory, storage, network, power and temperature. Missing data is not a zero reading. |

## Docker on a verified Linux host

The existing account must already be authorized for the host’s Docker Engine. That access can be as powerful as root on the host. Use trusted projects only. Docker and Compose are not run inside the phone’s PRoot guest.

| Reference | Open | Available and not available |
| --- | --- | --- |
| 062–064 | Docker → Overview | Inspect an existing engine on the host’s standard Unix socket. **Check Docker prerequisites** separately checks the account’s CLI and conventional socket visibility without opening a socket or running Docker. It cannot confirm the daemon is running. No unattended daemon setup or alternate network endpoint. |
| 065–073 | Containers | Inspect state, logs and stats. **Follow** displays recent reported CPU/RAM trends only while looking at that container; it does not add polling or save a history. Review lifecycle actions, a rename of the exact container, removal, a noninteractive shell script or creation with typed limits, restart policy and loopback-only TCP ports. No arbitrary host mounts or privileged flags. |
| 074–083 | Images | View image details and history. Review pull, tag, push, removal and host-side tar load/save. Registry authentication must already work on the host; no in-app registry password manager. |
| 084–092 | Build, Dockerize | Review a trusted project directory and tagged build. Dockerize previews supported Vite/npm files, not every framework. Check the Dockerfile, sources and ignore rules before building. |
| 093–097 | Compose | Review an explicit project and file, inspect services, fetch recent logs or apply supported actions. Up neither builds nor pulls. In the separate project list, select a valid project name and explicitly read the container IDs, names and states reported for that exact label (up to 256). A matching label does not identify the Compose file, prove that Compose created it, or show live health. Incomplete results are unavailable. No arbitrary YAML editor. |
| 098–103 | Volumes, Networks | Inspect, create or review removal of one resource. A local network can show current daemon-reported attachments without assuming container state or reachability. No generic driver/option string or forced removal. |
| 104–107 | Jobs | Follow a reviewed job, view reported build steps and expand their captured sublogs. Live **Steps** can retain the explicitly labelled previous view while a revision is read for the same job. Raw, Copy and Save use bounded captured output. Up to eight results stay in the SSH session with a shared size limit. Leaving or timing out is not proof the remote job stopped. |
| 108–109 | Disk usage | Inspect reported use and reclaimable figures. Remove an explicitly selected resource through its own review; no broad prune. |

**Named volume attachments.** The app does not identify a named volume’s attached containers or enumerate their mount paths. Docker’s [volume filter](https://github.com/moby/moby/blob/docker-v29.3.1/daemon/list.go#L460-L488) matches names or paths without checking mount type. For example, `alpine` can match both an image mount called `alpine` and a named volume called `alpine`.

## Files, desktops and devices

| Reference | Open | Available and not available |
| --- | --- | --- |
| 110–115 | [Files](REMOTE_CONNECTIVITY.md#ssh-and-sftp) | Android document/folder picker; SSH SFTP browsing, preview, download, reviewed upload queue, copy, move and permission restriction. No recursive delete or unscoped device storage. |
| 116–121 | [Desktop](REMOTE_CONNECTIVITY.md#desktop-clients) | Named profiles or one-off endpoints. The built-in viewers travel through verified SSH to the host’s loopback. RDP requires a separately checked certificate fingerprint; TLS + NLA is the default. TLS-only xrdp is a deliberate choice, not a fallback. VNC requires compatible private RFB 3.8. Edit remote host stores only supported non-secret viewer defaults tied to the verified owner, and flags unsupported desktop options without enabling them. |
| 122–127 | Desktop, Ports, Services | Inspect a listener and available services, then review the actual route. No remote desktop installer, automatic certificate trust or weakening a server’s security settings. |
| 128–130 | Private RDP or VNC | Fit, zoom, pan and disconnect. View-only by default. Opt into pointer clicks, named keys or a reviewed line of text. **Set scroll target** selects a point without clicking; **Scroll up/down** then sends one explicit wheel step while the same viewer and point remain valid. A keystroke is not proof that the server displayed it. External viewers are a separate handoff and set their own policies. |
| 131 | Sharing | Separate, opt-in RDP/VNC text clipboard with a one-item preview. Foreground sound is a separate RDP-only choice. RDP can offer [one read-only file snapshot](REMOTE_CONNECTIVITY.md#share-one-read-only-file-with-the-rdp-server). RDP can separately preview one compatible remotely copied image in the foreground. In an eligible verified NLA session, separately choose and review one small static phone PNG and explicitly offer its prepared pixels. No Android image clipboard write, automatic sync, microphone, directory or write-back. SFTP is a separate file transfer. |
| 132 | Save PNG | Choose a document before connection, then review and save one full foreground frame. No recording or background capture. |
| 133–135 | Devices → Connected | Review already authorized ADB devices on Termux or the SSH host. Listing can start that runtime’s ADB service. No automatic pairing, screen mirroring or remote input. |
| 136–140 | Devices → This phone, Files | Open the phone’s dialer, message composer or the app’s notification settings. Choose photos for review or save-copy. No private message, call history or notification relay. |
| 141–144 | Devices → Diagnosis, Sensors, Files | Review selected Android version, battery and storage information; inspect supported phone sensors briefly. Open a local Android provider or system app settings. Not an ADB file browser or APK inspector. |
| 145–149 | Device boundaries | No paired-device clipboard, ADB console, wireless pairing, bootloader controls or remote display customization. Local system settings, Termux and SSH are separate tools. |

## Settings, security and recovery

| Reference | Open | Available and not available |
| --- | --- | --- |
| 150–153 | Settings | Search groups; choose a theme, accent, font size, startup tab, host checks and lock interval. No editable shell probe timeouts. |
| 154–157 | Data & backups, Shortcuts, Keyboard, Desktop | Pin, remove or reorder up to three shortcuts. Hardware key bindings are fixed. Desktop opens the viewer profiles, not a global display/quality preset panel. |
| 158–162 | Activity logs, About, Diagnostics | Filter by source, result, time or search; group, export or clear the selected workspace’s activity metadata. Export only the reviewed rows as TXT, CSV or JSON. Optional encrypted retention of 100, 500 or 1,500 events. No combined raw command/output archive. The report describes available prerequisites, not a live test of every host. |
| 163–170 | [Security → Protection](../../docs/android-vault.md) | Hardware-backed local key, optional passphrase, one-time recovery key with full re-entry, password replacement and recovery-key rotation. Recovery resets a password on this installation; it does not recover a lost device key. |
| 171–173 | Data & backups | Export an encrypted Android document; verify readback. Optional daily copies run on unlock and keep seven verified device copies. A local copy is not a portable backup or a configurable background schedule. |
| 174–177 | Review and restore | Check summary, explicitly confirm replacement, create a safety copy, renew SSH trust and unlock again. Not a merge, silent import or desktop backup conversion. |

## What to validate before distribution

Host tests can check parsing, packet bounds, cooldowns, route changes, simulated screens and package contents. They cannot establish host compatibility or hardware behavior. Check a physical phone with a hardware-backed Keystore, an actual Termux/PRoot setup, authorized disposable Linux services, and real RDP and VNC servers before relying on this build. Follow the [device checklist](../README.md#device-checks-before-distribution) and [release setup](../../docs/releases.md). No release key belongs in the app or its repository.
