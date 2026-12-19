"""Require a fresh Gradle JUnit result for each exact Android 36 fixture."""

import argparse
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def checked_results(report_dir, start, expected):
    names = tuple(expected)
    if not names or len(set(names)) != len(names):
        raise ValueError("Supply at least one distinct exact test name.")
    candidates = {name: [] for name in names}
    fresh = 0
    for report in sorted(report_dir.glob("TEST-*.xml")):
        stat = report.stat()
        if stat.st_mtime_ns < start:
            continue
        fresh += 1
        if stat.st_size > 8 * 1024 * 1024:
            raise ValueError("A fresh JUnit XML report exceeded 8 MiB.")
        root = ET.parse(report).getroot()
        if root.tag not in {"testsuite", "testsuites"}:
            raise ValueError("A fresh XML report is not JUnit.")
        for case in root.iter("testcase"):
            name = f"{case.get('classname', '')}.{case.get('name', '')}"
            # Robolectric 4.16.1 may append the selected Android SDK to the method.
            key = name.removesuffix("[36]")
            if key not in candidates:
                continue
            results = {child.tag for child in case}
            status = case.get("status", "").lower()
            if results & {"failure", "error"} or status in {"failed", "error"}:
                candidates[key].append("failed")
            elif results & {"skipped", "ignored"} or status in {"skipped", "ignored", "notrun"}:
                candidates[key].append("skipped")
            else:
                candidates[key].append("passed")
    if fresh == 0:
        raise ValueError("No fresh Gradle JUnit XML reports.")
    failures = []
    for name, outcomes in candidates.items():
        if not outcomes:
            failures.append(f"{name}: missing")
        elif len(outcomes) != 1:
            failures.append(f"{name}: expected one result, found {len(outcomes)}")
        elif outcomes != ["passed"]:
            failures.append(f"{name}: {outcomes[0]}")
    if failures:
        raise ValueError("; ".join(failures))
    return names


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reports", type=Path)
    parser.add_argument("--since", type=Path, required=True, help="Marker created before the Gradle test step")
    parser.add_argument("--expect", nargs="+", required=True, help="Fully qualified exact Class.method names")
    args = parser.parse_args()
    try:
        names = checked_results(args.reports, args.since.stat().st_mtime_ns, args.expect)
    except (OSError, ET.ParseError, ValueError) as error:
        print(f"Android verification failed: {error}", file=sys.stderr)
        return 1
    for name in names:
        print(f"Verified passed: {name}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
