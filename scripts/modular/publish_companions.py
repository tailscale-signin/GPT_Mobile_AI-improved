"""Publish changed independently qualified APKs bound to one signed Android release."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

from companion_release import SLUGS, spec, verify_package
from companion_payload import validate
from payload_identity import identity
from release_catalog import sha256
from check_release_trigger import version_identity

RUNS = {
    "Independent runtime companions": ("runtime-companions", ("local", "voice", "memory")),
    "Image companion qualification": ("image-companion", ("image",)),
    "Document companion qualification": ("document-companion", ("document",)),
    "Maps companion qualification": ("maps-companion", ("maps",)),
}
QUALIFIED = Path("build/qualified")
SIGNED = Path("build/signed")
API = "repos/{owner}/{repo}/"


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def api(path):
    return json.loads(output("gh", "api", API + path))


def publication_plan(scope, previous, before_source):
    if "companionPublication" not in scope:
        return ()
    request = scope["companionPublication"]
    if not isinstance(request, dict) or set(request) != set(SLUGS.values()):
        raise ValueError("A companion publication requires all six independent versions")
    if not set(RUNS).issubset(scope["requiredWorkflows"]):
        raise ValueError("All companion builds must be required for this release")
    planned = []
    previous_request = previous.get("companionPublication", {})
    for name, short in SLUGS.items():
        slug, _, version, code = spec(name)
        if version != request[short]:
            raise ValueError("Companion publication version mismatch for " + slug)
        old_version, old_code = version_identity(before_source(slug + "/build.gradle.kts"))
        # Carry forward a previously reviewed artifact only when both its release
        # identity and the manifest entry are unchanged. Reject code-only edits.
        if previous_request.get(short) == version:
            if (old_version, old_code) != (version, int(code)):
                raise ValueError("Companion identity changed without a new request for " + slug)
            continue
        if tuple(map(int, version.split("."))) <= tuple(map(int, old_version.split("."))) or int(code) <= old_code:
            raise ValueError("Companion version and code must advance for " + slug)
        planned.append(short)
    return tuple(planned)


def requested(scope, previous, before_source):
    return bool(publication_plan(scope, previous, before_source))


def checked_run(receipt, name, sha):
    if receipt.get("sourceSha") != sha or receipt.get("status") != "PASSED" or name not in receipt["requiredWorkflows"]:
        raise ValueError("Unqualified Android release checks")
    row, = [item for item in receipt["workflows"] if item["name"] == name]
    run_id = row["runId"]
    if (type(run_id) is not int or run_id <= 0 or row["headSha"] != sha
            or row["status"] != "completed" or row["conclusion"] != "success"):
        raise ValueError("Missing successful main evidence for " + name)
    run = api(f"actions/runs/{run_id}")
    expected = dict(id=run_id, head_sha=sha, head_branch="main", event="push", run_attempt=row["attempt"],
                    name=name, path=f".github/workflows/{RUNS[name][0]}.yml", status="completed", conclusion="success")
    if any(run.get(key) != value for key, value in expected.items()):
        raise ValueError("Wrong run or changed attempt for " + name)
    return run_id


def extract(archive, artifact, target):
    if artifact.get("expired") is not False or artifact["size_in_bytes"] != archive.stat().st_size or (
            artifact.get("digest") != "sha256:" + sha256(archive)):
        raise ValueError("Untrusted Marketplace build archive")
    with ZipFile(archive) as package:
        entry, = package.infolist()
        if not entry.filename.endswith(".apk") or not 0 < entry.file_size < 2**31:
            raise ValueError("Expected exactly one APK in the companion artifact")
        with package.open(entry) as source, target.open("xb") as destination:
            shutil.copyfileobj(source, destination)


def fetch(receipt, sha, planned):
    QUALIFIED.mkdir(parents=True)
    archive = QUALIFIED / "artifact.zip"
    for name, (_, companions) in RUNS.items():
        companions = [short for short in companions if short in planned]
        if not companions:
            continue
        run_id = checked_run(receipt, name, sha)
        items = api(f"actions/runs/{run_id}/artifacts?per_page=100")
        if len(items["artifacts"]) != items["total_count"]:
            raise ValueError("Incomplete companion artifact inventory")
        for short in companions:
            item, = [a for a in items["artifacts"] if a["name"] == f"unsigned-{short}-companion"]
            if type(item["id"]) is not int or not 0 < item["size_in_bytes"] < 2**31:
                raise ValueError("Invalid companion artifact")
            with archive.open("xb") as raw:
                subprocess.run(["gh", "api", API + f"actions/artifacts/{item['id']}/zip"], stdout=raw, check=True)
            extract(archive, item, QUALIFIED / f"{short}-plugin.apk")
            archive.unlink()


def checked_assets(release, tag, sha, paths):
    expected = {p.name: (p.stat().st_size, "sha256:" + sha256(p)) for p in paths}
    assets = {asset["name"]: (asset["size"], asset.get("digest"))
              for asset in release["assets"] if asset["state"] == "uploaded"}
    if (release["tag_name"] != tag or release["target_commitish"] != sha or release["prerelease"]
            or assets != expected or len(release["assets"]) != len(expected)):
        raise ValueError("Release identity or uploaded bytes differ for " + tag)


def release_id(tag):
    # Include drafts. A failed lookup must never be interpreted as an unused tag.
    ids = output("gh", "api", "--paginate", API + "releases?per_page=100", "--jq",
                 f'.[] | select(.tag_name == "{tag}") | .id')
    if ids and not re.fullmatch("[1-9][0-9]*", ids):
        raise ValueError("Ambiguous companion release")
    return ids


def publish(sha, cert, tools, planned=tuple(SLUGS.values())):
    slugs = [short + "-plugin" for short in planned]
    if identity(QUALIFIED, slugs) != identity(SIGNED, slugs):
        raise ValueError("Companion payload changed during signing")
    releases = {}
    for name, short in SLUGS.items():
        if short not in planned:
            continue
        slug, _, version, _ = spec(name)
        apk = SIGNED / (slug + ".apk")
        verify_package(apk, name, cert, tools)
        if short in ("local", "voice", "memory"):
            validate(short, apk)
        sums = SIGNED / (slug + ".sha256")
        sums.write_text(f"{sha256(apk)}  {apk.name}\n")
        releases[f"{slug}-v{version}"] = (apk, sums)

    # Verify all planned drafts before making any new tag public. A retry can only
    # reconcile the same release ID, target commit and signed bytes.
    ids = {}
    for tag, paths in releases.items():
        existing = release_id(tag)
        if not existing:
            if output("git", "tag", "--list", tag):
                raise ValueError("An orphan tag already exists for " + tag)
            subprocess.run(["gh", "release", "create", tag, *paths, "--draft", "--target", sha,
                            "--title", "Nexus AI " + tag, "--notes", "Signed Marketplace companion for Nexus AI."],
                           check=False)
            existing = release_id(tag)
            if not existing:
                raise ValueError("No confirmed draft for " + tag)
        checked_assets(api("releases/" + existing), tag, sha, paths)
        ids[tag] = existing

    receipt = {}
    for tag, paths in releases.items():
        route = "releases/" + ids[tag]
        release = api(route)
        checked_assets(release, tag, sha, paths)
        if release["draft"]:
            subprocess.run(["gh", "api", "--method", "PATCH", API + route, "--field", "draft=false",
                            "--raw-field", "make_latest=false", "--silent"], check=False)
        final = api(route)
        checked_assets(final, tag, sha, paths)
        if final["draft"] or api("git/ref/tags/" + tag)["object"]["sha"] != sha:
            raise ValueError("Companion publication was not confirmed for " + tag)
        receipt[tag] = {"id": final["id"], "url": final["html_url"], "sha256": sha256(paths[0])}
        print("Verified", final["html_url"])
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("intent", "fetch", "publish"))
    action = parser.parse_args().action
    sha, before = os.environ["GITHUB_SHA"], os.environ["PUSH_BEFORE_SHA"]
    if (os.environ["GITHUB_EVENT_NAME"] != "push" or os.environ["GITHUB_REF"] != "refs/heads/main"
            or not re.fullmatch("[a-f0-9]{40}", before) or output("git", "rev-parse", "HEAD") != sha):
        raise ValueError("Companions require the reviewed main push")

    def previous(path):
        return output("git", "show", before + ":" + path)

    scope = json.loads(Path("release-scope.json").read_text())
    planned = publication_plan(scope, json.loads(previous("release-scope.json")), previous)
    if action == "intent":
        with Path(os.environ["GITHUB_OUTPUT"]).open("a") as result:
            result.write(f"publish={str(bool(planned)).lower()}\n")
        return
    tag = "v" + scope["version"]
    if not planned or api("releases/latest")["tag_name"] != tag or api("git/ref/tags/" + tag)["object"]["sha"] != sha:
        raise ValueError("Signed Android release on the requested commit is required")
    if action == "fetch":
        fetch(json.loads(Path("build/host-receipt/release-checks.json").read_text()), sha, planned)
        return
    proofs = publish(sha, os.environ["EXPECTED_CERT_SHA256"], Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0", planned)
    if api("releases/latest")["tag_name"] != tag:
        raise ValueError("The stable Android release is no longer Latest")
    Path("build/companion-publication.json").write_text(json.dumps({"source": sha, "releases": proofs}, indent=2))


if __name__ == "__main__":
    main()
