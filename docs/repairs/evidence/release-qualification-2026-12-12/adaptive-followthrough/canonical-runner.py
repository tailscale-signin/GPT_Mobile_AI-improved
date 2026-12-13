import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

repo = Path(sys.argv[1]).resolve()
out = Path(sys.argv[2]).resolve()
out.mkdir(parents=True, exist_ok=True)
basis_path = Path('docs/repairs/evidence/release-qualification-2026-12-12/canonical-host.json')
basis_bytes = (repo / basis_path).read_bytes()
basis = json.loads(basis_bytes)
source_roots = ('.github/', 'app/', 'authentication/', 'caption-core/',
                'core-domain/', 'docs/architecture/', 'gateway/', 'gradle/',
                'local-gguf-runtime/', 'local-kokoro-runtime/', 'macrobenchmark/',
                'mcp/', 'scripts/')
tracked = subprocess.check_output(['git', 'ls-files', '-z'], cwd=repo).decode().split('\0')
additional = {p for p in tracked if p and p.startswith(source_roots) and (repo / p).is_file()}
additional.update({'AGENTS.md', 'RELEASE_NOTES.md', 'release-scope.json',
                   '.github/instructions/ai-engineering.md',
                   'docs/repairs/adaptive-intelligence-effort-2026-12-09.md'})
paths = sorted(set(basis['source_sha256']) | additional)

def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

before = {p: digest(repo / p) for p in paths}
overrides = {p: h for p, h in before.items() if basis['source_sha256'].get(p) != h}
env = dict(os.environ)
env['JVM_GRAPH_ASM'] = '/tmp/melo-dex-merge-evidence/dependencies/asm-9.9.1.jar'
env['JVM_GRAPH_KOTLIN_CLASSPATH'] = '/tmp/melo-dex-merge-evidence/dependencies'
started = datetime.datetime.now(datetime.timezone.utc).isoformat()
clock = time.monotonic()
head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=repo, text=True).strip()
tree = subprocess.check_output(['git', 'write-tree'], cwd=repo, text=True).strip()
with (out / 'canonical-host.raw.log').open('wb') as stream:
    result = subprocess.run(['bash', 'scripts/validate-local.sh', 'fast'], cwd=repo, env=env, stdout=stream, stderr=subprocess.STDOUT)
elapsed = round(time.monotonic() - clock, 3)
raw = (out / 'canonical-host.raw.log').read_bytes()
log = '\n'.join(line.rstrip() for line in raw.decode('utf-8', 'replace').splitlines()).rstrip() + '\n'
(out / 'canonical-host.log').write_text(log)
after = {p: digest(repo / p) if (repo / p).is_file() else None for p in paths}
mismatches = [p for p in paths if before[p] != after[p]]
matches = list(re.finditer(r'Ran (\d+) tests? in ([0-9.]+)s\n\n(OK(?: \([^\n]*\))?|FAILED[^\n]*)', log))
counts = None
if matches:
    last = matches[-1]
    summary = last.group(3)
    number = int(last.group(1))
    def number_field(key):
        found = re.search(r'\b' + key + r'=(\d+)', summary)
        return int(found.group(1)) if found else 0
    skipped = number_field('skipped')
    failures = number_field('failures')
    errors = number_field('errors')
    counts = {'run': number, 'passed': number - skipped - failures - errors, 'skipped': skipped, 'failures': failures, 'errors': errors}
receipt = {
    'schema': 'release-qualified-host-run-delta.v2',
    'scope': 'Fresh canonical host run after Adaptive preference restore, Research allocation, active-control and CI recovery integration. Not full Android, packaged DEX, native Windows, physical-device, live-provider or publication qualification.',
    'command': 'bash scripts/validate-local.sh fast',
    'started_utc': started,
    'elapsed_seconds': elapsed,
    'exit_code': result.returncode,
    'source_parent_commit': head,
    'staged_input_tree': tree,
    'source_manifest_basis': {'path': basis_path.as_posix(), 'sha256': hashlib.sha256(basis_bytes).hexdigest(), 'field': 'source_sha256'},
    'source_sha256_overrides': overrides,
    'new_source_paths': [p for p in paths if p not in basis['source_sha256']],
    'manifest_selection': 'Original canonical source manifest plus every tracked file under declared source roots and explicit release/instruction/acceptance inputs.',
    'source_roots': list(source_roots),
    'source_manifest_entries': len(before),
    'source_manifest_sha256': hashlib.sha256(json.dumps(before, sort_keys=True, separators=(',', ':')).encode()).hexdigest(),
    'source_mismatches': mismatches,
    'compiler_inputs': {k: env[k] for k in ('JVM_GRAPH_ASM', 'JVM_GRAPH_KOTLIN_CLASSPATH')},
    'compiler_dependencies_manifest_sha256': digest(Path('/tmp/melo-dex-merge-evidence/dependencies.json')),
    'test_counts': counts,
    'log_sha256': hashlib.sha256(raw).hexdigest(),
    'retained_log_sha256': digest(out / 'canonical-host.log'),
    'log_normalization': 'Trailing whitespace and terminal blank lines only; log_sha256 identifies original process output.',
    'log_scope': 'Synthetic CI/instrumentation, negative controls and retry fixture output in the canonical suite do not establish real Android, live-provider or publication execution.'
}
(out / 'canonical-host.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(json.dumps({k:receipt[k] for k in ('exit_code','elapsed_seconds','test_counts','source_manifest_entries','source_mismatches')}), flush=True)
sys.exit(result.returncode or bool(mismatches) or (0 if counts else 1))
