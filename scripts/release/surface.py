"""Shared checks for the merged manifest from either APK or AAB."""
ANDROID = "{http://schemas.android.com/apk/res/android}"
NAME = ANDROID + "name"
REQUIRED = {"android.permission.INTERNET", "com.termux.permission.RUN_COMMAND"}
# AndroidX contributes biometric support and the app's private receiver permission.
BIOMETRIC = {"android.permission.USE_BIOMETRIC", "android.permission.USE_FINGERPRINT"}


def check_private_components(root, app):
    if not any(node.get(NAME) == "com.termux" for node in root.findall("queries/package")):
        raise SystemExit("Missing Termux package visibility")

    def matching(kind, suffix):
        return [node for node in app.findall(kind)
                if node.get(NAME) in (suffix, "dev.serverlauncher" + suffix)]

    def private(node):
        return node.get(ANDROID + "exported") == "false" and node.get(ANDROID + "enabled", "true") == "true"

    receivers = matching("receiver", ".data.CommandResult")
    if len(receivers) != 1 or not private(receivers[0]):
        raise SystemExit("Missing enabled private Termux result receiver")

    services = matching("service", ".data.IsolatedShellService")
    if len(services) != 1:
        raise SystemExit("Expected exactly one Basic shell service")
    service = services[0]
    if (not private(service) or service.get(ANDROID + "isolatedProcess") != "true"
            or service.get(ANDROID + "process") != ":basic_shell"
            or service.get(ANDROID + "permission") is not None
            or service.get(ANDROID + "allowSharedIsolatedProcess", "false") != "false"
            or service.get(ANDROID + "externalService", "false") != "false"):
        raise SystemExit("Basic shell must run in a dedicated private isolated process")


def check_surface(root):
    allowed = REQUIRED | BIOMETRIC | {root.get("package", "") + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
    permissions = {node.get(NAME) for node in root if node.tag.startswith("uses-permission")}
    permanent = {node.get(NAME) for node in root.findall("uses-permission")
                 if node.get(ANDROID + "maxSdkVersion") is None}
    if not REQUIRED <= permanent or not permissions <= allowed:
        raise SystemExit("Missing network/Termux permission or unexpected permission in the merged manifest")
    app = root.find("application")
    if app is None or app.get(ANDROID + "enabled", "true") != "true":
        raise SystemExit("Missing or disabled application")
    check_private_components(root, app)
    exported = []
    for node in app:
        if node.tag not in ("activity", "activity-alias", "provider", "service", "receiver"):
            continue
        flag = node.get(ANDROID + "exported")
        if flag == "false" or (flag is None and node.find("intent-filter") is None):
            continue
        if flag != "true":
            raise SystemExit("Unclear component export policy")
        # Only this exact SDK receiver is exempt, and only if system-protected.
        if (node.tag == "receiver" and node.get(NAME) == "androidx.profileinstaller.ProfileInstallReceiver"
                and node.get(ANDROID + "permission") == "android.permission.DUMP"):
            continue
        exported.append(node)
    if len(exported) != 1:
        raise SystemExit("Only the launcher may be publicly exported")
    launcher = exported[0]
    if (launcher.tag != "activity" or launcher.get(NAME) not in (".MainActivity", "dev.serverlauncher.MainActivity")
            or launcher.get(ANDROID + "enabled", "true") != "true"
            or not any(any(a.get(NAME) == "android.intent.action.MAIN" for a in f.findall("action"))
                       and any(c.get(NAME) == "android.intent.category.LAUNCHER" for c in f.findall("category"))
                       for f in launcher.findall("intent-filter"))):
        raise SystemExit("Missing enabled MAIN/LAUNCHER activity")
