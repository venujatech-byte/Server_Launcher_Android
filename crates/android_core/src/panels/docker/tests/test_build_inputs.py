"""Synthetic files only; never connect to a Docker engine or to an SSH host."""
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
from contextlib import contextmanager
from unittest.mock import patch

src = Path(__file__).resolve().parents[1] / "build_inputs.py"
spec = importlib.util.spec_from_file_location("build_inputs", src)
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)


class ProjectInputs(unittest.TestCase):
    def setUp(self):
        cache = tempfile.TemporaryDirectory()
        self.addCleanup(cache.cleanup)
        self.root = Path(cache.name)
        self.home = self.root / "home"
        self.home.mkdir()
        self.project = self.home / "web"
        self.project.mkdir()
        self.outside = self.root / "outside"
        self.outside.mkdir()
        (self.outside / "private").write_text("do not read\n")
        self.uid = os.getuid()
        (self.project / "Dockerfile").write_text("FROM scratch\n")

    @contextmanager
    def home_scope(self, _uid):
        fd = os.open(self.home, reader.DIR_FLAGS)
        try:
            yield fd
        finally:
            os.close(fd)

    def collect(self, path="web"):
        return reader.collect(path, self.uid, self.home_scope)

    def test_production_home_scope_accepts_only_real_nonroot_ssh_home(self):
        with self.assertRaises(ValueError), reader.verified_home(0):
            pass
        with patch.dict(os.environ, {"HOME": str(self.outside)}):
            with self.assertRaises(ValueError), reader.verified_home(self.uid):
                pass

    def test_reads_only_exact_regular_fixed_files(self):
        (self.project / ".dockerignore").write_text("dist\nnode_modules\n")
        (self.project / "Dockerfile.dockerignore").write_text("")
        (self.project / "src").mkdir()
        (self.project / "src" / "nested").write_text("not read")
        (self.project / ".env").write_text("private hidden spec")
        out = self.collect()
        self.assertEqual(out["dockerfile"], {"state": "readable", "text": "FROM scratch\n"})
        self.assertEqual(out["dockerignore"]["text"], "dist\nnode_modules\n")
        self.assertEqual(out["dockerfile_ignore"], {"state": "readable", "text": ""})
        self.assertEqual(out["top_names"], ["Dockerfile", "Dockerfile.dockerignore", "src"])
        self.assertTrue(out["partial"])

    def test_symlink_hardlink_and_special_file_are_never_read(self):
        (self.project / "Dockerfile").unlink()
        (self.project / "Dockerfile").symlink_to(self.outside / "private")
        os.link(self.outside / "private", self.project / ".dockerignore")
        os.mkfifo(self.project / "Dockerfile.dockerignore")
        out = self.collect()
        for key in ("dockerfile", "dockerignore", "dockerfile_ignore"):
            self.assertEqual(out[key], {"state": "unavailable", "text": None})

    def test_no_symlink_in_any_folder_and_no_path_traversal(self):
        (self.home / "reference").symlink_to(self.outside, target_is_directory=True)
        for path in ("reference", "web/sub/../../../outside", "/etc", ".", "web//", "web/./sub", "-web"):
            with self.subTest(path=path), self.assertRaises((OSError, ValueError)):
                self.collect(path)
        (self.project / "nested").symlink_to(self.outside, target_is_directory=True)
        with self.assertRaises(OSError):
            self.collect("web/nested")

    def test_cross_mount_is_never_read_even_when_inode_looks_regular(self):
        real = reader.mount_id
        forbidden = os.stat(self.project / "Dockerfile").st_ino
        def mnt(fd):
            return b"unrelated" if os.fstat(fd).st_ino == forbidden else real(fd)
        with patch.object(reader, "mount_id", mnt):
            out = self.collect()
        self.assertEqual(out["dockerfile"], {"state": "unavailable", "text": None})

    def test_bounds_and_invalid_utf8_do_not_turn_into_fake_empty_files(self):
        (self.project / "Dockerfile").write_bytes(b"x" * (reader.MAX_FILE + 1))
        (self.project / ".dockerignore").write_bytes(b"\xff")
        for n in range(reader.MAX_NAMES + 4):
            (self.project / f"name{n:03}").touch()
        out = self.collect()
        self.assertEqual(out["dockerfile"]["state"], "unavailable")
        self.assertEqual(out["dockerignore"]["state"], "unavailable")
        self.assertEqual(out["dockerfile_ignore"]["state"], "missing")
        self.assertLessEqual(len(out["top_names"]), reader.MAX_NAMES)
        self.assertTrue(out["partial"])

    def test_replaced_project_or_file_discards_entire_snapshot(self):
        scan = reader.top_names
        def swapped(directory):
            names = scan(directory)
            old = self.home / "previous"
            self.project.rename(old)
            self.project.mkdir()
            (self.project / "Dockerfile").write_text("FROM unexpected\n")
            return names
        with patch.object(reader, "top_names", swapped), self.assertRaises(ValueError):
            self.collect()

        def changed(directory):
            names = scan(directory)
            (self.project / "Dockerfile").write_text("changed\n")
            return names
        with patch.object(reader, "top_names", changed), self.assertRaises(ValueError):
            self.collect()


if __name__ == "__main__":
    unittest.main()
