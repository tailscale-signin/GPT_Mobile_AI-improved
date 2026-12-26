"""Hash uncompressed APK entries, excluding signing metadata and ZIP layout."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from zipfile import ZipFile

from build import MODULES

SIGNATURE = re.compile(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))", re.I)


def identity(directory, modules=MODULES):
    result = {}
    for module in modules:
        digest = hashlib.sha256()
        with ZipFile(directory / (module + ".apk")) as apk:
            names = apk.namelist()
            if len(names) != len(set(names)):
                raise ValueError("Duplicate APK entry")
            for name in sorted(names):
                if SIGNATURE.fullmatch(name):
                    continue
                data_hash = hashlib.sha256()
                with apk.open(name) as entry:
                    for chunk in iter(lambda: entry.read(1024 * 1024), b""):
                        data_hash.update(chunk)
                digest.update(name.encode("utf-8") + b"\0" + data_hash.digest())
        result[module] = digest.hexdigest()
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    print(json.dumps(identity(args.directory), sort_keys=True))
