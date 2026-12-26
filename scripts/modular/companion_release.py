"""Resolve signed Marketplace packages and bind device evidence to exact release assets."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

from release_catalog import sha256, verify_apk_signer
from payload_identity import identity

ROOT = Path(__file__).resolve().parents[2]
SLUGS = {"local": "local", "voice": "voice", "memory": "memory",
         "images": "image", "documents": "document", "maps": "maps"}


def spec(name):
    slug = SLUGS[name] + "-plugin"
    source = (ROOT / slug / "build.gradle.kts").read_text()
    package, = re.findall(r'\bapplicationId = "([a-z0-9.]+)"', source)
    version, = re.findall(r'\bversionName = "(\d+\.\d+\.\d+)"', source)
    code, = re.findall(r'\bversionCode = (\d+)\b', source)
    return slug, package, version, code


def output(*args):
    return subprocess.check_output(args, text=True)


def verify_package(path, name, expected_cert, tools):
    slug, package, version, code = spec(name)
    if not re.fullmatch("[0-9a-f]{64}", expected_cert):
        raise ValueError("A release certificate pin is required")
    verify_apk_signer(tools / "apksigner", path, expected_cert)
    first = output(tools / "aapt2", "dump", "badging", path).splitlines()[0]
    if (not first.startswith(f"package: name='{package}' versionCode='{code}' versionName='{version}'")
            or " split='" in first):
        raise ValueError("Wrong companion identity for " + slug)


def resolve(directory, expected_cert, tools, expected=None):
    hashes = {}
    for name in SLUGS:
        slug, _, version, _ = spec(name)
        tag = f"{slug}-v{version}"
        file = slug + ".apk"
        info = json.loads(output("gh", "api", "repos/{owner}/{repo}/releases/tags/" + tag))
        if info.get("draft", True) or info.get("prerelease", True) or info.get("tag_name") != tag:
            raise ValueError("Companion is not a public release: " + slug)
        asset, = [a for a in info["assets"] if a["name"] == file and a["state"] == "uploaded"]
        if not 0 < asset["size"] <= 2 * 1024 ** 3:
            raise ValueError("Out of bounds APK size")
        path = directory / file
        subprocess.run(["gh", "release", "download", tag, "--pattern", file, "--dir", directory], check=True)
        hashes[name] = sha256(path)
        if path.stat().st_size != asset["size"] or "sha256:" + hashes[name] != asset.get("digest"):
            raise ValueError("Release digest mismatch: " + slug)
        verify_package(path, name, expected_cert, tools)
    if expected is not None and hashes != expected:
        raise ValueError("Marketplace packages changed after device qualification")
    return hashes


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--prepare", type=Path, help="Empty output directory for the device workflow")
    mode.add_argument("--recheck", type=Path, help="Qualified device outcomes from this commit")
    mode.add_argument("--identity", type=Path, help="Hash executable payloads without signature metadata")
    args = parser.parse_args()
    if args.identity:
        print(json.dumps(identity(args.identity, [slug + "-plugin" for slug in SLUGS.values()]), sort_keys=True))
        raise SystemExit(0)
    cert = os.environ["EXPECTED_CERT_SHA256"]
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools/37.0.0"
    if args.prepare:
        args.prepare.mkdir(parents=True, exist_ok=False)
        result = resolve(args.prepare, cert, tools)
        (args.prepare / "digests.json").write_text(json.dumps(result))
    else:
        verified = json.loads(args.recheck.read_text())["companions"]
        if not isinstance(verified, dict) or set(verified) != set(SLUGS):
            parser.error("All six companion identities are required")
        with tempfile.TemporaryDirectory() as temp:
            resolve(Path(temp), cert, tools, verified)
