"""Synthetic file-only tests; never query or open a real systemd unit."""
import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location(
    "main_file", Path(__file__).resolve().parents[1] / "main_file.py"
)
reader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(reader)


class MainFileTests(unittest.TestCase):
    def setUp(self):
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.root = Path(self.work.name)
        self.pieces = ["usr", "lib", "systemd", "system"]
        self.directory = self.root.joinpath(*self.pieces)
        self.directory.mkdir(parents=True)
        for path in [self.root, *self.root.rglob("*")]:
            path.chmod(0o755)
        self.file = self.directory / "demo.service"
        self.file.write_bytes(b"[Service]\nExecStart=/usr/bin/true\n")
        self.file.chmod(0o644)

    def read(self):
        return reader.get_bytes(self.root, self.pieces, "demo.service", os.getuid())

    def test_regular_plain_utf8_file_is_returned_byte_for_byte(self):
        self.assertEqual(self.read(), self.file.read_bytes())

    def test_final_symlink_even_to_an_allowed_file_is_refused(self):
        self.file.rename(self.directory / "other.service")
        self.file.symlink_to(self.directory / "other.service")
        with self.assertRaises(ValueError):
            self.read()

    def test_intermediate_symlink_including_usrmerge_alias_is_refused(self):
        (self.root / "lib").symlink_to("usr/lib")
        self.pieces = ["lib", "systemd", "system"]
        with self.assertRaises(OSError):
            self.read()

    def test_writable_parent_or_file_is_refused(self):
        self.directory.chmod(0o775)
        with self.assertRaises(ValueError):
            self.read()
        self.directory.chmod(0o755)
        self.file.chmod(0o666)
        with self.assertRaises(ValueError):
            self.read()

    def test_hardlinks_fifos_and_incompatible_content_are_refused(self):
        os.link(self.file, self.directory / "second.service")
        with self.assertRaises(ValueError):
            self.read()
        self.file.unlink()
        os.mkfifo(self.file)
        with self.assertRaises(ValueError):
            self.read()
        self.file.unlink()
        self.file.write_bytes(b"x" * (reader.MAX_BYTES + 1))
        with self.assertRaises(ValueError):
            self.read()
        self.file.write_bytes(b"\xff")
        with self.assertRaises(UnicodeError):
            self.read()

    def folder(self):
        return reader.get_folder(self.root, self.pieces, "demo.service", os.getuid())

    def test_folder_lists_names_but_never_reads_or_follows_entries(self):
        outside = self.root / "outside"
        outside.mkdir()
        (outside / "private.service").write_bytes(b"private contents")
        (self.directory / "alias").symlink_to(outside)
        (self.directory / "other.service").write_bytes(b"other secret")
        self.assertEqual(self.folder(), b"unit-folder/1 0\ndemo.service\nalias\nother.service\n")

    def test_folder_rejects_redirected_directories_and_replaced_main_file(self):
        self.pieces = ["lib", "systemd", "system"]
        (self.root / "lib").symlink_to("usr/lib")
        with self.assertRaises(OSError):
            self.folder()
        self.pieces = ["usr", "lib", "systemd", "system"]
        self.file.unlink()
        self.file.symlink_to("other.service")
        with self.assertRaises(ValueError):
            self.folder()

    def test_huge_or_unsafe_folder_names_report_partial(self):
        (self.directory / "unsafe\nname.service").touch()
        for index in range(110):
            (self.directory / f"a-{index}.service").touch()
        output = self.folder()
        self.assertTrue(output.startswith(b"unit-folder/1 1\ndemo.service\n"))
        self.assertLessEqual(len(output), reader.MAX_BYTES)
        self.assertLessEqual(len(output.splitlines()) - 1, reader.MAX_FOLDER_NAMES)
        self.assertNotIn(b"unsafe", output)

    def test_metadata_must_uniquely_match_loaded_nontransient_unit(self):
        path = "/usr/lib/systemd/system/demo.service"
        valid = (
            b"FragmentPath=/usr/lib/systemd/system/demo.service\nTransient=no\n"
            b"Id=demo.service\nLoadState=loaded\n"
        )
        self.assertTrue(reader.matches_loaded_unit(valid, "demo.service", path))
        for raw in [
            valid.replace(b"Id=demo", b"Id=other"),
            valid.replace(b"LoadState=loaded", b"LoadState=not-found"),
            valid.replace(b"Transient=no", b"Transient=yes"),
            valid.replace(b"FragmentPath=/usr", b"FragmentPath=/run"),
            valid + b"Id=demo.service\n",
            valid + b"Unknown=1\n",
            valid[:-1],
        ]:
            self.assertFalse(reader.matches_loaded_unit(raw, "demo.service", path))


