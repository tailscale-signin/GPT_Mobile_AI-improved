"""Create the download catalog from signed, verified modular APKs."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

from build import MODULES


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def catalog(directory, expected_cert, apksigner):
    if not re.fullmatch(r"[0-9a-f]{64}", expected_cert):
        raise ValueError("Expected release certificate SHA-256 required")
    source = json.loads((directory / "catalog.json").read_text())
    modules = {}
    for module in MODULES:
        apk = directory / (module + ".apk")
        report = subprocess.check_output([apksigner, "verify", "--print-certs", apk], text=True)
        certs = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)", report)
        if [cert.lower() for cert in certs] != [expected_cert]:
            raise ValueError("Unexpected signer for " + module)
        if module != "base":
            modules[module] = {"bytes": apk.stat().st_size, "sha256": sha256(apk)}
    return {"schema": 1, "package": source["package"], "version": source["version"], "modules": modules}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--cert", required=True)
    parser.add_argument("--apksigner", default="apksigner")
    args = parser.parse_args()
    result = catalog(args.directory, args.cert, args.apksigner)
    (args.directory / "catalog.json").write_text(json.dumps(result, indent=2) + "\n")
