"""An unprivileged, bounded reader. Never open a link supplied by the host's unit path."""
import os
import stat
import subprocess
import sys

MAX_BYTES = 16 * 1024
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


def get_bytes(root_dir, pieces, filename, uid):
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
    finally:
        os.close(directory)
    raw.decode("utf-8", "strict")
    return raw


def main(unit, path):
    # Rust additionally validates the unit alphabet and length before the SSH request.
    root = next((root for root in DIRS if path == f"{root}/{unit}"), None)
    if root is None or not unit.endswith(".service") or "/" in unit or unit.startswith("-"):
        raise ValueError
    check_loaded_unit(unit, path)
    raw = get_bytes("/", root[1:].split("/"), unit, 0)
    check_loaded_unit(unit, path)
    sys.stdout.buffer.write(raw)


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    except (OSError, ValueError, subprocess.SubprocessError):
        # Contents, private paths, and raw host diagnostics never go to stderr.
        sys.exit(1)
