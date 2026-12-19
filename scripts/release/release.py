"""Plan and publish serialized Android releases from trusted default-branch jobs."""
import hashlib
import html
import json
import os
from pathlib import Path
import re
import subprocess
import sys

VERSION = re.compile(r"0\.0\.([1-9][0-9]{0,9})")
PUSH_MARKER = re.compile(r"<!-- server-launcher-android push=[1-9][0-9]* sha=([0-9a-f]{40}) -->")
REPO = "repos/{owner}/{repo}"


def command(*args, data=None):
    return subprocess.run(args, input=data, stdout=subprocess.PIPE, text=True,
                          encoding="utf-8", errors="replace", check=True).stdout


def post(path, **fields):
    return json.loads(command("gh", "api", REPO + path, "--method", "POST", "--input", "-",
                              data=json.dumps(fields)))


def releases():
    # Keep pagination on the server API, without parsing an arbitrarily long notes body.
    query = '.[] | {tag_name, draft, target_commitish, id, marker: ((.body // "") | split("\\n")[0])} | @json'
    lines = command("gh", "api", "--paginate", REPO + "/releases?per_page=100",
                    "--jq", query).splitlines()
    result = {}
    for line in lines:
        if not line.strip():
            continue
        row = json.loads(line)
        name = row["tag_name"]
        if VERSION.fullmatch(name):
            if name in result:
                raise SystemExit(f"Conflicting releases for {name}")
            result[name] = row
    return result


def tags():
    rows = command("git", "for-each-ref", "refs/tags/0.0.*",
                   "--format=%(refname:strip=2) %(objecttype) %(contents:subject)")
    result = {}
    for line in rows.split("\n"):
        name, _, details = line.partition(" ")
        if VERSION.fullmatch(name):
            result[name] = details
    return result


def resolve_commit(ref, error):
    try:
        return command("git", "rev-parse", "--verify", "--quiet", f"{ref}^{{commit}}").strip()
    except subprocess.CalledProcessError:
        raise SystemExit(error) from None


def previous_ancestor(sha, number, refs, published):
    resolve_commit(sha, "Pushed commit is unavailable to the release controller; "
                        "keep the exact commit reachable and re-run all jobs")
    for tag in sorted(published, key=lambda t: int(t[4:]), reverse=True):
        row = published[tag]
        if row["draft"] or int(tag[4:]) >= number:
            continue
        commit = resolve_commit(f"refs/tags/{tag}", f"Published tag {tag} is missing or "
                                "does not resolve to a commit; inspect the release and tag")
        marker = row["marker"] or ""
        if marker.startswith("<!-- server-launcher-android "):
            match = PUSH_MARKER.fullmatch(marker)
            if not match or match[1] != commit or refs.get(tag) != f"tag {marker}":
                raise SystemExit(f"Published tag {tag} does not match its recorded push; "
                                 "inspect the release and tag")
        try:
            command("git", "merge-base", "--is-ancestor", commit, sha)
        except subprocess.CalledProcessError as exc:
            if exc.returncode != 1:
                raise SystemExit(f"Cannot verify ancestry for published tag {tag}; "
                                 "inspect the source commit and tag") from None
        else:
            return tag
    return None


def plan(sha, push, refs, published):
    if not re.fullmatch("[0-9a-f]{40}", sha) or not re.fullmatch("[1-9][0-9]*", push):
        raise SystemExit("Invalid push identity")
    marker = f"<!-- server-launcher-android push={push} sha={sha} -->"
    matches = [name for name, details in refs.items() if details == f"tag {marker}"]
    if len(matches) > 1:
        raise SystemExit("Multiple tags for this push; inspect the release history")
    numbers = [int(name[4:]) for name in refs.keys() | published.keys()]
    number = int(matches[0][4:]) if matches else 1 + max(numbers, default=0)
    if number > 2_100_000_000:
        raise SystemExit("Android versionCode capacity exceeded")
    name = f"0.0.{number}"
    row = published.get(name)
    if matches and command("git", "rev-parse", f"refs/tags/{name}^{{commit}}").strip() != sha:
        raise SystemExit("Push marker no longer points to the expected commit")
    if row and row["marker"] != marker:
        raise SystemExit("Refusing to replace an unrelated release")
    if any(item["marker"] == marker and tag != name for tag, item in published.items()):
        raise SystemExit("Existing release has a missing or replaced tag")
    # A retry must keep the annotated tag's original notes even if history grew.
    previous = None if matches else previous_ancestor(sha, number, refs, published)
    return name, marker, previous


def notes(sha, branch, marker, previous, *, has_published=False):
    revision = f"refs/tags/{previous}..{sha}" if previous else sha
    history = command("git", "log", "--no-show-signature", "--format=%h %s", revision, "--")
    heading = (f"Changes since {previous}" if previous else
               "Full history (no published ancestor)" if has_published else "Initial release")
    lines = [marker, "", f"Branch: <code>{html.escape(branch)}</code> · Commit: `{sha}`",
             "", "## " + heading, ""]
    # Commit subjects are data, not Markdown or Actions workflow commands.
    lines.extend("    " + line for line in history.splitlines())
    if not history:
        lines.append("No additional commits compared with the previous release.")
    return "\n".join(lines) + "\n"


