"""One manual sysfs sample. Only controller names and aggregate counts leave the host."""
import os
import re
import stat
from contextlib import contextmanager

HOST = re.compile(r"hci(?:0|[1-9][0-9]{0,9})\Z")
LINK = re.compile(r"(?:0|[1-9][0-9]{0,4})\Z")
FLAGS = os.O_RDONLY | os.O_NOFOLLOW | os.O_CLOEXEC
HCI_LIMIT, LINK_LIMIT, CLASS_LIMIT, CHILD_LIMIT = 16, 128, 512, 256


def require(condition):
    if not condition:
        raise ValueError("incomplete sample")


@contextmanager
def directory(root, *parts):
    fd = os.dup(root) if isinstance(root, int) else os.open(root, FLAGS | os.O_DIRECTORY)
    try:
        for part in parts:
            child = os.open(part, FLAGS | os.O_DIRECTORY, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def entries(fd, limit):
    with os.scandir(fd) as scan:
        for index, entry in enumerate(scan):
            require(index < limit)
            yield entry.name


def stamp(record):
    return record.st_dev, record.st_ino, record.st_mode, record.st_ctime_ns


def named(fd, name):
    return stamp(os.stat(name, dir_fd=fd, follow_symlinks=False))


def alias(fd, name):
    before = named(fd, name)
    raw = os.readlink(name, dir_fd=fd)
    prefix = "../../" if raw.startswith("../../devices/") else "/sys/"
    parts = tuple(raw[len(prefix):].split("/"))
    require(raw.startswith(prefix + "devices/") and len(raw) <= 1024 and
            3 <= len(parts) <= 32 and parts[-1] == name and
            not {"", ".", ".."}.intersection(parts) and named(fd, name) == before)
    return parts, before


def kind(fd, expected):
    with os.fdopen(os.open("uevent", FLAGS | os.O_NONBLOCK, dir_fd=fd), "rb") as file:
        require(stat.S_ISREG(os.fstat(file.fileno()).st_mode))
        data = file.read(4097)
    require(len(data) <= 4096 and data.endswith(b"\n") and b"\0" not in data and
            [line for line in data.split(b"\n") if line.startswith(b"DEVTYPE=")] ==
            [b"DEVTYPE=" + expected])


def inventory(fd):
    groups, hosts = {}, set()
    for name in entries(fd, CLASS_LIMIT):
        host, sep, _ = name.partition(":")
        if HOST.fullmatch(host) and int(host[3:]) <= 2147483647:
            if sep:
                groups.setdefault(host, set()).add(name)
            else:
                hosts.add(host)
                require(len(hosts) <= HCI_LIMIT)
    return {host: groups.get(host, set()) for host in hosts}


def sample_links(class_fd, fd, name, path, expected):
    def children():
        return {entry for entry in entries(fd, CHILD_LIMIT) if entry.startswith(name + ":")}
    require(len(expected) <= LINK_LIMIT and children() == expected)
    observed = {}
    for child in expected:
        number = child[len(name) + 1:]
        target, registration = alias(class_fd, child)
        require(LINK.fullmatch(number) and int(number) <= 65535 and target == path + (child,))
        with directory(fd, child) as link_fd:
            kind(link_fd, b"link")
            observed[child] = stamp(os.fstat(link_fd)), registration
    require(children() == expected and all(
        (named(fd, child), named(class_fd, child)) == evidence
        for child, evidence in observed.items()))
    return len(observed)


def sample(root):
    try:
        with directory(root) as sys_fd, directory(sys_fd, "class", "bluetooth") as class_fd:
            before, result = inventory(class_fd), []
            for name in sorted(before, key=lambda name: int(name[3:])):
                try:
                    path, registration = alias(class_fd, name)
                    with directory(sys_fd, *path) as fd:
                        identity = stamp(os.fstat(fd))
                        kind(fd, b"host")
                        try:
                            count = sample_links(class_fd, fd, name, path, before[name])
                        except (OSError, ValueError):
                            count = None
                    with directory(sys_fd, *path) as current:
                        if stamp(os.fstat(current)) == identity and alias(class_fd, name) == (path, registration):
                            result.append((name, registration, count))
                except (OSError, ValueError):
                    continue  # No verified controller identity to display.
            after = inventory(class_fd)
            return [(name, count if before[name] == after[name] else None)
                    for name, registration, count in result
                    if name in after and named(class_fd, name) == registration]
    except (OSError, ValueError):
        return []


if __name__ == "__main__":
    for name, count in sample("/sys"):
        print(f"{name}\t{count if count is not None else '-'}")
