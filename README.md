# Server Launcher for Android

Manage local projects, a Termux environment or a Linux server from one Android app. The interface is Kotlin/Jetpack Compose. An isolated Rust core owns the encrypted store, SSH/SFTP, command planning and data parsing. This app does not require Android root.

- **Check feature coverage:** [What works where](android/docs/CAPABILITIES.md)
- **Plan and run projects:** [Servers, commands and Linux services](android/docs/PROJECTS.md)
- **Install or build:** [Android guide](android/README.md)
- **Set up GitHub releases:** [Signing, versioning and branch pushes](docs/releases.md)
- **Work on this phone:** [Termux, PRoot, HTTP and Android files](android/docs/LOCAL_TOOLS.md)
- **Work on another machine:** [SSH, SFTP and remote desktop](android/docs/REMOTE_CONNECTIVITY.md)
- **Protect or move data:** [Vault, recovery and backups](docs/android-vault.md)

Choose the target before running anything. A disconnected SSH host never becomes a local terminal. PRoot does not give Android the privileges of a Linux host. Use an authorized Linux account for Docker Engine, systemd and host administration.

The [Android UI references](https://github.com/venujatech-byte/server_launcher_ui) are design examples, not a list of permissions. Shared screens adapt the [desktop implementation](https://github.com/venujatech-byte/Server_Launcher/tree/materaudit) to a phone. Private messages, call history and notifications are not harvested. Android system pickers and installed viewers handle actions outside the app's own scope.
