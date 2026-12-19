#!/usr/bin/env python3
"""Reproduce the recorded caption scope, adding its current capture-cause dependencies.

The tracked host runner owns its source slices, native boundaries and SHA receipt.
This wrapper only supplies three whole-source dependencies missing from that runner.
"""
import argparse
import os
from pathlib import Path
import subprocess


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--repository', type=Path, required=True)
parser.add_argument('--dependencies', type=Path, required=True)
parser.add_argument('--out', type=Path, required=True)
args = parser.parse_args()
root, out = args.repository.resolve(), args.out.resolve()
out.mkdir(parents=True, exist_ok=True)
runner = (root / 'scripts/validation/pocket_caption_sync_host.py').read_text()
before = "production=['PocketCaptionTiming'"
after = "production=['VoiceCaptureFailure','VoiceCaptureRecovery','VoiceMicrophoneLease','PocketCaptionTiming'"
if runner.count(before) != 1:
    raise SystemExit('The tracked caption host declaration changed; review this dependency adapter')
generated = out / 'pocket_host.py'
generated.write_text(runner.replace(before, after))
env = dict(os.environ, POCKET_HOST_REPOSITORY=str(root),
           POCKET_HOST_TOOLS=str(args.dependencies.resolve()), POCKET_HOST_WORKSPACE=str(out))
raise SystemExit(subprocess.call([
    'python3', str(generated), 'PocketCaptionVoicePhraseEngineTest', 'PocketCaptionAvailabilityTest'
], cwd=root, env=env))
