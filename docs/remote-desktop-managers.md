# Android remote-desktop service managers

Open **xrdp Service Manager** or **TigerVNC Service Manager** from Desktop, the matching host editor tab, or Services in a remote workspace. These screens require a saved, verified SSH host. They never change the SSH host key or desktop certificate, fall back to a public socket, or sign in automatically.

| Check | What it can establish | What it cannot establish |
| --- | --- | --- |
| Status → Refresh | Visible executables and XFCE components; for xrdp, the reported systemd service and session-manager state; sockets observed for the selected port | Package or socket ownership, successful tunnel, or a functioning desktop login |
| Test connection (xrdp) | The requested security mode and the independently supplied TLS certificate fingerprint both match through the SSH tunnel | RDP credentials were accepted or a desktop opened |
| Test connection (VNC) | The selected loopback port speaks RFB 3.8 and advertises VNC authentication | A password worked, TigerVNC owns the socket, or a desktop opened |
| Test VNC password | A VNC Authentication response was accepted once through the selected verified SSH tunnel | A desktop was joined, the password was stored, or TigerVNC owns the listener |
| Open viewer | The existing separately reviewed connection and login flow | An automatic start or repair of the remote service |

On TigerVNC Status and Setup, **Installed (dpkg)** means the remote package database reported `tigervnc-standalone-server` installed with no package error flag. **Not confirmed by dpkg** also covers other package managers and missing or unreadable records; it does not mean the server is absent. This observation never enables removal.

**TigerVNC Setup → Check running system units** checks loaded systemd units named `tigervncserver@*.service` or `vncserver@*.service` across displays, not just the selected port. It does not check boot enablement, user-level units, custom service names or manual sessions, and it never approves package removal.

An unavailable socket inventory is **Unknown**, not proof that the port is unused. A loopback observation is not evidence of the managing process. The Android xrdp viewer uses remote IPv4 loopback port 3389. TigerVNC can use a selected port in 5900–5999; automated Start uses displays :1–:99 and maps a display to 5900 + its number.

## Reviewed xrdp actions

Start, Restart, and Stop are available for suitable existing packaged xrdp installations on Debian 12 or 13. Status must first show the corresponding observed state. At run time, the app rechecks the installed package and systemd package fragments, rejects custom overrides or stale systemd definitions, and does not interpret or change environment files.

Start and Restart require the single xrdp global port setting `tcp://127.0.0.1:3389` and an applicable socket state. After execution the app checks what systemd reports and what listener is visible. Stop is available for an active supported unit without requiring that its current socket be local. Restart or Stop can disconnect users. Start/Restart do not change enablement at boot, installation, configuration, or firewall settings.

This route requires existing permission to run the specific systemd operation with noninteractive sudo. The vault's optional sudo password is not yet consumed by these actions. Server Launcher does not edit sudoers, use the SSH password as a sudo password, or automatically rerun an uncertain operation. Refresh Status if output says the result could not be verified.

## Test a VNC password without opening a viewer

On TigerVNC **Status**, choose **Test VNC password**. Check the shown SSH account, saved SSH fingerprint and remote loopback port, then enter the VNC password and choose **Test password once**. The password is masked, not stored, and checked only for this explicit attempt. Losing focus or leaving clears the review. **Test connection** still checks the tunnel and protocol without a password. The password check does not request framebuffer access, clipboard or input control.

## Reviewed TigerVNC Start

Use Start VNC on a supported Debian 12 or 13 host with the packaged wrapper and an already configured private password file owned by the same non-root SSH account. Choose a display, supported dimensions and color depth, and review the exact action before running it. The app does not read the password file contents or create or replace the file.

The action checks the display and TCP port, performs the wrapper's dry run, then rechecks prerequisites. Debian's mandatory configuration can override command-line network and authentication settings, so an active or unreadable mandatory policy stops the app from running the action; it is never bypassed. A start is reported as confirmed only when the action observes the expected user-owned TigerVNC process on the requested IPv4 loopback port. An IPv6-only listener does not confirm the route used by this app. This observation does not confirm a desktop login.

The History tab shows the last TigerVNC Start observation for the current manager visit, not a permanent server audit log or undo record. **Export report** saves a small fixed report with the requested port and observed outcome after you select a local document destination. It omits accounts, addresses, credentials, commands and raw output.

## Manual work and other hosts

Package installation, removal, profile data cleanup, TigerVNC restart/stop, and rollback are not automatic in these managers. Use the **Manual steps** tab on unsupported distributions or custom services. Follow your distribution's documentation for the installed versions, keep the service bound to localhost, and do not open its firewall port just to make the viewer connect.

For xrdp, check both the effective service definition and the global listener settings before starting anything; launcher options may override the configuration file. For TigerVNC, check the system's mandatory policy, display ownership, and password setup as the desktop account before starting or stopping a display. These read-only commands can help inspect the chosen TCP port without opening a connection:

```sh
ss -ltn 'sport = :3389'
ss -ltn 'sport = :5901'
```

Treat an address such as `0.0.0.0`, `[::]` or a non-loopback interface as outside the private scope. After configuring the host separately, retest connection and desktop login independently.

Primary host references: [Debian xrdp.ini](https://manpages.debian.org/trixie/xrdp/xrdp.ini.5.en.html), [Debian xrdp daemon options](https://manpages.debian.org/bookworm-backports/xrdp/xrdp.8.en.html), and [Debian TigerVNC wrapper options and mandatory policy](https://manpages.debian.org/trixie/tigervnc-standalone-server/tigervncserver.1.en.html).
