"""Read-only delta ktlint and hash-based coverage of the current complete PR."""
import datetime
import hashlib
import json
from pathlib import Path
import subprocess
import time


ROOT = Path('/workspace/scratch/4247bb0f2d63/repo')
OUT = Path(__file__).resolve().parent
PRIOR = OUT.parent / 'full-pr-lint'
BASE = '6435462ac6f306d63b720205a9f2aafc33de1e4d'
PREVIOUS = 'c8b891c14eda2cc9c920ba43858f9ee30d5300ba'
HEAD = 'c9b89f26e8433ec511984ea8e75ff2e5fc432ebd'
JAR = Path('/workspace/scratch/d3f8f6a481d5/ktlint-1.3.1.jar')
PIN = 'a9f923be58fbd32670a17f0b729b1df804af882fa57402165741cb26e5440ca1'


def sha(value):
    return hashlib.sha256(value).hexdigest()


def git(*arguments):
    return subprocess.check_output(['git', *arguments], cwd=ROOT)


def kotlin_paths(before, after):
    return [path for path in git('diff', '--name-only', '--diff-filter=ACMR', '-z', before, after).decode().split('\0') if path.endswith(('.kt', '.kts'))]


def format_job(workflow):
    return workflow.split('\n  format:\n', 1)[1].split('\n  required_verification:', 1)[0]


def stamp():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


prior = json.loads((PRIOR / 'receipt.json').read_text())
prior_hashes = json.loads((PRIOR / 'source-hashes.json').read_text())
prior_files = (PRIOR / 'files.txt').read_text().splitlines()
assert prior['status'] == 'PASSED' and prior['exit_code'] == 0 and prior['inputs_unchanged']
assert prior['source_head'] == PREVIOUS and prior['base'] == BASE and prior['merge_base'] == BASE
assert prior['merge_base_evidence']['merge_base'] == BASE and prior['merge_base_evidence']['behind_by'] == 0
assert all(batch['exit_code'] == 0 for batch in prior['batches'])
for filename, expected in (
    ('source-hashes.json', prior['source_hash_manifest_sha256']),
    ('files.txt', prior['file_list_sha256']),
    ('ktlint.log', prior['log_sha256']),
    ('run.py', prior['runner_sha256']),
):
    assert sha((PRIOR / filename).read_bytes()) == expected, f'Prior evidence changed: {filename}'
assert len(prior_files) == prior['file_count'] == len(prior_hashes) == 3081
assert set(prior_files) == set(prior_hashes)
assert prior_files == kotlin_paths(BASE, PREVIOUS)

# The checkout is shallow. Prior authenticated comparison proves BASE is an
# ancestor of PREVIOUS; local ancestry proves PREVIOUS is an ancestor of HEAD.
# Therefore BASE is also the merge base of BASE and HEAD, making the two-dot
# inventory identical to the canonical three-dot selector at this exact head.
ancestor = subprocess.run(['git', 'merge-base', '--is-ancestor', PREVIOUS, HEAD], cwd=ROOT, capture_output=True)
assert ancestor.returncode == 0
merge_base = subprocess.run(['git', 'merge-base', BASE, HEAD], cwd=ROOT, capture_output=True)
assert merge_base.returncode in (0, 1)
if merge_base.returncode == 0:
    assert merge_base.stdout.decode().strip() == BASE

paths = kotlin_paths(BASE, HEAD)
delta = kotlin_paths(PREVIOUS, HEAD)
hashes = {path: sha((ROOT / path).read_bytes()) for path in paths}
delta_hashes = {path: sha((ROOT / path).read_bytes()) for path in delta}
tracked = git('ls-tree', '-r', '--name-only', HEAD).decode().splitlines()
config_paths = [path for path in tracked if Path(path).name == '.editorconfig']
config_hashes = {path: sha((ROOT / path).read_bytes()) for path in config_paths}
assert config_hashes == prior['format_config_sha256'], 'Formatting configuration changed; reuse is invalid'
assert not any((parent / '.editorconfig').exists() for parent in ROOT.parents), 'Additional inherited formatting configuration exists'
assert sha(JAR.read_bytes()) == prior['tool']['sha256'] == PIN
gate = 'scripts/check_changed_kotlin.py'
selector = 'scripts/check_change_size.py'
assert sha((ROOT / gate).read_bytes()) == prior['canonical_gate_sha256']
assert sha((ROOT / selector).read_bytes()) == prior['canonical_selector_sha256']
workflow_path = '.github/workflows/pr-validation.yml'
workflow = (ROOT / workflow_path).read_text()
old_workflow = git('show', f'{PREVIOUS}:{workflow_path}').decode()
assert format_job(workflow) == format_job(old_workflow), 'Canonical formatting job changed'
assert PIN in format_job(workflow)
changed_worktree = set(git('diff', '--name-only', HEAD).decode().splitlines())
assert not changed_worktree.intersection(set(paths) | set(delta) | set(config_paths) | {gate, selector, workflow_path})
unchanged = [path for path in paths if hashes[path] == prior_hashes.get(path)]
uncovered = [path for path in paths if path not in delta and hashes[path] != prior_hashes.get(path)]
assert not uncovered, 'Current inputs are neither unchanged nor in the lint delta: ' + str(uncovered)

