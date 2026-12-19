import unittest

from local_console_receipt import MAX_LOG_BYTES, render


def receipt(startup="ready", uid="passed", pty="passed", pipe="passed") -> bytes:
    return f"local-console-v1 api=34 startup={startup} uid={uid} pty={pty} pipe={pipe}\n".encode()


class DeviceReceiptTest(unittest.TestCase):
    def test_valid_receipt_does_not_claim_an_interactive_shell(self):
        passed, summary = render(receipt(), 34, "success")
        self.assertTrue(passed)
        self.assertIn("| Fixed two-way PTY bytes, no child process | Passed |", summary)
        self.assertIn("Not tested: attaching a child", summary)

    def test_prior_observation_survives_interrupted_probe(self):
        passed, summary = render(receipt(pty="flow-interrupted", pipe="not-run"), 34, "failure")
        self.assertFalse(passed)
        self.assertIn("| Non-root isolated UID distinct from the app | Passed |", summary)
        self.assertIn("| Fixed two-way PTY bytes, no child process | Probe or cleanup interrupted |", summary)
        self.assertIn("| Fixed stock child exchange over pipes only | Not run |", summary)

    def test_vault_failure_does_not_imply_unsupported_pty(self):
        passed, summary = render(receipt("vault-blocked", "not-run", "not-run", "not-run"), 34, "failure")
        self.assertFalse(passed)
        self.assertIn("Blocked before the console (vault startup)", summary)
        self.assertIn("| Fixed two-way PTY bytes, no child process | Not run |", summary)

    def test_a_passing_receipt_does_not_override_gradle_failure(self):
        passed, summary = render(receipt(), 34, "failure")
        self.assertFalse(passed)
        self.assertIn("The device test step did not complete successfully", summary)

    def test_ambiguous_malformed_or_impossible_receipts_report_no_observation(self):
        for payload, api in [
            (b"", 34),
            (receipt() * 2, 34),
            (receipt(), 36),
            (receipt(pty="not-run"), 34),
            (receipt(pty="flow-interrupted"), 34),
            (receipt("vault-blocked"), 34),
            (receipt(pipe="unrecognized-secret"), 34),
            (receipt() + b"a" * MAX_LOG_BYTES, 34),
        ]:
            with self.subTest(payload=payload[:128], api=api):
                passed, summary = render(payload, api, "success")
                self.assertFalse(passed)
                self.assertIn("No valid capability receipt", summary)
                self.assertNotIn("unrecognized-secret", summary)
