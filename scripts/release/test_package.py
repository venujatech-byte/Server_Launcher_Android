import os
from pathlib import Path
import stat
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile, ZipInfo

import package

MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="dev.serverlauncher" android:versionCode="1" android:versionName="0.0.1">
    <application android:allowBackup="false" android:usesCleartextTraffic="false">
        <activity android:name="dev.serverlauncher.MainActivity" android:exported="true"/>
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

    def test_abi_and_archive_guards(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "app.aab"
            link = ZipInfo("link")
            link.external_attr = (stat.S_IFLNK | 0o777) << 16
            for extra in (None, "../outside", "/absolute", "META-INF/SIGN.RSA", link):
                with ZipFile(path, "w") as archive:
                    for f in ("BundleConfig.pb", "base/manifest/AndroidManifest.xml", "base/dex/classes.dex"):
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
