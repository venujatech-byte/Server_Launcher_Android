#!/usr/bin/env python3
"""Run the host disk reader against temporary sysfs fixtures only."""
from pathlib import Path
import re
import shlex
import string
import subprocess
import tempfile

module = Path(__file__).resolve().parents[1] / "crates/android_core/src/panels/machine/disks.rs"
source = module.read_text()
reader = re.search(r'const READ: &str = r#"(.*?)"#;', source, re.S)[1]
command = re.search(r'format!\(\s*r#"(root=/sys/block.*?)"#', source, re.S)[1].replace("{READ}", reader)
for key in ("MAX_NAMES", "MAX_DISKS", "MAX_MODEL"):
    command = command.replace("{" + key + "}", re.search(rf"const {key}: usize = ([0-9]+);", source)[1])


def query(root, check=True):
    fixture = command.replace("root=/sys/block", "root=" + shlex.quote(str(root)), 1)
    assert "/sys/block" not in fixture and "/dev/" not in fixture
    return subprocess.run(["/bin/sh", "-c", fixture], env={"LANG": "C", "PATH": "/usr/bin:/bin"},
                          text=True, capture_output=True, check=check, timeout=5)


def attribute(root, name, tail, value):
    path = root / name / tail
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(value + "\n")


with tempfile.TemporaryDirectory(prefix="sl-disks-fixture-") as tmp:
    block = Path(tmp) / "block"
    assert query(block, check=False).returncode != 0
    block.mkdir()
    assert query(block).stdout == "whole-disks:v1\ncomplete\n"
    (block / "sda").mkdir()
    assert query(block).stdout == "whole-disks:v1\npartial\n"
    for name in ("sda1", "nvme1n1p2", "nvme1c1n1", "mmcblk0boot1", "mmcblk0p1",
                 "dm-0", "md0", "loop0", "ram0", "nbd0", "sr0"):
        attribute(block, name, "size", "4096")
    attribute(block, "sda", "queue/rotational", "1")
    attribute(block, "sda", "device/model", "Model\twith space")
    attribute(block, "nvme0n1", "size", "0")
    attribute(block, "nvme0n1", "queue/rotational", "not numeric")
    attribute(block, "nvme0n1", "device/model", "SSD")
    attribute(block, "vda", "size", "2097152")
    attribute(block, "vda", "queue/rotational", "0")
    attribute(block, "vda", "device/model", "X" * 97)
    rows = query(block).stdout.splitlines()
    assert rows == ["whole-disks:v1", "nvme0n1\t\t\tSSD", "sda\t\t1\tModel with space",
                    "vda\t2097152\t0\t", "complete"], rows

    crowded = Path(tmp) / "crowded"
    for a in string.ascii_lowercase[:3]:
        for b in string.ascii_lowercase:
            attribute(crowded, f"sd{a}{b}", "size", "7340032")
            attribute(crowded, f"sd{a}{b}", "device/model", "X" * 96)
    output = query(crowded).stdout
    assert len(output.splitlines()) == 66 and output.endswith("partial\n"), output
    assert len(output.encode()) <= 12 * 1024

    capped = Path(tmp) / "capped"
    for i in range(257):
        (capped / f"loop{i}").mkdir(parents=True)
    attribute(capped, "vda", "size", "55")
    assert query(capped).stdout == "whole-disks:v1\npartial\n"
print("Synthetic whole-disk query: unsupported, empty, partial, field suppression, disk filter, row/byte/name caps passed.")
