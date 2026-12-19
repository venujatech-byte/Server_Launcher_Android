"""No credentials, external service, device or signing key needed."""
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(temp.name)
        self.git("init", "-q", "-b", "main")
        self.git("config", "user.name", "Release test")
        self.git("config", "user.email", "fixture@example.invalid")
        self.sha = self.commit("first")
        self.version, self.marker, _ = release.plan(self.sha, "42", {}, {})
        self.body = release.notes(self.sha, "main", self.marker, None)

    def git(self, *args):
        return release.command("git", *args).strip()

    def commit(self, message):
        self.git("commit", "--allow-empty", "-qm", message)
        return self.git("rev-parse", "HEAD")

    def test_initial_and_branch_changelog(self):
        self.assertEqual(self.version, "0.0.1")
        self.assertIn("## Initial release", self.body)
        self.assertIn(" first", self.body)
        self.git("tag", "-a", self.version, "-m", self.body)
        self.git("tag", "0.0.9")
        self.git("tag", "v9.8.7")
        self.git("tag", "0.0.10")
        self.git("switch", "-qc", "feature/test")
        sha = self.commit("untouched $(command) ::warning:: [@name]")
        published = {self.version: {"marker": self.marker, "draft": False},
                     "0.0.9": {"marker": "", "draft": True}}
        name, marker, previous = release.plan(sha, "44", release.tags(), published)
        self.assertEqual((name, previous), ("0.0.11", self.version))
        notes = release.notes(sha, "branch/<x>", marker, previous)
        self.assertIn("branch/&lt;x&gt;", notes)
        self.assertNotIn(" first", notes)
        self.assertIn("    " + sha[:7] + " untouched $(command)", notes)
        self.assertEqual(release.plan(self.sha, "42", release.tags(), published)[0], self.version)

    def test_changelog_ignores_divergent_and_draft_tags_until_merge(self):
        self.git("tag", "-a", self.version, "-m", self.body)
        self.git("switch", "-qc", "other")
        self.commit("unrelated published work")
        self.git("tag", "0.0.3")
        self.git("switch", "main")
        sha = self.commit("new main work")
        published = {self.version: {"marker": self.marker, "draft": False},
                     "0.0.3": {"marker": "", "draft": False},
                     "0.0.4": {"marker": "", "draft": True}}
        name, marker, previous = release.plan(sha, "44", release.tags(), published)
        self.assertEqual((name, previous), ("0.0.5", "0.0.1"))
        body = release.notes(sha, "main", marker, previous)
        self.assertIn("## Changes since 0.0.1", body)
        self.assertIn(" new main work", body)
        self.assertNotIn(" unrelated published work", body)
        self.git("merge", "-q", "--no-ff", "-m", "merge publication branch", "other")
        sha = self.git("rev-parse", "HEAD")
        name, marker, previous = release.plan(sha, "45", release.tags(), published)
        self.assertEqual((name, previous), ("0.0.5", "0.0.3"))
        body = release.notes(sha, "main", marker, previous)
        self.assertIn("## Changes since 0.0.3", body)
        self.assertIn(" merge publication branch", body)
        self.assertNotIn(" unrelated published work", body)

    def test_no_published_ancestor_uses_only_reachable_history(self):
        self.git("tag", "-a", self.version, "-m", self.body)
        self.git("switch", "--orphan", "independent")
        self.commit("new root")
        sha = self.commit("new tip")
        published = {self.version: {"marker": self.marker, "draft": False}}
        name, marker, previous = release.plan(sha, "44", release.tags(), published)
        self.assertEqual((name, previous), ("0.0.2", None))
        body = release.notes(sha, "independent", marker, previous, has_published=True)
        self.assertIn("## Full history (no published ancestor)", body)
        self.assertIn(" new root", body)
        self.assertIn(" new tip", body)
        self.assertNotIn(" first", body)

    def test_new_notes_require_exact_source_and_valid_prior_tag(self):
        published = {"0.0.2": {"marker": "", "draft": False}}
        with self.assertRaisesRegex(SystemExit, "Pushed commit is unavailable"):
            release.plan("e" * 40, "43", {}, {})
        with self.assertRaisesRegex(SystemExit, "Published tag 0.0.2 is missing"):
            release.plan(self.sha, "43", {}, published)
        Path("data").write_text("fixture")
        self.git("tag", "0.0.2", self.git("hash-object", "-w", "data"))
        with self.assertRaisesRegex(SystemExit, "does not resolve to a commit"):
            release.plan(self.sha, "43", release.tags(), published)
        self.git("tag", "-a", self.version, "-m", self.body, self.commit("moved tag"))
        with self.assertRaisesRegex(SystemExit, "does not match its recorded push"):
            release.plan(self.sha, "43", release.tags(), {
                self.version: {"marker": self.marker, "draft": False}})

    def test_retry_preserves_complete_annotation_with_newer_release(self):
        self.git("tag", "-a", "--cleanup=verbatim", self.version, "-m", self.body)
        self.commit("newer release")
        self.git("tag", "0.0.6")
        published = {self.version: {"marker": self.marker, "draft": True},
                     "0.0.6": {"marker": "", "draft": False}}
        with patch.object(release, "releases", return_value=published), \
                patch.object(release, "notes", side_effect=AssertionError("retry recomputed notes")), \
                patch.object(release, "publish") as publish, \
                patch("sys.argv", ["release.py", "publish", "signed"]), \
                patch.dict(os.environ, SOURCE_SHA=self.sha, PUSH_ID="42", RELEASE_VERSION=self.version,
                           SOURCE_BRANCH="main", DEFAULT_BRANCH="main"):
            release.main()
        publish.assert_called_once_with(Path("signed"), self.version, self.sha, self.body,
                                        published[self.version], False, True)

    def test_rerun_missing_tag_and_collision_guards(self):
        with self.assertRaises(SystemExit):
            release.plan(self.sha, "42", {}, {self.version: {"marker": self.marker, "draft": False}})
        self.git("tag", "-a", self.version, "-m", self.body)
        with self.assertRaises(SystemExit):
            release.plan(self.sha, "42", release.tags(), {self.version: {"marker": "unrelated"}})
        with self.assertRaises(SystemExit):
            release.plan(self.sha, "push\nversion=bad", {}, {})
        with self.assertRaises(SystemExit):
            release.plan(self.sha, "42", {"0.0.2100000000": "tag previous"}, {})

    def test_empty_range_and_retry_after_tag_creation(self):
        self.git("tag", "-a", self.version, "-m", self.body)
        self.assertIn("No additional commits", release.notes(self.sha, "main", self.marker, self.version))
        self.assertEqual(release.plan(self.sha, "42", release.tags(), {})[0], self.version)
        self.assertEqual(release.plan(self.sha, "43", release.tags(), {})[0], "0.0.2")

    def make_assets(self):
        directory = Path(tempfile.mkdtemp(prefix="signed-", dir="."))
        lines = []
        for ext in ("aab", "apks", "apk", "arm64-v8a.apk"):
            suffix = "-" if ext == "arm64-v8a.apk" else "."
            f = directory / f"server-launcher-0.0.1{suffix}{ext}"
            f.write_text(ext)
            lines.append(f"{hashlib.sha256(f.read_bytes()).hexdigest()}  {f.name}\n")
        (directory / "SHA256SUMS").write_text("".join(lines))
        return directory

    def test_plan_entry_point_for_published_rerun(self):
        self.git("tag", "-a", self.version, "-m", self.body)
        row = {"marker": self.marker, "draft": False, "tag_name": self.version}
        original = release.command

        def paged(*args):
            if args[0] == "gh":
                self.assertIn("--paginate", args)
                return "\n" + json.dumps(row) + "\n"
            return original(*args)

        with patch.object(release, "command", side_effect=paged), \
                patch("sys.argv", ["release.py", "plan"]), \
                patch.dict(os.environ, SOURCE_SHA=self.sha, PUSH_ID="42", GITHUB_OUTPUT="outputs"):
            release.main()
        self.assertEqual(Path("outputs").read_text(), "version=0.0.1\ncode=1\ndone=true\n")

    def test_publisher_compares_streamed_hashes_from_before_upload(self):
        directory = self.make_assets()
        with patch.object(Path, "read_bytes", side_effect=AssertionError("buffered entire file")):
            captured = release.assets(directory, self.version)
        package = directory / "server-launcher-0.0.1.apks"
        self.assertEqual(captured[package], hashlib.sha256(b"apks").hexdigest())
        package.write_bytes(b"changed during upload")
        self.assertNotEqual(captured[package], release.digest(package))

    def test_tamper_blocks_release_before_tag_write(self):
        directory = self.make_assets()
        (directory / "server-launcher-0.0.1.apk").write_text("tampered")
        with patch.object(release, "command") as cmd, self.assertRaises(SystemExit):
            release.publish(directory, self.version, self.sha, self.body, None, True, False)
        cmd.assert_not_called()

    def publish_fixture(self, *, tag_body=None, draft_body=None, resume=False, forbid_upload=False, **edit):
        directory = self.make_assets()
        body = self.body if tag_body is None else tag_body
        draft = {"draft": True, "id": 12, "tag_name": self.version,
                 "body": body if draft_body is None else draft_body}
        tag = {"sha": "f" * 40, "object": {"sha": self.sha, "type": "commit"},
               "message": body, "tag": self.version}
        calls = []

        def api(*args, data=None):
            self.assertEqual(args[0], "gh")
            calls.append((args, data))
            if resume:
                self.assertNotIn("POST", args)
            if args[1] == "release":
                self.assertFalse(forbid_upload, "edited draft reached the asset upload")
                self.assertEqual("--clobber" in args, resume)
                draft.update(edit)
                draft["assets"] = [{"name": f.name, "digest": "sha256:" + hashlib.sha256(f.read_bytes()).hexdigest()}
                                   for f in directory.iterdir()]
                return ""
            if args[2] == "--method" and args[3] == "PATCH":
                self.assertFalse(edit, "attempted to publish an edited draft")
                return json.dumps({**draft, "draft": False})
            if "/git/ref/" in args[2]:
                return tag["sha"]
            return json.dumps(tag if "/git/" in args[2] else draft)

        with patch.object(release, "command", side_effect=api), patch("builtins.print"):
            release.publish(directory, self.version, self.sha, body, draft if resume else None, False, resume)
        return calls, draft

    def test_retargeted_draft_aborts_before_publication(self):
        with self.assertRaisesRegex(SystemExit, "Draft changed"):
            self.publish_fixture(tag_name="0.0.2")

    def test_edited_notes_abort_before_publication(self):
        with self.assertRaisesRegex(SystemExit, "Draft changed"):
            self.publish_fixture(body=self.body + "unexpected edit")

    def test_resumed_draft_requires_the_canonical_display_notes_before_upload(self):
        oversize = self.body + "    1234567 fixture commit\n" * 5_000
        short_summary = self.marker + "\n\nSee CHANGELOG.md for the complete commit list.\n"
        self.assertGreaterEqual(len(oversize.encode()), 120_000)
        for tag_body, summary in ((self.body, self.body), (oversize, short_summary)):
            with self.subTest(oversize=tag_body == oversize):
                calls, draft = self.publish_fixture(tag_body=tag_body, draft_body=summary, resume=True)
                self.assertEqual(draft["body"], summary)
                self.assertEqual(json.loads(calls[-1][1]), {"draft": False, "make_latest": "false"})
                with self.assertRaisesRegex(SystemExit, "Draft release notes differ"):
                    self.publish_fixture(tag_body=tag_body, draft_body=summary + "unexpected prior edit",
                                         resume=True, forbid_upload=True)

    def test_draft_upload_and_publication(self):
        calls, draft = self.publish_fixture()
        self.assertEqual(json.loads(calls[0][1])["message"], self.body)
        self.assertEqual(json.loads(calls[1][1])["ref"], "refs/tags/0.0.1")
        self.assertEqual(calls[-1][0][3], "PATCH")
        self.assertEqual(json.loads(calls[-1][1]), {"draft": False, "make_latest": "false"})
        self.assertEqual(len(draft["assets"]), 6)


if __name__ == "__main__":
    unittest.main()
