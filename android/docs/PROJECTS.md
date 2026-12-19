# Projects, commands and Linux services

**Servers → Add server** saves a launch plan in the current workspace. It does not upload code, install dependencies or start a process. For setup, see [Local tools](LOCAL_TOOLS.md) or [Remote connectivity](REMOTE_CONNECTIVITY.md).

## Save or import a plan

Choose a name, a port from 1 to 65535 and an existing home-relative folder such as `apps/docs`. Separate names with `/`. Use letters, numbers, underscores, dots or dashes. Avoid leading dashes, empty segments, `.` and `..`.

Run only projects you trust. Use one of these launch forms:

- `npm start` or `npm run dev` (replace `dev` with the script name)
- `node src/server.js` (also accepts `.mjs` and `.cjs`)
- `python3 -m http.server 8080 --bind 127.0.0.1` (port must match)

An imported file fills a draft for review. Export writes only these four fields:

```json
{"name":"Docs","port":8080,"cwd":"apps/docs","command":"python3 -m http.server 8080 --bind 127.0.0.1"}
```

Use **Actions → Project settings** to group projects or add HTTPS links. Groups help you browse; they never launch multiple projects. Links open on the phone after confirmation. **Folder actions** are commands shared by projects with the same folder in this workspace. Keep secrets out of links, commands and scripts.

On an already connected SSH workspace, **Actions → Review command → Run once** opens the live output view for that saved command. It shows standard output and errors and then the confirmed exit result when available. This is not the **Console** tab’s managed-service journal or an interactive terminal. Leaving, switching projects or locking discards the view; it does not guarantee the command stopped on the server.

## Run and stop

- **Local:** review the Termux or PRoot target, then choose **Open Termux**. View and stop interactive sessions there; a launch request does not confirm a start.
- **SSH:** starting requires a running systemd user manager. A temporary service belongs to the saved project ID. Re-save older plans if prompted. Restart settings and stop timeouts apply on the next reviewed start. Stop the service before deleting its plan.
- **Status:** a listener is not proof of ownership or health. Stop and restart check the project service marker, not a port.

## Inspect Linux services

In **More → Services**, select **System** or **User**. **Loaded** shows runtime state. **Installed files** shows startup settings, including disabled services. A preset is a default. Open a named instance for status, unit paths, dependencies or journal. A template like `worker@.service` is not an instance. Creating a user service never enables or starts it automatically.

**Journal** reads up to 300 recent entries. **Follow output** is off by default. Drag the list to pause. Check the filtered text before saving it, as it may contain secrets. **Activity logs** retain event metadata only when enabled. **Console** separates standard output and errors for one-shot commands. Stopping the wait does not guarantee the command stopped.