def digest(path):
    # Stream large AAB/APKS files instead of allocating each as one bytes object.
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def assets(directory, name):
    files = [directory / f"server-launcher-{name}.{ext}" for ext in ("aab", "apks", "apk")]
    files.append(directory / f"server-launcher-{name}-arm64-v8a.apk")
    checksums = directory / "SHA256SUMS"
    if any(f.is_symlink() or not f.is_file() or not f.stat().st_size for f in files + [checksums]):
        raise SystemExit("Missing or invalid signed assets")
    hashes = {f: digest(f) for f in files}
    expected = "".join(f"{value}  {f.name}\n" for f, value in hashes.items())
    hashes[checksums] = hashlib.sha256(expected.encode()).hexdigest()
    if digest(checksums) != hashes[checksums]:
        raise SystemExit("Signed asset checksums changed")
    return hashes


def check_tag(name, sha, marker):
    ref = command("gh", "api", REPO + f"/git/ref/tags/{name}", "--jq", ".object.sha").strip()
    tag = json.loads(command("gh", "api", REPO + f"/git/tags/{ref}"))
    if (tag["object"]["sha"] != sha or tag["object"]["type"] != "commit"
            or tag["message"].partition("\n")[0] != marker or tag["tag"] != name):
        raise SystemExit("Remote tag is not the intended annotated push commit")


def publish(directory, name, sha, body, row, latest, existing_tag):
    hashes = assets(directory, name)
    changelog = directory / "CHANGELOG.md"
    if changelog.exists() or changelog.is_symlink():
        raise SystemExit("Unexpected file in signing artifact")
    changelog.write_text(body, encoding="utf-8")
    if not existing_tag:
        tag = post("/git/tags", tag=name, message=body, object=sha, type="commit")
        post("/git/refs", ref=f"refs/tags/{name}", sha=tag["sha"])
    marker = body.partition("\n")[0]
    check_tag(name, sha, marker)
    retry = row is not None
    summary = body if len(body.encode()) < 120_000 else (
        marker + "\n\nSee CHANGELOG.md for the complete commit list.\n")
    if not row:
        row = post("/releases", tag_name=name, target_commitish=sha,
                   name=f"Server Launcher Android {name}", draft=True, body=summary)
    endpoint = REPO + f'/releases/{row["id"]}'
    draft = json.loads(command("gh", "api", endpoint))
    draft_body = draft.get("body")
    if (not draft["draft"] or draft["tag_name"] != name or not isinstance(draft_body, str)
            or draft_body.partition("\n")[0] != marker):
        raise SystemExit("Only this push's own unpublished draft can be resumed")
    if draft_body != summary:
        raise SystemExit("Draft release notes differ from the original tag; restore the canonical notes before retrying")
    hashes[changelog] = digest(changelog)
    command("gh", "release", "upload", name, *hashes, *(["--clobber"] if retry else []))
    # A draft can be edited independently of its Git tag while assets upload.
    before = draft
    draft = json.loads(command("gh", "api", endpoint))
    identity = ("id", "draft", "tag_name", "target_commitish", "name", "body", "prerelease")
    if any(draft.get(key) != before.get(key) for key in identity):
        raise SystemExit("Draft changed during upload; refusing publication")
    expected = {f.name: "sha256:" + value for f, value in hashes.items()}
    if {f["name"]: f["digest"] for f in draft["assets"]} != expected:
        raise SystemExit("Release asset verification failed; leaving the release unpublished")
    check_tag(name, sha, marker)
    result = json.loads(command("gh", "api", "--method", "PATCH", endpoint,
                                "--input", "-", data=json.dumps({
                                    "draft": False, "make_latest": str(latest).lower()})))
    if result["draft"] or result["tag_name"] != name:
        raise SystemExit("GitHub did not confirm the publication")
    print("Published " + name + " at " + sha)


def main():
    sha, push = os.environ["SOURCE_SHA"], os.environ["PUSH_ID"]
    refs, published = tags(), releases()
    name, marker, previous = plan(sha, push, refs, published)
    row = published.get(name)
    done = row is not None and not row["draft"]
    if sys.argv[1:] == ["plan"]:
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print(f"version={name}\ncode={name[4:]}\ndone={str(done).lower()}", file=output)
    elif len(sys.argv) == 3 and sys.argv[1] == "publish":
        if name != os.environ["RELEASE_VERSION"]:
            raise SystemExit("Release allocation changed; re-run all jobs")
        if not done:
            branch = os.environ["SOURCE_BRANCH"]
            if name in refs:
                # Preserve the exact annotated message, not a formatted ref listing.
                body = command("git", "cat-file", "tag", f"refs/tags/{name}").partition("\n\n")[2]
            else:
                body = notes(sha, branch, marker, previous,
                             has_published=any(not r["draft"] for r in published.values()))
            newer = any(int(t[4:]) > int(name[4:]) and not r["draft"] for t, r in published.items())
            publish(Path(sys.argv[2]), name, sha, body, row,
                    not newer and branch == os.environ["DEFAULT_BRANCH"], name in refs)
    else:
        raise SystemExit("Usage: release.py plan | publish DIRECTORY")


if __name__ == "__main__":
    main()
