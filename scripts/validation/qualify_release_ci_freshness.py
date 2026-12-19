"""Replay the publisher's exact-revision gate against consecutive main commits with opposite CI outcomes."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from qualify_gateway_output_paging import gateway


ROOT = Path(__file__).resolve().parents[2]
GATE = ROOT / 'scripts/await_release_checks.py'
REPOSITORY = 'tailscale-signin/GPT_Mobile_AI-improved'
PARENT = '5d0ba556abca5b5b5c40625fd482d773179f9988'
CHILD = '9a50912fdeb0bde59a83ea32764e0b403b19e620'
WORKFLOW = 'Development environments'


def git(history, *args):
    return subprocess.check_output(['git', '-C', str(history), *args])


def replay(history, revision, expected, run_id):
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)
        scope = git(history, 'show', revision + ':release-scope.json')
        (work / 'release-scope.json').write_bytes(scope)
        output = work / 'result.json'
        # The publisher excludes its own run when enumerating all independent main checks.
        env = dict(os.environ, GITHUB_WORKFLOW='Publish Signed Release')
        command = [sys.executable, str(GATE), '--sha', revision, '--repository', REPOSITORY,
                   '--require-main-push', 'Gateway Windows installer', '--all-main-checks',
                   '--timeout', '60', '--output', str(output)]
        process = subprocess.run(command, cwd=work, env=env, capture_output=True, text=True, timeout=130)
        if not output.is_file():
            raise ValueError('Publisher gate did not produce a report: ' + process.stderr[-500:])
        report = json.loads(output.read_bytes())
    rows = [row for row in report['workflows'] if row['name'] == WORKFLOW]
    code = 0 if expected == 'PASSED' else 1
    conclusion = 'success' if expected == 'PASSED' else 'failure'
    if (process.returncode != code or report['status'] != expected or report['sourceSha'] != revision
            or WORKFLOW not in report['requiredWorkflows'] or len(rows) != 1
            or rows[0]['runId'] != run_id or rows[0]['conclusion'] != conclusion
            or any(row['headSha'] != revision for row in report['workflows'])
            or (expected == 'FAILED' and WORKFLOW not in report['failed'])):
        raise ValueError(f'Unexpected release decision for {revision}: {report}')
    return {'source_sha': revision, 'release_scope_sha256': hashlib.sha256(scope).hexdigest(),
            'configured_workflows': json.loads(scope)['requiredWorkflows'], 'gate_exit': process.returncode,
            'gate_status': report['status'], 'failed': report['failed'], 'pending': report['pending'],
            'workflow_evidence': rows[0]}


def check_gateway(previous, candidate):
    # Present the real earlier success as evidence for the exact newer commit.
    # Also request each run on its own commit through the same HTTP endpoint.
    observed = {}
    with tempfile.TemporaryDirectory() as directory, gateway(Path(directory)) as (client, graph):
        endpoint = graph.rsplit('/', 1)[0] + '/ci/diagnosis'
        for label, record in [('previous', previous), ('candidate', candidate)]:
            workflow = record['workflow_evidence']
            selection = {'repository': REPOSITORY, 'head_sha': record['source_sha'],
                         'run_id': workflow['runId'], 'attempt': workflow['attempt']}
            with client.post(endpoint, json=selection, timeout=(5, 120)) as response:
                response.raise_for_status()
                report = response.json()
            if (any(report.get(k) != value for k, value in selection.items())
                    or report.get('status') != 'completed' or report.get('conclusion') != workflow['conclusion']):
                raise ValueError('Gateway could not verify the selected Actions run on its own commit')
            observed[label] = dict(selection, status=report['status'], conclusion=report['conclusion'])
        stale = dict(observed['previous'], head_sha=candidate['source_sha'])
        del stale['status'], stale['conclusion']
        with client.post(endpoint, json=stale, timeout=(5, 60)) as response:
            code = response.json().get('error', {}).get('code')
            if response.status_code != 409 or code != 'ci_attempt_identity_changed':
                raise ValueError('Gateway did not reject the earlier successful run for the newer commit')
            observed['stale'] = dict(stale, http_status=response.status_code, error_code=code)
    return observed


def qualify(history):
    if git(history, 'rev-parse', CHILD + '^1').decode().strip() != PARENT:
        raise ValueError('The selected commits are not consecutive first-parent revisions')
    previous = replay(history, PARENT, 'PASSED', 44822399608)
    candidate = replay(history, CHILD, 'FAILED', 44892525763)
    if previous['configured_workflows'] != candidate['configured_workflows']:
        raise ValueError('The two revisions must have identical required workflow lists')
    return {'scenario': 'Reject outdated green CI', 'scope': 'Gateway CI evidence and publication gate on consecutive main revisions',
            'end_to_end_status': 'PASSED', 'repository': REPOSITORY,
            'source_revision': git(ROOT, 'rev-parse', 'HEAD').decode().strip(),
            'environment': 'Linux packaged Gateway over loopback HTTP and production publisher gate with authenticated live Actions inventory',
            'qualifier_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'publisher_gate_sha256': hashlib.sha256(GATE.read_bytes()).hexdigest(),
            'gateway_manifest_sha256': hashlib.sha256((ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest(),
            'harness_sha256': hashlib.sha256(Path(__file__).with_name('qualify_gateway_output_paging.py').read_bytes()).hexdigest(),
            'previous': previous, 'candidate': candidate, 'gateway': check_gateway(previous, candidate)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--history', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    args.output.write_text(json.dumps(qualify(args.history), indent=2) + '\n', encoding='utf-8')
