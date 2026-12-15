"""Check an assembled APK and its Gradle inputs without contacting a device."""
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "scripts/release"))
from surface import check_surface

variant = sys.argv[1]
assert variant in ("debug", "release")
build = Path(__file__).resolve().parents[1] / "app/build"
apk, = (build / "outputs/apk" / variant).glob("*.apk")
root = ET.fromstring(subprocess.check_output(["apkanalyzer", "manifest", "print", apk]))
android = "{http://schemas.android.com/apk/res/android}"
app = root.find("application")
assert app.get(android + "allowBackup") == app.get(android + "usesCleartextTraffic") == "false"
check_surface(root)
with ZipFile(apk) as archive:
    assert archive.testzip() is None
    for abi in ("arm64-v8a", "x86_64"):
        for lib in ("server_launcher_core", "jnidispatch"):
            member = f"lib/{abi}/lib{lib}.so"
            path, = (build / "intermediates/stripped_native_libs" / variant).glob("*/out/" + member)
            assert path.read_bytes() == archive.read(member)
            if lib == "server_launcher_core":
                sections = subprocess.check_output(["readelf", "-SW", path])
                assert b".symtab" not in sections and b".debug_info" not in sections
                symbols = subprocess.check_output(["readelf", "--dyn-syms", "--wide", path])
                assert b"Java_dev_serverlauncher_data_Storage_openNative" in symbols
                assert b"Java_dev_serverlauncher_data_VaultProtection_bind" in symbols
    if variant == "release":
        assert app.get(android + "debuggable") != "true"
        assert archive.read("assets/dexopt/baseline.prof").startswith(b"pro\x00")
        dex = b"".join(archive.read(n) for n in archive.namelist() if n.endswith(".dex"))
        for marker in (b"atlas.example.net", b"LauncherSpike", b"LauncherCapture", b"Paired through Atlas"):
            assert marker not in dex
        assert b"dev/serverlauncher/data/Storage;" in dex and b"openNative" in dex and b"gate" in dex
        assert b"dev/serverlauncher/data/VaultProtection;" in dex and b"bind" in dex
print(apk.name, apk.stat().st_size, "bytes, package checks passed")
