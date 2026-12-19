"""Inert temporary sysfs trees. Never mount or sample the local machine's /sys."""
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

fixture = {"__name__": "bluetooth_fixture"}
exec(compile(sys.argv.pop(1), "<embedded-bluetooth-sampler>", "exec"), fixture)


class Sysfs(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.registry = self.root / "class" / "bluetooth"
        self.registry.mkdir(parents=True)

    def add(self, name, parent, devtype, *, absolute=False):
        device = parent / name
        device.mkdir(parents=True)
        (device / "uevent").write_text(f"DEVTYPE={devtype}\n", encoding="ascii")
        target = os.path.relpath(device, self.registry)
        if absolute:
            target = "/sys/" + str(device.relative_to(self.root))
        (self.registry / name).symlink_to(target)
        return device

    def host(self, name, **kwargs):
        return self.add(name, self.root / "devices" / "virtual" / "bluetooth", "host", **kwargs)

    def link(self, host, number, *, devtype="link", **kwargs):
        return self.add(f"{host.name}:{number}", host, devtype, **kwargs)

    def sample(self):
        return fixture["sample"](self.root)

    def test_reports_only_controller_ids_and_stable_counts_including_zero(self):
        first = self.host("hci0")
        self.host("hci2", absolute=True)
        third = self.host("hci10")
        one = self.link(first, 19)
        self.link(first, 22, absolute=True)
        self.link(third, 65535)
        (one / "uevent").write_text("DEVTYPE=link\nPRIVATE=ignored-fixture-value\n", encoding="ascii")
        (first / "power").mkdir()
        self.assertEqual(self.sample(), [("hci0", 2), ("hci2", 0), ("hci10", 1)])

    def test_controller_requires_exact_type_controlled_target_and_no_symlink_walk(self):
        bad_type = self.host("hci1")
        (bad_type / "uevent").write_text("DEVTYPE=host\nDEVTYPE=host\n", encoding="ascii")
        (self.registry / "hci2").symlink_to("/etc/hci2")
        outside = self.root / "other"
        (outside / "hci3").mkdir(parents=True)
        (self.root / "devices" / "shortcut").symlink_to(outside)
        (self.registry / "hci3").symlink_to("../../devices/shortcut/hci3")
        self.host("hci04")
        self.host("hci5")
        self.assertEqual(self.sample(), [("hci5", 0)])

    def test_type_missing_ambiguous_or_symlink_makes_links_unavailable(self):
        for index, corruption in enumerate(("wrong", "missing", "duplicate", "symlink", "large")):
            host = self.host(f"hci{index}")
            self.link(host, 7)
            broken = self.link(host, 8, devtype="wrong" if corruption == "wrong" else "link")
            event = broken / "uevent"
            if corruption in ("missing", "symlink"):
                event.unlink()
            if corruption == "symlink":
                event.symlink_to(host / "uevent")
            if corruption == "duplicate":
                event.write_text("DEVTYPE=link\nDEVTYPE=host\n", encoding="ascii")
            if corruption == "large":
                event.write_text("DEVTYPE=link\n" + "x" * 4096 + "\n", encoding="ascii")
        self.assertEqual(self.sample(), [(f"hci{i}", None) for i in range(5)])

    def test_class_and_child_membership_must_agree_without_alias_inference(self):
        a, b, c, d = [self.host(f"hci{i}") for i in range(4)]
        (self.registry / self.link(a, 1).name).unlink()  # Direct only
        self.link(b, "02")                              # Non-canonical handle
        wrong = self.link(c, 3)
        alt = self.link(d, 4)
        (self.registry / wrong.name).unlink()
        (self.registry / wrong.name).symlink_to(os.path.relpath(alt, self.registry))
        self.assertEqual(self.sample(), [("hci0", None), ("hci1", None), ("hci2", None), ("hci3", 1)])

    def test_replaced_same_name_link_is_not_a_complete_count(self):
        host = self.host("hci0")
        link = self.link(host, 7)
        original = fixture["named"]
        reads = 0

        def replace_link(fd, name):
            nonlocal reads
            if name == link.name:
                reads += 1
                if reads == 3:
                    # Same child name no longer identifies the originally read object.
                    (link / "uevent").rename(link / "old-event")
                    (link / "uevent").write_text("DEVTYPE=link\\n", encoding="ascii")
            return original(fd, name)

        with patch.dict(fixture, {"named": replace_link}):
            self.assertEqual(self.sample(), [("hci0", None)])

    def test_replaced_controller_and_denied_link_are_not_reported_as_zero(self):
        a = self.host("hci0")
        b = self.host("hci1")
        self.link(b, 4)
        original = fixture["sample_links"]
        real_type = fixture["kind"]

        def replace_host(*args):
            if args[2] == a.name:
                alias = self.registry / a.name
                target = os.readlink(alias)
                alias.rename(self.registry / "retired")
                alias.symlink_to(target)
            return original(*args)

        def deny_link(fd, value):
            if value == b"link":
                raise PermissionError("synthetic unreadable uevent")
            real_type(fd, value)

        with patch.dict(fixture, {"sample_links": replace_host, "kind": deny_link}):
            self.assertEqual(self.sample(), [("hci1", None)])

    def test_missing_and_bounded_views_never_emit_partial_totals(self):
        self.assertEqual(fixture["sample"](self.root / "missing"), [])
        host = self.host("hci0")
        with patch.dict(fixture, {"CLASS_LIMIT": 0}):
            self.assertEqual(self.sample(), [])
        with patch.dict(fixture, {"HCI_LIMIT": 0}):
            self.assertEqual(self.sample(), [])
        self.link(host, 1)
        with patch.dict(fixture, {"LINK_LIMIT": 0}):
            self.assertEqual(self.sample(), [("hci0", None)])
        with patch.dict(fixture, {"CHILD_LIMIT": 0}):
            self.assertEqual(self.sample(), [("hci0", None)])


unittest.main()
