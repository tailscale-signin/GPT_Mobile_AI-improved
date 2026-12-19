"""Stage and recheck only Android package bytes across the release runner boundary."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

from release_evidence import artifact_inventory, immutable_sha

APKS = tuple('app-' + abi + '-release-unsigned.apk' for abi in ('arm64-v8a', 'universal', 'x86_64'))
BUNDLE = 'app-release.aab'
NAMES = (*APKS, BUNDLE)


def identity(directory, source, run_id):
    immutable_sha(source)
    if not re.fullmatch('[1-9][0-9]{0,19}', run_id):
        raise ValueError('An exact workflow run is required')
    if directory.is_symlink() or {p.name for p in directory.iterdir()} != set(NAMES):
        raise ValueError('The expected unsigned APK set and bundle are required')
    paths = [directory / name for name in NAMES]
    if any(p.is_symlink() or not p.is_file() or not 0 < p.stat().st_size <= 1024**3 for p in paths):
        raise ValueError('Invalid Android signing input')
    data = {'schema': 1, 'source': source, 'run': run_id, 'artifacts': artifact_inventory(paths)}
    return hashlib.sha256(json.dumps(data, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def stage(outputs, directory, source, run_id):
    directory.mkdir(mode=0o700, parents=True, exist_ok=False)
    for name in NAMES:
        src = outputs / ('bundle' if name == BUNDLE else 'apk') / 'release' / name
        if src.is_symlink() or not src.is_file():
            raise ValueError('Missing unsigned Android package')
        shutil.copyfile(src, directory / name)
    return identity(directory, source, run_id)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=['stage', 'verify'])
    parser.add_argument('directory', type=Path)
    parser.add_argument('source')
    parser.add_argument('run_id')
    parser.add_argument('--expected')
    args = parser.parse_args()
    if args.operation == 'stage':
        print(stage(Path('app/build/outputs'), args.directory, args.source, args.run_id))
    elif not args.expected or identity(args.directory, args.source, args.run_id) != args.expected:
        raise SystemExit('Unsigned package inventory does not match the selected workflow run and commit')


if __name__ == '__main__':
    main()
