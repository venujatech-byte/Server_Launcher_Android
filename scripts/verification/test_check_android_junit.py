import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
import xml.etree.ElementTree as ET

from check_android_junit import checked_results


DRAWER = "dev.serverlauncher.ui.nav.WorkspacesDrawerRoboTest.narrowDrawer"
JOURNAL = "dev.serverlauncher.ui.screens.DesktopServiceManagerRoboTest.xrdpJournal"
START = 2_000_000_000


class AndroidJUnitGateTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)
        self.marker = self.directory / "start"
        self.marker.touch()
        os.utime(self.marker, ns=(START, START))

    def report(self, cases, *, stale=False, name="fixture"):
        root = ET.Element("testsuites")
        suite = ET.SubElement(root, "testsuite")
        for name_or_variant, outcome in cases:
            classname, case_name = name_or_variant.rsplit(".", 1)
            case = ET.SubElement(suite, "testcase", classname=classname, name=case_name)
            if outcome:
                ET.SubElement(case, outcome, message="private fixture detail")
        output = self.directory / f"TEST-{name}.xml"
        ET.ElementTree(root).write(output)
        stamp = START - 1_000_000_000 if stale else START + 1_000_000_000
        os.utime(output, ns=(stamp, stamp))

    def test_exact_pass_and_expected_sdk_suffix(self):
        self.report([(DRAWER, None), (JOURNAL + "[36]", None)])
        self.assertEqual(checked_results(self.directory, START, [DRAWER, JOURNAL]), (DRAWER, JOURNAL))

    def test_optional_requested_result_may_not_be_missing(self):
        self.report([(DRAWER, None), (JOURNAL + "[35]", None), (JOURNAL + "Other", None)])
        with self.assertRaisesRegex(ValueError, "xrdpJournal: missing"):
            checked_results(self.directory, START, [DRAWER, JOURNAL])

    def test_assumption_skip_is_failure_even_if_another_fixture_passed(self):
        self.report([(DRAWER, None), (JOURNAL + "[36]", "skipped")])
        with self.assertRaisesRegex(ValueError, "xrdpJournal: skipped"):
            checked_results(self.directory, START, [DRAWER, JOURNAL])

    def test_failure_and_duplicate_cannot_satisfy_one_success(self):
        self.report([(DRAWER, "failure"), (JOURNAL, None), (JOURNAL + "[36]", None)])
        with self.assertRaisesRegex(ValueError, "narrowDrawer: failed; .*xrdpJournal: expected one result"):
            checked_results(self.directory, START, [DRAWER, JOURNAL])

    def test_no_new_report_cannot_use_a_cached_pass(self):
        self.report([(DRAWER, None)], stale=True)
        with self.assertRaisesRegex(ValueError, "No fresh"):
            checked_results(self.directory, START, [DRAWER])

    def test_malformed_fresh_report_fails(self):
        (self.directory / "TEST-bad.xml").write_text("<testsuite")
        with self.assertRaises(ET.ParseError):
            checked_results(self.directory, START, [DRAWER])

    def test_cli_returns_failure_for_skipped_result_without_disclosing_message(self):
        self.report([(DRAWER, "skipped")])
        checker = Path(__file__).with_name("check_android_junit.py")
        result = subprocess.run(
            [sys.executable, "-B", checker, self.directory, "--since", self.marker, "--expect", DRAWER],
            capture_output=True, text=True, check=False,
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("narrowDrawer: skipped", result.stderr)
        self.assertNotIn("private fixture detail", result.stderr)


if __name__ == "__main__":
    unittest.main()
