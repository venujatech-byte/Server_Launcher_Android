"""Offline end-to-end packaging check; never publishes or uses a release key."""
import base64
import hashlib
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from package import require
from release import VERSION, digest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "android/tools"))
from check_apk import LIBS, check_code


def inspect_apk(apk, version, universal=False, arm64_only=False):
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/aapt2"
    info = subprocess.check_output([aapt, "dump", "badging", apk], text=True)
    line = info.splitlines()[0]
    prefix = f"package: name='dev.serverlauncher' versionCode='{version[4:]}' versionName="
    # Configuration splits inherit versionName from the base APK.
    expected = "'' split='config." if not universal and " split='config." in line else f"'{version}'"
    require(line.startswith(prefix + expected) and "application-debuggable" not in info,
            f"Unexpected release manifest in {apk.name}")
    if universal:
        require("launchable-activity: name='dev.serverlauncher.MainActivity'" in info, "Missing launcher")
        check_code(apk, "release", required_libs={n for n in LIBS if n.startswith("lib/arm64-v8a/")} if arm64_only else LIBS)
    with ZipFile(apk) as archive:
        hashes = {}
        for name in archive.namelist():
            if name.startswith("lib/") and name.endswith(".so"):
                with archive.open(name) as src:
                    hashes[name] = hashlib.file_digest(src, "sha256").digest()
        return hashes


def verify(output, version):
    base = output / f"server-launcher-{version}"
    aab, splits, apk = [Path(f"{base}.{ext}") for ext in ("aab", "apks", "apk")]
    arm64 = Path(f"{base}-arm64-v8a.apk")
    sums = "".join(f"{digest(f)}  {f.name}\n" for f in (aab, splits, apk, arm64))
    require((output / "SHA256SUMS").read_text() == sums, "Checksum mismatch")
    expected = inspect_apk(apk, version, universal=True)
    require(inspect_apk(arm64, version, universal=True, arm64_only=True) ==
            {n: h for n, h in expected.items() if n.startswith("lib/arm64-v8a/")},
            "Standalone ARM64 libraries differ from universal APK")
    with ZipFile(aab) as archive:
        with archive.open("BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map") as mapping:
            require(mapping.readline().strip() == b"# compiler: R8", "Not an R8 build")
        for name, value in expected.items():
            with archive.open("base/" + name) as src:
                require(hashlib.file_digest(src, "sha256").digest() == value, f"Unexpected AAB library: {name}")
    found = set()
    with ZipFile(splits) as archive:
        split = output / "split.apk"
        for name in archive.namelist():
            if name.endswith(".apk"):
                with archive.open(name) as src, split.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
                for lib, value in inspect_apk(split, version).items():
                    require(expected.get(lib) == value, f"Unexpected library in {name}: {lib}")
                    found.add(lib)
    require(found == expected.keys(), "Split set does not match universal libraries")
    print(f"{version}: checksums, manifests, R8, profile and {len(found)} native libraries verified")


def smoke(tmp, bundle, tool, version):
    require(not tmp.resolve().is_relative_to(ROOT), "Point TMPDIR outside the repository")
    require(VERSION.fullmatch(version), "Expected a release version such as 0.0.1")
    env = {k: os.environ[k] for k in ("ANDROID_HOME", "PATH", "JAVA_HOME") if k in os.environ}
    env.update(HOME=str(tmp), JAVA_TOOL_OPTIONS="-Xmx256m -XX:ActiveProcessorCount=2")
    password = secrets.token_urlsafe(25)
    (tmp / "pass").write_text(password)
    store = tmp / "offline.p12"
    flags = ["-keystore", store, "-storepass:file", tmp / "pass", "-alias", "offline"]
    subprocess.run(["keytool", "-genkeypair", *flags, "-keyalg", "RSA", "-keysize", "2048",
                    "-validity", "3650", "-dname", "CN=Offline fixture"], check=True, env=env)
    cert = subprocess.check_output(["keytool", "-exportcert", *flags], env=env)
    key = base64.b64encode(store.read_bytes()).decode()
    env.update(RELEASE_VERSION=version, ANDROID_KEYSTORE_BASE64=key, ANDROID_KEY_ALIAS="offline",
               ANDROID_STORE_PASSWORD=password, ANDROID_KEY_PASSWORD=password)
    script = Path(__file__).with_name("package.py")
    for folder, fingerprint in (("wrong", "0" * 64), ("good", hashlib.sha256(cert).hexdigest())):
        output = tmp / folder
        process = subprocess.run([sys.executable, "-B", script, bundle, tool, output], text=True,
                                 env={**env, "ANDROID_CERT_SHA256": fingerprint},
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        require(password not in process.stdout and key not in process.stdout, "Fixture credential leak")
        if folder == "wrong":
            require(process.returncode and "fingerprint mismatch" in process.stdout,
                    "Expected wrong certificate refusal. Check input, version, tools and SDK.")
        else:
            require(process.returncode == 0, process.stdout[-800:])
            print(process.stdout.strip().splitlines()[-1])
            verify(output, version)


if __name__ == "__main__":
    if len(sys.argv) not in (3, 4):
        raise SystemExit("Usage: smoke.py UNSIGNED.aab BUNDLETOOL.jar [0.0.N]")
    os.umask(0o077)
    with TemporaryDirectory() as temp:
        smoke(Path(temp), *sys.argv[1:3], sys.argv[3] if len(sys.argv) == 4 else "0.0.1")
