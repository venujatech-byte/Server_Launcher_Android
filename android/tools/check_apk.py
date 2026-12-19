"""Inspect an assembled APK or the universal APK from the offline release smoke."""
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET
from zipfile import ZipFile

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts/release"))
from package import LIBS, require
from release import digest
from surface import ANDROID, check_surface

MACHINES = {"arm64-v8a": "AArch64", "x86_64": "Advanced Micro Devices X86-64"}
EXPORTS = {
    "libserver_launcher_core.so": {
        "Java_dev_serverlauncher_data_Storage_openNative",
        "Java_dev_serverlauncher_data_VaultProtection_bind",
        "ffi_server_launcher_core_uniffi_contract_version",
    },
    "libjnidispatch.so": {"JNI_OnLoad", "Java_com_sun_jna_Native_initIDs",
                          "Java_com_sun_jna_Native_invokeVoid"},
}


def check_elf(path, member):
    _, abi, lib = member.split("/")
    info = subprocess.check_output(["readelf", "-WhlS", "--dyn-syms", path], text=True,
                                   env={**os.environ, "LC_ALL": "C"})
    require(abi in MACHINES and re.search(r"Class:\s+ELF64$", info, re.M)
            and re.search(r"Machine:\s+" + MACHINES[abi] + "$", info, re.M),
            f"Wrong native architecture: {member}")
    loads = [row.split() for row in info.splitlines() if row.strip().startswith("LOAD ")]
    require(loads and all(int(row[-1], 16) >= 16384 and
                          (int(row[1], 16) - int(row[2], 16)) % 16384 == 0 for row in loads),
            f"Not 16 KiB page aligned: {member}")
    require(".symtab" not in info and ".debug_info" not in info, f"Unstripped library: {member}")
    symbols = set(re.findall(r"FUNC\s+GLOBAL\s+DEFAULT\s+\d+\s+(\w+)", info))
    missing = EXPORTS.get(lib, set()) - symbols
    require(not missing, f"Missing native entry points in {member}: {sorted(missing)}")


def check_dex(archive):
    required = {b"dev/serverlauncher/data/Storage;", b"openNative", b"gate",
                b"dev/serverlauncher/data/VaultProtection;", b"bind", b"com/sun/jna/Native;",
                b'~~R8{', b'"compilation-mode":"release"'}
    for name in archive.namelist():
        if name.endswith(".dex"):
            dex = archive.read(name)
            for marker in (b"atlas.example.net", b"LauncherSpike", b"LauncherCapture", b"Paired through Atlas"):
                require(marker not in dex, f"Debug fixture present in {name}")
            required = {marker for marker in required if marker not in dex}
    require(not required, f"Missing R8 release or JNI bytecode markers: {required}")
    require(archive.read("assets/dexopt/baseline.prof").startswith(b"pro\x00"), "Invalid baseline profile")


def check_code(apk, variant, build=None, required_libs=LIBS):
    with ZipFile(apk) as archive, TemporaryDirectory() as temp:
        require(archive.testzip() is None, "Corrupt APK")
        libs = {n for n in archive.namelist() if n.startswith("lib/") and n.endswith(".so")}
        require(libs >= required_libs, "Missing Rust or JNA ABI")
        for member in sorted(libs):
            if build is None:
                path = Path(temp) / "library.so"
                with archive.open(member) as src, path.open("wb") as dest:
                    shutil.copyfileobj(src, dest)
            else:
                path, = (build / "intermediates/stripped_native_libs" / variant).glob("*/out/" + member)
                with archive.open(member) as packed:
                    require(hashlib.file_digest(packed, "sha256").hexdigest() == digest(path),
                            f"Gradle APK differs from build input: {member}")
            check_elf(path, member)
        if variant == "release":
            check_dex(archive)


def main(variant):
    require(variant in ("debug", "release"), "Expected debug or release")
    build = Path(__file__).resolve().parents[1] / "app/build"
    apk, = (build / "outputs/apk" / variant).glob("*.apk")
    root = ET.fromstring(subprocess.check_output(["apkanalyzer", "manifest", "print", apk]))
    check_surface(root)
    app = root.find("application")
    require(app.get(ANDROID + "allowBackup") == app.get(ANDROID + "usesCleartextTraffic") == "false",
            "Unsafe application flags")
    if variant == "release":
        require(app.get(ANDROID + "debuggable", "false") == "false", "Debuggable release")
    check_code(apk, variant, build)
    print(apk.name, apk.stat().st_size, "bytes, package checks passed")


if __name__ == "__main__":
    main(sys.argv[1])
