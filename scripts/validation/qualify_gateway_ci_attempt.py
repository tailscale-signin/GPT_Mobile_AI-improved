"""Verify historical CI diagnosis via a packaged Gateway and real read-only GitHub Actions API calls."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import subprocess
import tempfile

from qualify_gateway_output_paging import ROOT, gateway


def qualify(case):
    if not os.environ.get('GATEWAY_ENGINEERING_GITHUB_TOKEN'):
        raise ValueError('Supply a host GitHub connection with Actions read access')
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway'], cwd=ROOT, check=True)
    source = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    selection = {k: case[k] for k in ('repository', 'run_id', 'head_sha', 'attempt')}
    with tempfile.TemporaryDirectory() as work, gateway(Path(work)) as (client, graph):
        endpoint = graph.rsplit('/', 1)[0] + '/ci/diagnosis'
        with client.post(endpoint, json=selection, timeout=(5, 120)) as response:
            if response.status_code != 200:
                raise RuntimeError(f'CI diagnosis returned {response.status_code}: {response.text[:300]}')
            report = response.json()
        # A confirmed failure cannot be reused as evidence for another revision.
        other = ('a' if selection['head_sha'][0] != 'a' else 'b') + selection['head_sha'][1:]
        with client.post(endpoint, json=dict(selection, head_sha=other), timeout=(5, 30)) as response:
            if response.status_code != 409 or response.json().get('error', {}).get('code') != 'ci_attempt_identity_changed':
                raise ValueError('Gateway accepted or misclassified a different commit')
    if (any(report.get(k) != v for k, v in selection.items()) or report['status'] != 'completed'
            or report['conclusion'] != 'failure' or report['failed_job_count'] < 1):
        raise ValueError('Gateway did not return the selected failed run')
    row = next((r for r in report['failure_jobs'] if r['job_id'] == case['job_id']), None)
    if (not row or any(row.get(k) != case[k] for k in ('run_id', 'attempt', 'head_sha', 'step_number', 'step_name'))
            or row['diagnosis']['category'] != case['category'] or row['diagnosis']['evidence_line'] != case['evidence_line']
            or 'excerpt' in row):
        raise ValueError('The expected failing step and diagnostic were not both verified')
    return dict(scenario='Diagnose CI on failing revision', end_to_end_status='PASSED', source_revision=source,
                environment=platform.system() + ' packaged Gateway, loopback HTTP and authenticated read-only GitHub Actions',
                qualifier_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                harness_sha256=hashlib.sha256(Path(__file__).with_name('qualify_gateway_output_paging.py').read_bytes()).hexdigest(),
                gateway_manifest_sha256=hashlib.sha256((ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest(),
                selection=selection, observed_job=row, incorrect_revision_rejected=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--case', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    result = qualify(json.loads(args.case.read_text()))
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
