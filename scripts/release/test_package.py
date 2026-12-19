import os
from pathlib import Path
import stat
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZipInfo

import package

SHELL = ('<service android:name=".data.IsolatedShellService" android:exported="false" '
         'android:isolatedProcess="true" android:process=":basic_shell"/>')

MANIFEST = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="dev.serverlauncher" android:versionCode="1" android:versionName="0.0.1">
    <uses-permission android:name="android.permission.INTERNET"/>
    <uses-permission android:name="com.termux.permission.RUN_COMMAND"/>
    <queries><package android:name="com.termux"/></queries>
    <application android:allowBackup="false" android:usesCleartextTraffic="false">
        <receiver android:name="dev.serverlauncher.data.CommandResult" android:exported="false"/>
        {SHELL}
        <activity android:name="dev.serverlauncher.MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
    </application>
</manifest>"""


class PackageTest(unittest.TestCase):
    def test_release_only(self):
        package.check_manifest(MANIFEST, "0.0.1")
        for bad in (MANIFEST.replace("0.0.1", "0.0.9"),
                    MANIFEST.replace('versionCode="1"', 'versionCode="2"'),
                    MANIFEST.replace("dev.serverlauncher", "dev.serverlauncher.debug"),
                    MANIFEST.replace("MainActivity", "OtherActivity"),
                    MANIFEST.replace("<application", '<application android:debuggable="true"'),
                    MANIFEST.replace("<application", '<application android:testOnly="true"'),
                    MANIFEST.replace('allowBackup="false"', 'allowBackup="true"')):
            with self.subTest(xml=bad), self.assertRaises(SystemExit):
                package.check_manifest(bad, "0.0.1")

    def test_merged_surface_rejects_unexpected_public_components_and_permissions(self):
        guarded = ('<receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" '
                   'android:exported="true" android:permission="android.permission.DUMP"/>')
        with_receiver = MANIFEST.replace('</application>', guarded + '</application>')
        package.check_manifest(with_receiver, "0.0.1")
        for bad in (with_receiver.replace('android.permission.DUMP', 'android.permission.INTERNET'),
                    with_receiver.replace('ProfileInstallReceiver', 'OtherReceiver'),
                    MANIFEST.replace('android.intent.action.MAIN', 'android.intent.action.VIEW'),
                    MANIFEST.replace('android.intent.category.LAUNCHER', 'android.intent.category.DEFAULT'),
                    MANIFEST.replace('android:exported="true"', 'android:enabled="false" android:exported="true"'),
                    MANIFEST.replace('com.termux.permission.RUN_COMMAND', 'other'),
                    MANIFEST.replace('<application ', '<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/><application '),
                    MANIFEST.replace('</application>', '<provider android:exported="true"/></application>')):
            with self.subTest(xml=bad), self.assertRaises(SystemExit):
                package.check_manifest(bad, "0.0.1")

    def test_permission_boundary_includes_merged_dependencies(self):
        def add(name, tag="uses-permission"):
            return MANIFEST.replace("<queries>", f'<{tag} android:name="{name}"/><queries>')

        for name in ("android.permission.USE_BIOMETRIC", "android.permission.USE_FINGERPRINT",
                     "dev.serverlauncher.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"):
            package.check_manifest(add(name), "0.0.1")
        for name in ("android.permission.RECORD_AUDIO", "android.permission.CAMERA",
                     "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_CONTACTS",
                     "android.permission.ACCESS_FINE_LOCATION", "some.other.app.REQUEST"):
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                with self.subTest(name=name, tag=tag), self.assertRaisesRegex(SystemExit, "permission"):
                    package.check_manifest(add(name, tag), "0.0.1")
        limited = MANIFEST.replace('android:name="com.termux.permission.RUN_COMMAND"',
                                   'android:maxSdkVersion="29" android:name="com.termux.permission.RUN_COMMAND"')
        with self.assertRaisesRegex(SystemExit, "permission"):
            package.check_manifest(limited, "0.0.1")

    def test_termux_visibility_and_private_callback_survive_packaging(self):
        short = MANIFEST.replace("dev.serverlauncher.data.CommandResult", ".data.CommandResult")
        package.check_manifest(short, "0.0.1")
        for bad in (short.replace('name="com.termux"', 'name="com.other"'),
                    short.replace("CommandResult", "OtherResult"),
                    short.replace('exported="false"', 'exported="true"', 1),
                    short.replace('android:exported="false"', '', 1),
                    short.replace('<receiver ', '<receiver android:enabled="false" ')):
            with self.subTest(xml=bad), self.assertRaises(SystemExit):
                package.check_manifest(bad, "0.0.1")

    def test_basic_shell_must_survive_packaging(self):
        for bad in ("", SHELL.replace("IsolatedShellService", "OtherService")):
            with self.subTest(service=bad), self.assertRaisesRegex(SystemExit, "exactly one"):
                package.check_manifest(MANIFEST.replace(SHELL, bad), "0.0.1")

    def test_basic_shell_must_be_private_and_isolated(self):
        for name in (".data.IsolatedShellService", "dev.serverlauncher.data.IsolatedShellService"):
            service = SHELL.replace(".data.IsolatedShellService", name)
            package.check_manifest(MANIFEST.replace(SHELL, service), "0.0.1")
            for bad in (service * 2, service.replace('exported="false"', 'exported="true"'),
                        service.replace('android:exported="false"', ''), service.replace(':basic_shell', ':main'),
                        service.replace('<service ', '<service android:enabled="false" '),
                        service.replace('isolatedProcess="true"', 'isolatedProcess="false"'),
                        service.replace('android:isolatedProcess="true"', ''),
                        service.replace('<service ', '<service android:permission="android.permission.INTERNET" '),
                        service.replace('<service ', '<service android:allowSharedIsolatedProcess="true" '),
                        service.replace('<service ', '<service android:externalService="true" ')):
                with self.subTest(service=bad), self.assertRaises(SystemExit):
                    package.check_manifest(MANIFEST.replace(SHELL, bad), "0.0.1")
        for name in ("QUERY_ALL_PACKAGES", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_DATA_SYNC"):
            permission = f'<uses-permission android:name="android.permission.{name}"/>'
            with self.subTest(permission=name), self.assertRaises(SystemExit):
                package.check_manifest(MANIFEST.replace('<queries>', permission + '<queries>'), "0.0.1")

    def test_abi_and_archive_guards(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "app.aab"
            link = ZipInfo("link")
            link.external_attr = (stat.S_IFLNK | 0o777) << 16
            for extra in (None, "../outside", "/absolute", "META-INF/SIGN.RSA", link,
                          "feature/manifest/AndroidManifest.xml", "base/assets/upload.JKS", "base/assets/key.keystore", "base/assets/file.p12",
                          "base/root/store.pfx", "base/assets/.env", "base/root/app/local.properties",
                          "base/assets/keystore.properties", "base/assets/private/id_ed25519"):
                with ZipFile(path, "w") as archive:
                    for f in ("BundleConfig.pb", "base/manifest/AndroidManifest.xml", "base/dex/classes.dex",
                              "base/assets/roots.pem", "base/assets/id_ed25519.pub", "base/assets/.env.example",
                              "base/root/META-INF/dependency.properties", "base/assets/files.p12.txt"):
                        archive.writestr(f, b"fixture")
                    if extra:
                        archive.writestr(extra, b"fixture")
                with self.assertRaises(SystemExit):
                    package.check_archive(path)
                with ZipFile(path, "a") as archive:
                    for lib in package.LIBS:
                        archive.writestr("base/" + lib, b"fixture")
                if extra:
                    with self.assertRaises(SystemExit):
                        package.check_archive(path)
                else:
                    package.check_archive(path)

    def test_arm64_standalone_preserves_app_and_removes_other_abi(self):
        with TemporaryDirectory() as temp:
            source, dest = Path(temp) / "universal.apk", Path(temp) / "arm64.apk"
            files = {"AndroidManifest.xml", "classes.dex", "resources.arsc",
                     "assets/dexopt/baseline.prof", "META-INF/services/example",
                     "META-INF/MANIFEST.MF", "META-INF/CERT.SF", "META-INF/CERT.RSA"} | package.LIBS
            with ZipFile(source, "w") as archive:
                for name in files:
                    archive.writestr(name, name.encode())
            package.arm64_unsigned(source, dest)
            with ZipFile(dest) as archive:
                expected = {n for n in files if not n.startswith("lib/x86_64/")
                            and n not in {"META-INF/MANIFEST.MF", "META-INF/CERT.SF", "META-INF/CERT.RSA"}}
                self.assertEqual(set(archive.namelist()), expected)
                for name in expected:
                    self.assertEqual(archive.read(name), name.encode())

    def test_apk_alignment_is_check_only_and_failure_stops_packaging(self):
        sdk, apk = Path("/sdk"), Path("unsigned-fixture.apk")
        with patch("subprocess.run", side_effect=OSError("misaligned")) as check, \
                patch("subprocess.check_output") as cert, self.assertRaises(OSError):
            package.verify_apk(sdk, apk, "unused")
        check.assert_called_once_with([sdk / "zipalign", "-c", "-P", "16", "4", apk], check=True)
        cert.assert_not_called()

    def test_unconfigured_signer_summary_is_static_and_cannot_leak_credentials(self):
        with TemporaryDirectory() as temp:
            summary = Path(temp) / "summary.md"
            summary.write_text("Build completed\n")
            env = {"GITHUB_STEP_SUMMARY": str(summary), "ANDROID_HOME": "/sdk", "RELEASE_VERSION": "0.0.1",
                   "SOURCE_BRANCH": "topic/<mutable>", "ANDROID_STORE_PASSWORD": "not-for-logs"}
            with patch.dict(os.environ, env, clear=True), patch("sys.argv", ["package.py", "a", "b", "c"]), \
                    patch("subprocess.run") as run, self.assertRaisesRegex(SystemExit, "android-release"):
                self.addCleanup(os.umask, os.umask(0o077))
                package.main()
            run.assert_not_called()
            text = summary.read_text()
            self.assertTrue(text.startswith("Build completed\n"))
            for phrase in ("did not publish", "unsigned-*.aab", "2-day", "docs/releases.md"):
                self.assertIn(phrase, text)
            self.assertNotIn(env["SOURCE_BRANCH"], text)
            self.assertNotIn(env["ANDROID_STORE_PASSWORD"], text)

    def test_missing_secrets_fail_before_any_tool(self):
        with patch.dict(os.environ, {"ANDROID_HOME": "/sdk", "RELEASE_VERSION": "0.0.1"}, clear=True), \
                patch("sys.argv", ["package.py", "app.aab", "tool.jar", "signed"]), \
                patch("subprocess.run") as run, self.assertRaisesRegex(SystemExit, "android-release"):
            old_mask = os.umask(0o077)
            self.addCleanup(os.umask, old_mask)
            package.main()
        run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