(OUT / 'source-hashes.json').write_text(json.dumps(hashes, indent=2, sort_keys=True) + '\n')
(OUT / 'delta-source-hashes.json').write_text(json.dumps(delta_hashes, indent=2, sort_keys=True) + '\n')
(OUT / 'files.txt').write_text('\n'.join(paths) + '\n')
(OUT / 'delta-files.txt').write_text('\n'.join(delta) + '\n')
command = ['java', '-Xmx768m', '-jar', str(JAR), *delta]
receipt = {
    'schema': 'kotlin.current-pr-delta-lint.v1',
    'base': BASE,
    'prior_head': PREVIOUS,
    'source_head': HEAD,
    'starting_head': git('rev-parse', 'HEAD').decode().strip(),
    'selection': 'Canonical ACMR Kotlin .kt/.kts selector, explicit immutable Git refs.',
    'merge_base_proof': {
        'prior_authenticated_comparison': prior['merge_base_evidence'],
        'previous_is_current_ancestor_exit_code': ancestor.returncode,
        'commits_after_previous': int(git('rev-list', '--count', '--ancestry-path', f'{PREVIOUS}..{HEAD}')),
        'local_base_merge_query_exit_code': merge_base.returncode,
        'checkout_shallow': git('rev-parse', '--is-shallow-repository').decode().strip() == 'true',
        'conclusion': 'BASE is an ancestor of HEAD by transitivity, so BASE..HEAD file selection equals canonical BASE...HEAD.'
    },
    'prior_receipt_sha256': sha((PRIOR / 'receipt.json').read_bytes()),
    'prior_source_hashes_sha256': sha((PRIOR / 'source-hashes.json').read_bytes()),
    'canonical_gate_sha256': sha((ROOT / gate).read_bytes()),
    'canonical_selector_sha256': sha((ROOT / selector).read_bytes()),
    'workflow_sha256': sha(workflow.encode()),
    'format_job_sha256': sha(format_job(workflow).encode()),
    'format_job_unchanged': True,
    'format_config_sha256': config_hashes,
    'format_configs_unchanged': True,
    'tool': {'name': 'ktlint', 'version': '1.3.1', 'sha256': PIN, 'verified_against': 'CI pinned publisher hash'},
    'java': subprocess.check_output(['java', '--version'], text=True, stderr=subprocess.STDOUT).strip(),
    'mode': 'READ_ONLY_NO_FORMAT',
    'command': command,
    'coverage': {
        'prior_complete_pr_files': len(prior_files),
        'current_pr_files': len(paths),
        'unchanged_current_inputs_reusing_prior_pass': len(unchanged),
        'current_delta_files': len(delta),
        'delta_in_current_pr': len(set(delta) & set(paths)),
        'uncovered_inputs': uncovered,
        'scope_complete': not uncovered,
    },
    'source_hash_manifest_sha256': sha((OUT / 'source-hashes.json').read_bytes()),
    'delta_source_hash_manifest_sha256': sha((OUT / 'delta-source-hashes.json').read_bytes()),
    'current_file_list_sha256': sha((OUT / 'files.txt').read_bytes()),
    'delta_file_list_sha256': sha((OUT / 'delta-files.txt').read_bytes()),
    'started_at_utc': stamp(),
    'runner_sha256': sha(Path(__file__).read_bytes()),
}
started = time.monotonic()
try:
    result = subprocess.run(command, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=180)
    code, output = result.returncode, result.stdout
except subprocess.TimeoutExpired as failure:
    code, output = 124, (failure.stdout or b'') + b'\nLINT PROCESS TIMEOUT\n'
(OUT / 'ktlint.log').write_bytes(output)
after = {path: sha((ROOT / path).read_bytes()) for path in paths}
after_configs = {path: sha((ROOT / path).read_bytes()) for path in config_paths}
receipt.update(
    lint_exit_code=code,
    elapsed_seconds=round(time.monotonic() - started, 3),
    source_mismatches=[path for path in paths if after[path] != hashes[path]],
    config_mismatches=[path for path in config_paths if after_configs[path] != config_hashes[path]],
    finished_at_utc=stamp(),
    ending_head=git('rev-parse', 'HEAD').decode().strip(),
    log_sha256=sha(output),
)
receipt['inputs_unchanged'] = not receipt['source_mismatches'] and not receipt['config_mismatches']
receipt['current_complete_pr_formatting_pass'] = code == 0 and receipt['inputs_unchanged'] and not uncovered
receipt['status'] = 'PASSED' if receipt['current_complete_pr_formatting_pass'] else 'FAILED'
(OUT / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
print(output.decode(errors='replace')[:15000])
print(json.dumps({'status': receipt['status'], 'lint_exit_code': code, 'coverage': receipt['coverage'], 'inputs_unchanged': receipt['inputs_unchanged'], 'receipt': str(OUT / 'receipt.json')}, indent=2))
raise SystemExit(0 if receipt['current_complete_pr_formatting_pass'] else 1)
