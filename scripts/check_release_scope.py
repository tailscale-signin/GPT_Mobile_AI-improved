#!/usr/bin/env python3
"""Validate an explicit scoped release; missing/full manifests retain full-v2 qualification."""
import argparse
import json
import os
import re
import subprocess
from pathlib import Path

DISCLOSURE = "Unified Reliability v2 is not complete"


def feature_paths(manifest):
    """Group reviewed basenames without granting permission to future files in the same directory."""
    features = manifest.get("featurePaths", {})
    if not isinstance(features, dict):
        raise ValueError("Expected a map of feature directories")
    for folder, names in features.items():
        if (not isinstance(folder, str) or len(folder.split("/")) < 2
                or any(not part or part in (".", "..") for part in folder.split("/"))
                or not isinstance(names, list) or not names):
            raise ValueError("Invalid feature directory")
        for name in names:
            if (not isinstance(name, str) or not name.strip() or name in (".", "..")
                    or any(c in folder + name for c in ("*", "?", chr(92), chr(0))) or "/" in name):
                raise ValueError("Feature scopes require exact filenames")
            yield folder + "/" + name


def validate(root, manifest, changed, *, read_text=None):
    if read_text is None:
        def read_text(path):
            return (root / path).read_text()
    build = read_text('app/build.gradle.kts')
    version = re.search(r'versionName = "([^" ]+)"', build).group(1)
    code = int(re.search(r"versionCode = (\d+)", build).group(1))
    if manifest.get("version") != version or manifest.get("versionCode") != code:
        raise ValueError("Release scope must match both the version name and code")
    mode = manifest.get("qualification")
    if mode not in {"scoped", "full"}:
        raise ValueError("Unknown release qualification")
    if mode == "full":
        return mode
    if not re.fullmatch(r"[a-f0-9]{40}", manifest.get("baseCommit", "")):
        raise ValueError("Scope requires an exact base commit")
    for field in ("changes", "limitations", "requiredWorkflows", "allowedPaths"):
        values = manifest.get(field)
        if not isinstance(values, list) or not values or not all(isinstance(v, str) and v.strip() for v in values):
            raise ValueError(f"Scope requires nonempty {field}")
    allowed = manifest["allowedPaths"]
    if any(p in {"", "/", "*", "**"} or p.startswith("/") or ".." in p.split("/") for p in allowed):
        raise ValueError("Scope paths must be bounded repository paths")
    exact = set(allowed).union(feature_paths(manifest))
    directories = tuple(path for path in allowed if path.endswith("/"))
    outside = [path for path in changed if path not in exact and not path.startswith(directories)]
    if outside:
        raise ValueError("Changes outside release scope: " + ", ".join(json.dumps(path, ensure_ascii=False) for path in outside))
    notes = read_text('RELEASE_NOTES.md')
    if DISCLOSURE not in notes or version not in notes:
        raise ValueError("Scoped release notes must identify this version and disclose incomplete v2 qualification")
    if any(limitation not in notes for limitation in manifest["limitations"]):
        raise ValueError("Release notes must disclose every scoped limitation")
    return mode


def changed_paths(root, base, target='HEAD'):
    if not isinstance(base, str) or not re.fullmatch(r'[a-f0-9]{40}', base):
        raise ValueError('Scope requires an exact base commit')
    subprocess.run(['git', 'merge-base', '--is-ancestor', base, 'HEAD'], cwd=root, check=True)
    # Both names of a rename are release changes, including names requiring Git quoting.
    output = subprocess.check_output(['git', 'diff', '--no-renames', '--name-only', '-z', base, target, '--'], cwd=root)
    return [os.fsdecode(path) for path in output.split(b'\0') if path]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    candidate = parser.add_mutually_exclusive_group()
    candidate.add_argument('--commit', help='Verify the checked-out release commit using its recorded files')
    candidate.add_argument('--staged', action='store_true', help='Verify the exact tree staged for the next commit')
    args = parser.parse_args()
    root = Path.cwd()
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    if args.commit is not None and head != args.commit:
        raise SystemExit('Checkout does not match the release candidate')
    target = subprocess.check_output(['git', 'write-tree'], cwd=root, text=True).strip() if args.staged else head
    def read_text(path):
        return subprocess.check_output(['git', 'show', target + ':' + path], cwd=root).decode('utf-8')

    if not subprocess.check_output(['git', 'ls-tree', target, '--', 'release-scope.json'], cwd=root):
        print('full')
        return
    manifest = json.loads(read_text('release-scope.json'))
    changed = changed_paths(root, manifest.get('baseCommit'), target) if manifest.get('qualification') == 'scoped' else []
    print(validate(root, manifest, changed, read_text=read_text))
    if os.getenv("GITHUB_STEP_SUMMARY") and manifest.get("featurePaths"):
        grouped = set(feature_paths(manifest))
        areas = {}
        for path in changed:
            area = path.rpartition("/")[0] if path in grouped else "Explicit exceptions"
            areas[area] = areas.get(area, 0) + 1
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write("### Release review by folder\n\n")
            for folder, count in sorted(areas.items(), key=lambda entry: -entry[1]):
                label = re.sub(r"[^a-zA-Z0-9_./ -]", "_", folder)
                summary.write(f"- `{label}` ({count} changed files)\n")


if __name__ == '__main__':
    main()
