#!/usr/bin/env python3
"""Execute the combined acquisition/cache/search owners with the shared whole-owner JVM harness.

The acquisition suite uses the same production crawler storage, HTTP cache policy,
resource pool and controller types as the managed crawler suite. Its selected tests
exercise callback readers, immutable captures, resume, permissions and page admission.
Android transport, resolver wiring and actual model execution remain outside this
host fixture. Both entrypoint and shared compiler source hashes are retained.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--dependencies', type=Path, required=True)
    args = parser.parse_args()
    runner = Path(__file__).with_name('crawler_intelligence_host.py').resolve()
    sources = {str(path): digest(path.read_bytes()) for path in (Path(__file__).resolve(), runner)}
    command = [sys.executable, str(runner), '--repo', str(args.repo.resolve()), '--out', str(args.out.resolve()),
               '--dependencies', str(args.dependencies.resolve()), '--suite', 'acquisition']
    completed = subprocess.run(command)
    changed = [path for path, expected in sources.items() if digest(Path(path).read_bytes()) != expected]
    receipt_path = args.out.resolve() / 'receipt.json'
    if receipt_path.exists():
        receipt = json.loads(receipt_path.read_text())
        receipt['entrypoint_scope'] = __doc__
        receipt['entrypoint_sources'] = sources
        receipt['entrypoint_command'] = command
        receipt['entrypoint_changed_during_execution'] = changed
        receipt_path.write_text(json.dumps(receipt, indent=2) + '\n')
    if changed:
        raise SystemExit('Host harness source changed during execution: ' + ', '.join(changed))
    return completed.returncode


if __name__ == '__main__':
    raise SystemExit(main())