class DropInTests(unittest.TestCase):
    unit = "demo.service"
    path = "/etc/systemd/system/demo.service.d/override.conf"
    object_path = "/org/freedesktop/systemd1/unit/demo_2eservice"

    @staticmethod
    def record(kind, data):
        return json.dumps({"type": kind, "data": data}).encode() + b"\n"

    def fixture(self, paths, *, unit=None, state="loaded", transient=False):
        def call(args):
            if args[0] == "call":
                self.assertEqual(args[-3:], ["GetUnit", "s", self.unit])
                return self.record("o", [self.object_path])
            self.assertEqual(args, [
                "get-property", reader.BUS_MANAGER, self.object_path, reader.BUS_MANAGER + ".Unit",
                "Id", "LoadState", "Transient", "DropInPaths",
            ])
            return (
                self.record("s", unit or self.unit) + self.record("s", state)
                + self.record("b", transient) + self.record("as", paths)
            )
        return call

    def create_file(self):
        work = tempfile.TemporaryDirectory()
        self.addCleanup(work.cleanup)
        root = Path(work.name)
        real = root / self.path[1:]
        real.parent.mkdir(parents=True)
        real.write_bytes(b"[Service]\nEnvironment=SYNTHETIC=fixture\n")
        self.assertTrue(reader.protected(real.stat(), os.getuid()))
        return root, real

    def test_typed_listing_includes_only_direct_supported_choices(self):
        outside = "/etc/systemd/system/service.d/shared.conf"
        another = "/usr/lib/systemd/system/demo.service.d/10-stock.conf"
        raw = reader.listed_drop_ins(self.unit, self.fixture([outside, self.path, another]))
        self.assertEqual(raw.decode().splitlines(), ["unit-drop-ins/1 1", self.path, another])
        self.assertEqual(reader.listed_drop_ins(self.unit, self.fixture([])), b"unit-drop-ins/1 0\n")

    def test_no_ambiguous_whitespace_or_substring_membership(self):
        root, _ = self.create_file()
        unsafe = "/etc/systemd/system/demo.service.d/leading-name.conf " + self.path
        with self.assertRaises(ValueError):
            reader.read_reported_drop_in(self.unit, self.path, root, os.getuid(), self.fixture([unsafe]))
        split = reader.listed_drop_ins(self.unit, self.fixture([unsafe]))
        self.assertEqual(split, b"unit-drop-ins/1 1\n")

    def test_match_must_be_a_loaded_nontransient_canonical_unit_and_unique_array(self):
        for bad in [
            self.fixture([self.path], unit="alias.service"),
            self.fixture([self.path], transient=True),
            self.fixture([self.path], state="not-found"),
            self.fixture([self.path, self.path]),
            self.fixture(self.path),
            self.fixture([3]),
        ]:
            with self.assertRaises(ValueError):
                reader.observed_drop_ins(self.unit, bad)
        for raw in [b'{"type":"as","type":"as","data":[]}\n', b'[]', b'x' * (reader.MAX_BYTES + 1)]:
            with self.assertRaises(ValueError):
                reader.bus_records(raw, ("as",))

    def test_typed_json_replies_are_framed_without_splitting_paths_on_whitespace(self):
        path = self.path + " with words"
        first = self.record("s", self.unit).rstrip()
        second = self.record("as", [path]).rstrip()
        self.assertEqual(reader.bus_records(first + second, ("s", "as")), [self.unit, [path]])
        self.assertEqual(reader.bus_records(first + b"\n" + second, ("s", "as")), [self.unit, [path]])
        with self.assertRaises(ValueError):
            reader.bus_records(first + second + first, ("s", "as"))

    def test_exact_reported_regular_drop_in_reads_and_checks_twice(self):
        root, real = self.create_file()
        fixture = self.fixture([self.path])
        seen = []
        def call(args):
            seen.append(args[0])
            return fixture(args)
        actual = reader.read_reported_drop_in(self.unit, self.path, root, os.getuid(), call)
        self.assertEqual(actual, real.read_bytes())
        self.assertEqual(seen, ["call", "get-property", "call", "get-property"])

    def test_removed_reported_path_or_symlink_never_returns_contents(self):
        root, real = self.create_file()
        first = self.fixture([self.path])
        second = self.fixture([])
        reads = iter((first, first, second, second))
        with self.assertRaises(ValueError):
            reader.read_reported_drop_in(self.unit, self.path, root, os.getuid(), lambda args: next(reads)(args))
        real.rename(real.with_name("private.conf"))
        real.symlink_to("private.conf")
        with self.assertRaises(ValueError):
            reader.read_reported_drop_in(self.unit, self.path, root, os.getuid(), first)


if __name__ == "__main__":
    unittest.main()
