"""Extract owned Android native libraries from resolved AARs without executing them."""
import argparse
import fnmatch
import hashlib
import json
from pathlib import Path
import re
from zipfile import ZipFile, is_zipfile

SKIP = ("libQnnDsp*", "libmediapipe_tasks_textgenai_jni*")
ENTRY = re.compile(r"jni/([A-Za-z0-9_-]+)/([A-Za-z0-9_.+-]+\.so)")


def owner(name, rules):
    owners = [module for module, patterns in rules.items()
              if any(fnmatch.fnmatchcase(name, pattern) for pattern in patterns)]
    if len(owners) > 1:
        raise ValueError(f"Ambiguous native library: {name}")
    return owners[0] if owners else None


def extract(module, output, rules, archives):
    if module not in rules:
        raise ValueError(f"Unknown module {module}")
    seen = {}
    for archive in archives:
        if not is_zipfile(archive):
            continue
        with ZipFile(archive) as source:
            for entry in source.infolist():
                match = ENTRY.fullmatch(entry.filename)
                if not match:
                    continue
                abi, name = match.groups()
                if abi not in ("arm64-v8a", "x86_64") or any(fnmatch.fnmatchcase(name, p) for p in SKIP):
                    continue
                if owner(name, rules) != module:
                    continue
                data = source.read(entry)
                digest = hashlib.sha256(data).digest()
                key = (abi, name)
                if key in seen:
                    if seen[key] != digest:
                        raise ValueError(f"Conflicting native library: {abi}/{name}")
                    continue
                seen[key] = digest
                target = Path(output) / abi / name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(data)
    if not seen:
        raise ValueError(f"No native payload resolved for {module}")
    return len(seen)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("module")
    parser.add_argument("output")
    parser.add_argument("rules")
    parser.add_argument("archives", nargs="+")
    args = parser.parse_args()
    print(extract(args.module, args.output, json.loads(Path(args.rules).read_text()), args.archives))
