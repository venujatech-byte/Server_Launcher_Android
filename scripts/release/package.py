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

from release import VERSION, digest
from surface import ANDROID, check_surface

BUNDLETOOL_SHA256 = "a099cfa1543f55593bc2ed16a70a7c67fe54b1747bb7301f37fdfd6d91028e29"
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
        # Only the base manifest is reviewed. Never sign an extra feature module on that basis.
        require(not any(n.endswith("/manifest/AndroidManifest.xml") and n != "base/manifest/AndroidManifest.xml"
                        for n in names), "Unreviewed module manifest")
        for item in members:
            name = item.filename
            require(not name.startswith("/") and ".." not in name.split("/") and "\\" not in name
                    and not stat.S_ISLNK(item.external_attr >> 16), "Unsafe archive member")
            # Names only. Never print, extract or inspect the suspected private material.
            leaf = name.rsplit("/", 1)[-1].casefold()
            require(not leaf.endswith((".jks", ".keystore", ".p12", ".pfx"))
                    and leaf not in {".env", "local.properties", "keystore.properties",
                                     "id_dsa", "id_ecdsa", "id_ed25519", "id_rsa"},
                    "Possible private key or local configuration in app bundle")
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
    check_surface(root)


def verify_apk(sdk, path, fingerprint):
    # Verify, never rewrite a signed APK. Include Android's 16 KiB native alignment.
    subprocess.run([sdk / "zipalign", "-c", "-P", "16", "4", path], check=True)
    output = subprocess.check_output([sdk / "apksigner", "verify", "--print-certs", path], text=True)
    signers = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$", output, re.M)
    require([s.lower() for s in signers] == [fingerprint], "Unexpected APK signing certificate")


def arm64_unsigned(universal, output):
    """Preserve the standalone application and remove x86_64 libraries and old signatures."""
    with ZipFile(universal) as source, ZipFile(output, "w") as dest:
        for item in source.infolist():
            name = item.filename
            if name.startswith("lib/x86_64/") or re.fullmatch(
                    r"(?i)META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|EC|DSA))", name):
                continue
            with source.open(item) as src, dest.open(item, "w") as out:
                shutil.copyfileobj(src, out)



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
    if (not key or not re.fullmatch("[0-9a-f]{64}", fingerprint) or alias.startswith("-")
            or alias.lower() == "androiddebugkey"
            or not all(v and "\n" not in v and "\r" not in v for v in (alias, store_pass, key_pass))):
        if summary := os.getenv("GITHUB_STEP_SUMMARY"):
            with open(summary, "a", encoding="utf-8") as output:
                print("### Release signing is not configured\n\n"
                      "This run did not publish a release. **Artifacts → `unsigned-*.aab`** is an "
                      "unverified build for inspection only (2-day retention), not an installable APK.\n\n"
                      "Check the `android-release` environment in `docs/releases.md`, then re-run all jobs.",
                      file=output)
        raise SystemExit("Configure the android-release environment as documented in docs/releases.md")
    require(digest(tool) == BUNDLETOOL_SHA256, "Wrong bundletool checksum")
    check_archive(bundle)
    bt = ["java", "-jar", tool]
    subprocess.run([*bt, "validate", f"--bundle={bundle}"], check=True, stdout=subprocess.DEVNULL)
    check_manifest(subprocess.check_output([*bt, "dump", "manifest", f"--bundle={bundle}"]), version)

    output.mkdir()
    aab, splits, apk = [output / f"server-launcher-{version}.{ext}" for ext in ("aab", "apks", "apk")]
    arm64 = output / f"server-launcher-{version}-arm64-v8a.apk"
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
        unsigned, aligned = temp / "arm64-unsigned.apk", temp / "arm64-aligned.apk"
        arm64_unsigned(apk, unsigned)
        subprocess.run([sdk / "zipalign", "-P", "16", "4", unsigned, aligned], check=True)
        subprocess.run([sdk / "apksigner", "sign", "--ks", ks, "--ks-key-alias", alias,
                        "--ks-pass", f"file:{store_file}", "--key-pass", f"file:{key_file}",
                        "--out", arm64, aligned], check=True)
        verify_apk(sdk, arm64, fingerprint)
        with ZipFile(arm64) as app:
            names = set(app.namelist())
            require({lib for lib in LIBS if lib.startswith("lib/arm64-v8a/")} <= names
                    and not any(n.startswith("lib/") and n.endswith(".so")
                                and not n.startswith("lib/arm64-v8a/") for n in names),
                    "Wrong native ABI in standalone ARM64 APK")
        with ZipFile(splits) as archive:
            files = [f for f in archive.namelist() if f.endswith(".apk")]
            require("toc.pb" in archive.namelist() and len(files) > 1, "No device splits produced")
            split = temp / "split.apk"
            for name in files:
                with archive.open(name) as src, split.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
                verify_apk(sdk, split, fingerprint)
    (output / "SHA256SUMS").write_text("".join(
        f"{digest(f)}  {f.name}\n" for f in (aab, splits, apk, arm64)))
    print(f"Verified signed {version}: AAB, {len(files)} APKs in the split set, universal APK and standalone ARM64 APK")


if __name__ == "__main__":
    main()
