"""Restore exact host fixture bytes into an isolated, explicitly selected directory."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('output_directory', type=Path)
args = parser.parse_args()
root = args.output_directory.resolve()
archive = json.loads(Path(__file__).with_name('host-boundary-sources.json').read_text())
if root == Path(__file__).resolve().parent or root in Path(__file__).resolve().parents:
    raise SystemExit('Choose a separate harness output directory, outside this evidence tree.')
for row in archive['sources']:
    relative = PurePosixPath(row['file'])
    if relative.is_absolute() or '..' in relative.parts:
        raise SystemExit('Invalid source filename')
    target = root.joinpath(*relative.parts)
    if not target.resolve().is_relative_to(root):
        raise SystemExit('Source filename escapes output directory')
    payload = row['content'].encode('utf-8')
    if hashlib.sha256(payload).hexdigest() != row['sha256']:
        raise SystemExit('Source digest mismatch')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(payload)
print(f"Restored {len(archive['sources'])} exact host source inputs.")
