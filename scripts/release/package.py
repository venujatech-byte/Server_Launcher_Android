"""Convert an unsigned Android App Bundle into a checked, signed release set."""
import base64
from hashlib import sha256
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from release import VERSION

BUNDLETOOL_SHA256 = "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29"
ANDROID = "{http://schemas.android.com/apk/res/android}"
LIBS = {f"lib/{abi}/lib{library}.so" for abi in ("arm64-v8a", "x86_64")
        for library in ("server_launcher_core", "jnidispatch")}


def require(ok, error):
    if not ok:
        raise SystemExit(error)


def check_archive(bundle):
    require(bundle.is_file() and not bundle.is_symlink() and bundle.stat().st_size < 256 << 20,
            "Invalid app bundle")
    with ZipFile(bundle) as archive:
        members = archive.infolist()
        names = set(archive.namelist())
        require(len(names) == len(members) and len(names) < 50_000
                and sum(item.file_size for item in members) < 768 << 20, "Unsafe archive limits")
        for item in members:
            name = item.filename
            require(not name.startswith("/") and ".." not in name.split("/") and "\\" not in name
                    and not stat.S_ISLNK(item.external_attr >> 16), "Unsafe archive member")
            require(not re.match(r"(?i)^META-INF/.*\.(SF|RSA|EC|DSA)$", name),
                    "Refusing an already signed bundle")
        expected = {"base/" + lib for lib in LIBS} | {
            "base/dex/classes.dex", "base/manifest/AndroidManifest.xml", "BundleConfig.pb"}
        require(names >= expected and all(archive.getinfo(n).file_size for n in expected),
                "Missing application bytecode or native ABI")
        require(archive.testzip() is None, "Corrupt bundle")


def check_manifest(xml, version):
    root = ET.fromstring(xml)
    app = root.find("application")
    require(root.get("package") == "dev.serverlauncher"
            and root.get(ANDROID + "versionName") == version
            and root.get(ANDROID + "versionCode") == version[4:],
            "Application identity or version does not match the release")
    require(app is not None and app.get(ANDROID + "debuggable", "false") == "false"
            and app.get(ANDROID + "testOnly", "false") == "false"
            and app.get(ANDROID + "allowBackup") == "false"
            and app.get(ANDROID + "usesCleartextTraffic") == "false", "Unsafe release manifest")
    require(any(a.get(ANDROID + "name") in (".MainActivity", "dev.serverlauncher.MainActivity")
                and a.get(ANDROID + "exported") == "true" for a in app.findall("activity")),
            "Missing launcher activity")


def verify_apk(sdk, path, fingerprint):
    output = subprocess.check_output([sdk / "apksigner", "verify", "--print-certs", path], text=True)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", output, re.M)
    require([s.lower() for s in signers] == [fingerprint], "Unexpected APK signing certificate")


def main():
    if len(sys.argv) != 4:
        raise SystemExit("Usage: package.py UNSIGNED.aab BUNDLETOOL.jar OUTPUT_DIRECTORY")
    os.umask(0o077)
    bundle, tool, output = map(Path, sys.argv[1:])
    sdk = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
    version = os.environ["RELEASE_VERSION"]
    require(VERSION.fullmatch(version), "Invalid release version")
    # Never pass the secrets in argv or inherit them in child processes.
    key, store_pass, key_pass, alias = (os.environ.pop("ANDROID_" + name, "") for name in
                                        ("KEYSTORE_BASE64", "STORE_PASSWORD", "KEY_PASSWORD", "KEY_ALIAS"))
    fingerprint = os.environ.get("ANDROID_CERT_SHA256", "").lower().replace(":", "")
    require(key and re.fullmatch("[0-9a-f]{64}", fingerprint) and not alias.startswith("-")
            and alias.lower() != "androiddebugkey"
            and all(v and "\n" not in v and "\r" not in v for v in (alias, store_pass, key_pass)),
            "Configure the android-release environment as documented in docs/releases.md")
    require(sha256(tool.read_bytes()).hexdigest() == BUNDLETOOL_SHA256, "Wrong bundletool checksum")
    check_archive(bundle)
    bt = ["java", "-jar", tool]
    subprocess.run([*bt, "validate", f"--bundle={bundle}"], check=True, stdout=subprocess.DEVNULL)
    check_manifest(subprocess.check_output([*bt, "dump", "manifest", f"--bundle={bundle}"]), version)

    output.mkdir()
    aab, splits, apk = [output / f"server-launcher-{version}.{ext}" for ext in ("aab", "apks", "apk")]
    with TemporaryDirectory() as temp:
        temp = Path(temp)
        ks, store_file, key_file = temp / "key", temp / "store.pass", temp / "key.pass"
        ks.write_bytes(base64.b64decode("".join(key.split()), validate=True))
        store_file.write_text(store_pass, encoding="utf-8")
        key_file.write_text(key_pass, encoding="utf-8")
        keystore = ["-keystore", ks, "-storepass:file", store_file]
        cert = subprocess.check_output(["keytool", "-exportcert", *keystore, "-alias", alias])
        require(sha256(cert).hexdigest() == fingerprint, "Release certificate fingerprint mismatch")
        subprocess.run(["jarsigner", *keystore, "-keypass:file", key_file, "-signedjar", aab,
                        bundle, alias], check=True)
        subprocess.run(["jarsigner", "-verify", "-strict", *keystore, aab, alias], check=True)
        universal = temp / "universal.apks"
        for mode, destination in (("default", splits), ("universal", universal)):
            subprocess.run([*bt, "build-apks", f"--bundle={aab}", f"--mode={mode}",
                            f"--output={destination}", f"--aapt2={sdk / 'aapt2'}", f"--ks={ks}",
                            f"--ks-key-alias={alias}", f"--ks-pass=file:{store_file}",
                            f"--key-pass=file:{key_file}"], check=True)
        with ZipFile(universal) as archive, archive.open("universal.apk") as src, apk.open("wb") as dest:
            shutil.copyfileobj(src, dest)
        verify_apk(sdk, apk, fingerprint)
        with ZipFile(apk) as app:
            require(set(app.namelist()) >= LIBS, "Universal APK is missing native code")
        with ZipFile(splits) as archive:
            files = [f for f in archive.namelist() if f.endswith(".apk")]
            require("toc.pb" in archive.namelist() and len(files) > 1, "No device splits produced")
            split = temp / "split.apk"
            for name in files:
                with archive.open(name) as src, split.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
                verify_apk(sdk, split, fingerprint)
    (output / "SHA256SUMS").write_text("".join(
        f"{sha256(f.read_bytes()).hexdigest()}  {f.name}\n" for f in (aab, splits, apk)))
    print(f"Verified signed {version}: AAB, {len(files)} APKs in the split set, and universal APK")


if __name__ == "__main__":
    main()
