"""Shared checks for the merged manifest from either APK or AAB."""
ANDROID = "{http://schemas.android.com/apk/res/android}"
NAME = ANDROID + "name"
REQUIRED = {"android.permission.INTERNET", "com.termux.permission.RUN_COMMAND"}
BROAD_STORAGE = {"android.permission." + item for item in (
    "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE", "MANAGE_EXTERNAL_STORAGE"
)}


def check_surface(root):
    permissions = {node.get(NAME) for node in root if node.tag.startswith("uses-permission")}
    if not REQUIRED <= permissions or permissions & BROAD_STORAGE:
        raise SystemExit("Missing network/Termux permission or unexpected broad storage access")
    app = root.find("application")
    if app is None or app.get(ANDROID + "enabled", "true") != "true":
        raise SystemExit("Missing or disabled application")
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
