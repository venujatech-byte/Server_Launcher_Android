#!/usr/bin/env python3
"""Run the exact process I/O reader against isolated synthetic proc files."""
from pathlib import Path
import re
import shlex
import subprocess
import tempfile

module = Path(__file__).resolve().parents[1] / "crates/android_core/src/panels/process_io.rs"
source = module.read_text()
reader = re.search(r'const SNAPSHOT: &str = r#"(.*?)"#;', source, re.S)[1]
command = re.search(r'r#"(CDPATH= cd /proc/\{pid\}.*?)"#', source, re.S)[1]
command = command.replace("{{", "{").replace("}}", "}")
marker = "81:1000:1001:1000:1001"


def proc_stat(start=81, name="worker) one"):
    return " ".join(["27", f"({name})", "S", *(["0"] * 18), str(start), "0"]) + "\n"


def run(root, expected="", tick=None):
    synthetic = reader.replace("/proc/uptime", str(root / "uptime"))
    cmd = (command.replace("/proc/{pid}", shlex.quote(str(root)))
           .replace("{pid}", "27").replace("{expected}", expected).replace("{SNAPSHOT}", synthetic))
    assert "/proc/" not in cmd
    if tick is not None:
        cmd = f"fixture_tick() {{ {tick}; }}\n" + cmd + " && fixture_tick && snapshot"
    return subprocess.run(["/bin/sh", "-c", cmd], env={"LANG": "C", "PATH": "/usr/bin:/bin"},
                          capture_output=True, text=True, timeout=4)


def write(root, filename, text):
    (root / filename).write_text(text)


with tempfile.TemporaryDirectory(prefix="sl-proc-io-") as tmp:
    root = Path(tmp)
    write(root, "stat", proc_stat())
    write(root, "status", "Pid:\t27\nUid:\t1000\t1001\t1000\t1001\n")
    ready = run(root)
    assert ready.returncode == 0 and ready.stdout == "27\t" + marker + "\tworker) one\n", ready
    missing = run(root, marker)
    assert missing.returncode != 0 and missing.stdout == "", missing
    write(root, "io", "rchar: 700\nread_bytes: 20\nwrite_bytes: 30\n")
    write(root, "uptime", "100.10 100.00\n")
    sample = run(root, marker,
        "printf 'read_bytes: 1270\\nwrite_bytes: 30\\n' > io; printf '101.35 100.00\\n' > uptime")
    assert sample.returncode == 0 and sample.stdout.splitlines() == [
        f"27\t{marker}\t100.10\t20\t30\tworker) one",
        f"27\t{marker}\t101.35\t1270\t30\tworker) one",
    ], sample
    reused = run(root, marker, f"printf '%s\\n' {shlex.quote(proc_stat(82).strip())} > stat")
    assert reused.returncode != 0 and len(reused.stdout.splitlines()) == 1, reused
    assert run(root, marker).stdout == ""
    write(root, "stat", proc_stat())
    wrong_user = run(root, marker, "printf 'Uid:\\t1000\\t1002\\t1000\\t1001\\n' > status")
    assert wrong_user.returncode != 0 and len(wrong_user.stdout.splitlines()) == 1, wrong_user
    write(root, "status", "Uid:\t1000\t1001\t1000\t1001\n")
    write(root, "io", "read_bytes: 20\nread_bytes: 21\nwrite_bytes: 30\n")
    assert run(root, marker).returncode != 0
    write(root, "stat", proc_stat(name="worker\nsplit"))
    assert run(root).returncode != 0
print("Synthetic process I/O: identity-only prep, exact fields, pair, missing counters, reuse, changed UID, duplicate and multiline record rejection passed.")
