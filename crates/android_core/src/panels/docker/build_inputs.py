"""Bounded inspection of three fixed Docker build inputs below an SSH user's own home."""
import json
import os
import pwd
import re
import stat
import sys
from contextlib import contextmanager

FILES = ("Dockerfile", ".dockerignore", "Dockerfile.dockerignore")
MAX_FILE = 16 * 1024
MAX_NAMES = 48
MAX_SCAN = 160
NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,95}")
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC
INODE_FLAGS = os.O_PATH | os.O_NOFOLLOW | os.O_CLOEXEC


def identity(info):
    return (
        info.st_dev, info.st_ino, info.st_mode, info.st_nlink, info.st_uid,
        info.st_gid, info.st_size, info.st_ctime_ns, info.st_mtime_ns,
    )


def mount_id(fd):
    # Kernel data about our descriptor, not any link or path supplied by the project.
    with open(f"/proc/self/fdinfo/{fd}", "rb") as reader:
        data = reader.read(4097)
    hits = [line[8:].strip() for line in data.splitlines() if line.startswith(b"mnt_id:\t")]
    if len(data) > 4096 or len(hits) != 1 or not hits[0].isdigit():
        raise ValueError
    return hits[0]


def safe_stat(info, owners):
    return info.st_uid in owners and info.st_mode & 0o022 == 0


@contextmanager
def exact_dirs(root_fd, pieces, owners, required_mount=None):
    fd = os.dup(root_fd)
    try:
        for piece in pieces:
            if not piece or piece in (".", "..") or "/" in piece:
                raise ValueError
            child = os.open(piece, DIR_FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
            if not safe_stat(os.fstat(fd), owners):
                raise ValueError
            if required_mount is not None and mount_id(fd) != required_mount:
                raise ValueError
        yield fd
    finally:
        os.close(fd)


@contextmanager
def verified_home(uid):
    if uid == 0 or os.geteuid() != uid:
        raise ValueError
    home = pwd.getpwuid(uid).pw_dir
    if os.environ.get("HOME") != home or len(home) > 4096 or not home.startswith("/"):
        raise ValueError
    parts = home[1:].split("/")
    root = os.open("/", DIR_FLAGS)
    try:
        with exact_dirs(root, parts, (0, uid)) as fd:
            if not safe_stat(os.fstat(fd), (uid,)):
                raise ValueError
            yield fd
    finally:
        os.close(root)


def listed_file(directory, name):
    try:
        return os.stat(name, dir_fd=directory, follow_symlinks=False)
    except FileNotFoundError:
        return None


def fingerprint(value):
    return None if value is None else identity(value)


def read_input(directory, name, expected, uid, expected_mount):
    if expected is None:
        return {"state": "missing", "text": None}
    unavailable = {"state": "unavailable", "text": None}
    if (
        not safe_stat(expected, (uid,)) or not stat.S_ISREG(expected.st_mode)
        or expected.st_nlink != 1 or not 0 <= expected.st_size <= MAX_FILE
    ):
        return unavailable
    # O_PATH cannot read a FIFO/device and O_NOFOLLOW cannot follow a replaced link.
    inode = os.open(name, INODE_FLAGS, dir_fd=directory)
    try:
        if identity(os.fstat(inode)) != identity(expected):
            raise ValueError
        if mount_id(inode) != expected_mount:
            return unavailable
        # Reopen only our own regular inode, not a user-supplied path.
        try:
            reader = open(f"/proc/self/fd/{inode}", "rb")
        except PermissionError:
            return unavailable
        with reader:
            if identity(os.fstat(reader.fileno())) != identity(expected):
                raise ValueError
            data = reader.read(MAX_FILE + 1)
            if len(data) != expected.st_size or identity(os.fstat(reader.fileno())) != identity(expected):
                raise ValueError
        try:
            return {"state": "readable", "text": data.decode("utf-8", "strict")}
        except UnicodeError:
            return unavailable
    finally:
        os.close(inode)


def top_names(directory):
    names = []
    partial = False
    with os.scandir(directory) as iterator:
        for index, entry in enumerate(iterator):
            if index >= MAX_SCAN or len(names) >= MAX_NAMES:
                partial = True
                break
            # No traversal, metadata query or stat of listed paths.
            if not NAME.fullmatch(entry.name):
                partial = True
                continue
            names.append(entry.name)
    return sorted(names), partial


def collect(path, uid, open_home=verified_home):
    if not isinstance(path, str) or not 0 < len(path) <= 512:
        raise ValueError
    pieces = path.split("/")
    if any(not p or p in (".", "..") or p.startswith("-") or
           not all(c.isalnum() or c in "._-" for c in p) for p in pieces):
        raise ValueError

    with open_home(uid) as home:
        home_id = identity(os.fstat(home))
        mount = mount_id(home)
        with exact_dirs(home, pieces, (uid,), mount) as directory:
            started = identity(os.fstat(directory))
            known = [listed_file(directory, name) for name in FILES]
            files = [read_input(directory, name, info, uid, mount) for name, info in zip(FILES, known)]
            names, partial = top_names(directory)
            # Discard the entire snapshot if a path was reparented or replaced during inspection.
            with open_home(uid) as checked_home:
                if identity(os.fstat(checked_home)) != home_id or mount_id(checked_home) != mount:
                    raise ValueError
                with exact_dirs(checked_home, pieces, (uid,), mount) as checked_dir:
                    if identity(os.fstat(checked_dir)) != started or identity(os.fstat(directory)) != started:
                        raise ValueError
                    for name, info in zip(FILES, known):
                        if fingerprint(listed_file(checked_dir, name)) != fingerprint(info):
                            raise ValueError

    return dict(dockerfile=files[0], dockerignore=files[1], dockerfile_ignore=files[2], top_names=names, partial=partial)


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError
        snapshot = collect(sys.argv[1], os.getuid())
        data = json.dumps(snapshot, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        sys.stdout.buffer.write(data)
    except (KeyError, OSError, ValueError):
        sys.exit(1)  # Do not print filenames, file data or host diagnostics.
