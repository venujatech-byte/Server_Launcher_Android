"""An unprivileged, bounded reader. Never open a link supplied by the host's unit path."""
import os
import stat
import subprocess
import sys
from contextlib import contextmanager

MAX_BYTES = 16 * 1024
MAX_FOLDER_NAMES = 96
MAX_FOLDER_SCAN = 512
DIRS = ("/usr/lib/systemd/system", "/lib/systemd/system")
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC


def matches_loaded_unit(raw, unit, path):
    if not raw.endswith(b"\n") or len(raw) > 4096:
        return False
    fields = {}
    for line in raw.split(b"\n")[:-1]:
        key, separator, value = line.partition(b"=")
        if not separator or key in fields:
            return False
        fields[key] = value
    return fields == {
        b"Id": unit.encode("ascii"),
        b"LoadState": b"loaded",
        b"Transient": b"no",
        b"FragmentPath": path.encode("ascii"),
    }


def check_loaded_unit(unit, path):
    result = subprocess.run(
        [
            "/usr/bin/systemctl", "--system", "--no-pager", "--no-ask-password",
            "show", "--property=Id,LoadState,Transient,FragmentPath", "--", unit,
        ],
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        env={"PATH": "/usr/bin:/bin", "LC_ALL": "C", "SYSTEMD_COLORS": "0", "SYSTEMD_URLIFY": "0"},
        timeout=3, check=True,
    )
    if not matches_loaded_unit(result.stdout, unit, path):
        raise ValueError


def protected(info, uid):
    return info.st_uid == uid and info.st_mode & 0o022 == 0


def checked_file(info, uid):
    return (
        protected(info, uid) and stat.S_ISREG(info.st_mode)
        and info.st_nlink == 1 and info.st_size <= MAX_BYTES
    )


def identity(info):
    return (
        info.st_dev, info.st_ino, info.st_mode, info.st_nlink, info.st_uid,
        info.st_size, info.st_mtime_ns, info.st_ctime_ns,
    )


@contextmanager
def exact_directory(root_dir, pieces, uid):
    directory = os.open(root_dir, DIR_FLAGS)
    try:
        if not protected(os.fstat(directory), uid):
            raise ValueError
        for piece in pieces:
            next_dir = os.open(piece, DIR_FLAGS, dir_fd=directory)
            os.close(directory)
            directory = next_dir
            if not protected(os.fstat(directory), uid):
                raise ValueError

        yield directory
    finally:
        os.close(directory)


def get_bytes(root_dir, pieces, filename, uid):
    with exact_directory(root_dir, pieces, uid) as directory:
        # Open an inode reference first, without opening a FIFO/device for I/O.
        # Linux O_PATH|O_NOFOLLOW yields an O_PATH descriptor to a final link
        # rather than following it; fstat rejects that (and every non-regular inode).
        inode = os.open(filename, os.O_PATH | os.O_NOFOLLOW | os.O_CLOEXEC, dir_fd=directory)
        try:
            original = os.fstat(inode)
            if not checked_file(original, uid):
                raise ValueError
            # This is our own kernel descriptor, never a link in the supplied unit path.
            with open(f"/proc/self/fd/{inode}", "rb") as reader:
                if identity(os.fstat(reader.fileno())) != identity(original):
                    raise ValueError
                raw = reader.read(MAX_BYTES + 1)
                still = os.fstat(reader.fileno())
            final = os.stat(filename, dir_fd=directory, follow_symlinks=False)
            if (
                (identity(original) != identity(still) or identity(original) != identity(final))
                or len(raw) != original.st_size or len(raw) > MAX_BYTES
            ):
                raise ValueError
        finally:
            os.close(inode)
    raw.decode("utf-8", "strict")
    return raw


def usable_name(name):
    return (
        0 < len(name) <= 255 and name not in (".", "..")
        and all(c.isascii() and (c.isalnum() or c in "_.-:@") for c in name)
    )


def get_folder(root_dir, pieces, filename, uid):
    # Names only, not file content. scandir on the checked descriptor never follows
    # entry symlinks or reopens the untrusted directory path.
    with exact_directory(root_dir, pieces, uid) as directory:
        opened = os.fstat(directory)
        main_file = os.stat(filename, dir_fd=directory, follow_symlinks=False)
        if not checked_file(main_file, uid):
            raise ValueError
        names = []
        partial = False
        remaining = MAX_BYTES - 32 - len(filename)
        with os.scandir(directory) as entries:
            for index, entry in enumerate(entries):
                if index >= MAX_FOLDER_SCAN:
                    partial = True
                    break
                name = entry.name
                if name == filename:
                    continue
                if not usable_name(name):
                    partial = True
                    continue
                if len(names) + 1 >= MAX_FOLDER_NAMES or len(name) + 1 > remaining:
                    partial = True
                    break
                names.append(name)
                remaining -= len(name) + 1

        # Detect path or entry replacement before returning the result; never list
        # the second descriptor or a substituted directory.
        with exact_directory(root_dir, pieces, uid) as current_directory:
            current_file = os.stat(filename, dir_fd=current_directory, follow_symlinks=False)
            if (identity(os.fstat(current_directory)) != identity(opened)
                    or identity(current_file) != identity(main_file)):
                raise ValueError

    prefix = f"unit-folder/1 {int(partial)}"
    return ("\n".join((prefix, filename, *sorted(names))) + "\n").encode("ascii")


def main(unit, path, operation="preview"):
    # Rust additionally validates the unit alphabet and length before the SSH request.
    root = next((root for root in DIRS if path == f"{root}/{unit}"), None)
    if root is None or not unit.endswith(".service") or "/" in unit or unit.startswith("-"):
        raise ValueError
    check_loaded_unit(unit, path)
    if operation == "folder":
        raw = get_folder("/", root[1:].split("/"), unit, 0)
    elif operation == "preview":
        raw = get_bytes("/", root[1:].split("/"), unit, 0)
    else:
        raise ValueError
    check_loaded_unit(unit, path)
    sys.stdout.buffer.write(raw)


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except (OSError, ValueError, subprocess.SubprocessError):
        # Contents, private paths, and raw host diagnostics never go to stderr.
        sys.exit(1)
