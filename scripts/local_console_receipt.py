"""Validate the test-only local console receipt without republishing its logs."""

import argparse
from pathlib import Path
import re


SCHEMA = "local-console-v1"
MAX_LOG_BYTES = 8_192
LINE = re.compile(
    rf"{SCHEMA} api=(\d{{2}}) startup=([a-z-]+) uid=([a-z-]+) pty=([a-z-]+) pipe=([a-z-]+)"
)
STARTUP = {
    "ready": "Reached the console",
    "vault-blocked": "Blocked before the console (vault startup)",
    "flow-interrupted": "Startup or navigation interrupted",
    "not-run": "Not run",
}
RESULTS = {
    "passed": "Passed",
    "not-run": "Not run",
    "flow-interrupted": "Probe or cleanup interrupted",
    "unexpected-success-output": "Expected result text not verified",
    "bind-refused": "Isolated service bind refused",
    "service-lost": "Isolated service connection lost",
    "bind-deadline": "Isolated service bind timed out",
    "reply-deadline": "Isolated service reply timed out",
    "tool-unavailable": "Stock tool unavailable",
    "tool-failed": "Stock tool failed",
    "tool-deadline": "Stock tool timed out",
    "native-pty-unavailable": "Native PTY unavailable",
    "console-unavailable": "Console reported unavailable",
    "no-exit-status": "No exit status",
    "stopped": "Stopped",
    "probe-reported-failure": "Probe reported failure",
    "unexpected-result": "Unexpected result",
}
ROWS = (
    ("Production console", STARTUP),
    ("Non-root isolated UID distinct from the app", RESULTS),
    ("Fixed two-way PTY bytes, no child process", RESULTS),
    ("Fixed stock child exchange over pipes only", RESULTS),
)


def parse_receipt(log: bytes, api: int) -> tuple[str, ...] | None:
    if len(log) > MAX_LOG_BYTES:
        return None
    candidates = [line for line in log.decode("ascii", "replace").splitlines()
                  if line.startswith(SCHEMA)]
    match = LINE.fullmatch(candidates[0]) if len(candidates) == 1 else None
    if not match or int(match[1]) != api:
        return None
    startup, *probes = match.groups()[1:]
    if startup not in STARTUP or any(probe not in RESULTS for probe in probes):
        return None
    if startup != "ready" and any(probe != "not-run" for probe in probes):
        return None
    # An interrupted probe does not reopen the review or start a later probe.
    unfinished = False
    for probe in probes:
        if unfinished and probe != "not-run":
            return None
        unfinished |= probe in {"not-run", "flow-interrupted"}
    return (startup, *probes)


def render(log: bytes, api: int, device_outcome: str) -> tuple[bool, str]:
    receipt = parse_receipt(log, api)
    passed = device_outcome == "success" and receipt == ("ready", "passed", "passed", "passed")
    lines = [
        f"### Stock Android local console — API {api}",
        "",
        f"Smoke-test gate: **{'passed' if passed else 'not passed'}**.",
        "",
    ]
    if receipt is None:
        lines.extend([
            "No valid capability receipt. The test may not have reached instrumentation.",
            "",
        ])
    elif device_outcome != "success":
        lines.extend(["The device test step did not complete successfully.", ""])
    lines.extend(["| Capability | Observation |", "| --- | --- |"])
    for index, (label, states) in enumerate(ROWS):
        state = states[receipt[index]] if receipt else "Not observed"
        lines.append(f"| {label} | {state} |")
    lines.extend([
        "",
        "Not tested: attaching a child to a PTY, interactive shell, terminal resize/job control, "
        "or a Termux/PRoot runtime.",
        "",
    ])
    return passed, "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("api", type=int, choices=[34, 36])
    parser.add_argument("device_outcome")
    parser.add_argument("log", type=Path)
    options = parser.parse_args()
    try:
        with options.log.open("rb") as handle:
            evidence = handle.read(MAX_LOG_BYTES + 1)
    except FileNotFoundError:
        evidence = b""
    success, document = render(evidence, options.api, options.device_outcome)
    print(document)
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())
