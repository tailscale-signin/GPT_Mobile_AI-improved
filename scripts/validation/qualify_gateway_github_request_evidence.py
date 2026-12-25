"""Qualify revision-bound job receipts for an authenticated GitHub Actions log read."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import sqlite3
import subprocess
import sys
import tempfile
import threading
from types import SimpleNamespace


ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'gateway'))
from v14.engineering import EngineeringStore
from v14.engineering_backend import GitHubEngineeringBackend
from v14.engineering_ci_failure import diagnostic_signal
from v14.evidence import EvidenceLedger
from v14.package import validate_package


def qualify(case):
    repo, revision, run_id, attempt, job_id = (case[key] for key in ('repository', 'head_sha', 'run_id', 'attempt', 'job_id'))
    if (not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repo) or not re.fullmatch(r'[a-f0-9]{40}', revision)
            or any(type(value) is not int or value < 1 for value in (run_id, attempt, job_id))):
        raise ValueError('Invalid GitHub Actions subject')
    if not os.environ.get('GATEWAY_ENGINEERING_GITHUB_TOKEN'):
        raise ValueError('A Gateway connection with GitHub Actions read permission is required')
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway', str(Path(__file__).relative_to(ROOT))], cwd=ROOT, check=True)
    source = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip()
    validate_package(ROOT / 'gateway')

    with tempfile.TemporaryDirectory() as folder:
        database = Path(folder) / 'jobs.db'
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                  durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(database))
        ledger = EvidenceLedger(EngineeringStore(runtime))
        backend = GitHubEngineeringBackend(runtime)
        backend.record_evidence = lambda job, row: ledger.append(job, 'github_api', row)
        job = {'id': 'read-only-actions-qualification', 'revision': 1, 'state': 'VERIFY',
               'request': {'repository': repo}, 'data': {'head_sha': revision}}
        root = backend.root(job)
        attempt_jobs = backend.api(root + f'/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100',
                                   job=job, read_only=True)
        jobs = attempt_jobs['jobs']
        subjects = [row for row in jobs if row.get('id') == job_id]
        if (len(jobs) != attempt_jobs['total_count'] or len(subjects) != 1
                or tuple(subjects[0].get(key) for key in ('run_id', 'head_sha', 'conclusion')) != (run_id, revision, 'failure')):
            raise ValueError('GitHub job identity did not match the selected historical attempt')
        path = root + f'/actions/jobs/{job_id}'
        log = backend.api(path + '/logs', job=job, text=True, read_only=True)
        signal = diagnostic_signal({'excerpt': log})
        if signal.get('category') != case['category'] or signal.get('evidence_line') != case['evidence_line']:
            raise ValueError('Historical diagnostic did not match the selected job')

        reopened = EvidenceLedger(EngineeringStore(runtime))
        parent, auxiliary, primary = reopened.page(job['id'])['receipts']
        download = reopened.read(job['id'], auxiliary['receipt_id'])['payload']
        request = reopened.read(job['id'], primary['receipt_id'])['payload']
        if (download.get('request_role') != 'LOG_DOWNLOAD' or download.get('status') != 200
                or request.get('initial_http_status') != 302 or request.get('status') != 200
                or job['data']['latest_evidence']['receipt_id'] != primary['receipt_id']
                or auxiliary['previous_hash'] != parent['sha256'] or primary['previous_hash'] != auxiliary['sha256']
                or 'result' in download or request.get('result') != log):
            raise ValueError('Did not observe separately chained GitHub API and storage receipts')
        for row in (download, request):
            if (row['success'] is not True or row['repository'] != repo or row['job_id'] != job['id']
                    or row['head_sha'] != revision or row['path'] != path + '/logs'
                    or type(row['transport_and_decode_ms']) is not int or row['transport_and_decode_ms'] < 0):
                raise ValueError('Invalid transport receipt')
        # Export only safe identities and measurements. The signed URL and log
        # body are unnecessary for verifying the observed transport.
        return {
            'requirement': 'K10', 'status': 'PASSED', 'source_revision': source,
            'environment': platform.system() + ' Gateway engineering adapter, encrypted SQLite, authenticated GitHub Actions',
            'scope': 'Historical Actions log API and signed storage download. No GitHub writes or actor-check authorization.',
            'qualifier_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'gateway_manifest_sha256': hashlib.sha256((ROOT / 'gateway/manifest-v14.json').read_bytes()).hexdigest(),
            'repository': repo, 'head_sha': revision, 'run_id': run_id, 'attempt': attempt, 'actions_job_id': job_id,
            'api_status': request['initial_http_status'], 'api_response_headers_ms': request['initial_response_headers_ms'],
            'download_status': download['status'], 'download_transport_and_decode_ms': download['transport_and_decode_ms'],
            'verified_after_reopen': True,
        }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--case', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        receipt = qualify(json.loads(args.case.read_text()))
    except Exception as error:
        # HTTP exceptions for signed redirects can include the private URL.
        message = str(error) if type(error) is ValueError else type(error).__name__
        if not re.fullmatch(r'[A-Za-z0-9 .,_-]{1,120}', message):
            message = type(error).__name__
        sys.exit('Request evidence qualification failed: ' + message)
    args.output.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
