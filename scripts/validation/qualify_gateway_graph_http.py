"""Exercise a packaged Gateway over loopback HTTP against a pinned public GitHub repository."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import socket
import subprocess
import sys
import tempfile
import time
import uuid
import zipfile

import requests


ROOT = Path(__file__).resolve().parents[2]
GRAPH = '/v1/gateway/engineering/graph'


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def post(session, base, headers, target, **action):
    response = session.post(base + GRAPH, headers=headers, json={**target, **action}, timeout=(5, 150))
    if response.status_code in (429, 502, 503, 504):
        response.raise_for_status()
    if response.status_code != 200:
        raise RuntimeError(f"Graph {action['action']}: HTTP {response.status_code}: {response.text[:500]}")
    return response.json()


def qualify(args, work):
    revision = subprocess.check_output(['git', 'rev-parse', '--verify', args.runtime_ref + '^{commit}'], cwd=ROOT, text=True).strip()
    archive = work / 'gateway.zip'
    subprocess.run(['git', 'archive', '-o', archive, revision, '--', 'gateway'], cwd=ROOT, check=True)
    with zipfile.ZipFile(archive) as package:
        package.extractall(work)
    config = work / 'mcp.json'
    config.write_text('{"mcpServers":{}}')
    with socket.socket() as reservation:
        reservation.bind(('127.0.0.1', 0))
        port = reservation.getsockname()[1]
    base = f'http://127.0.0.1:{port}'
    env = {key: value for key, value in os.environ.items()
           if not key.startswith(('GATEWAY_', 'GITHUB_', 'GH_')) and key not in {'PYTHONPATH', 'MCP_CONFIG_PATH'}}
    env.update(GATEWAY_PORT=str(port), GATEWAY_HOST='127.0.0.1', GATEWAY_AUTH_MODE='loopback',
               GATEWAY_PUBLIC_REPOSITORY_MAPS='true', GATEWAY_JOB_DB=str(work/'jobs.sqlite3'),
               GATEWAY_AUTH_DB=str(work/'auth.sqlite3'), MCP_CONFIG_PATH=str(config), LLAMA_BASE='http://127.0.0.1:1')
    target = dict(repository=args.repository, branch=args.branch, commit_sha=args.commit)
    start = time.monotonic()
    deadline = start + args.timeout
    waits = []

    def wait_for_provider(error):
        response = error.response
        if response is None or response.status_code != 429:
            raise error
        detail = response.json().get('error', {})
        retry_at = detail.get('retry_at_epoch_seconds')
        if not isinstance(retry_at, (int, float)) or not detail.get('retryable'):
            raise error
        wait = max(1, retry_at - time.time())
        if time.monotonic() + wait >= deadline:
            raise TimeoutError('Upstream reset exceeds qualification deadline') from error
        waits.append({'code': detail['code'], 'retry_at': retry_at, 'delay_seconds': round(wait)})
        print('Respecting provider reset', waits[-1], flush=True)
        time.sleep(wait)
    request_id = 'qualification-' + uuid.uuid4().hex
    with (work/'server.log').open('w', encoding='utf-8') as log, requests.Session() as client:
        proc = subprocess.Popen([sys.executable, str(work/'gateway/gateway.py')], cwd=work, env=env, stdout=log, stderr=log)
        try:
            while time.monotonic() - start < 40 and proc.poll() is None:
                try:
                    if client.get(base + '/gateway/live', timeout=1).status_code == 200:
                        break
                except requests.ConnectionError:
                    pass
                time.sleep(.15)
            caps = client.get(base + '/v1/gateway/engineering/capabilities', timeout=15)
            caps.raise_for_status()
            info = caps.json()
            require(info['code_graph']['access'] == 'public_only', 'Anonymous repository reader required')
            headers = {'X-Gateway-Installation-ID': info['gateway_id'], 'X-Gateway-Principal-ID': info['principal_id']}
            starts = 0
            while True:
                starts += 1
                try:
                    accepted = post(client, base, headers, target, action='index', background=True, request_id=request_id)['index_job']
                    break
                except requests.HTTPError as error:
                    wait_for_provider(error)
            print('Accepted', accepted['id'], flush=True)
            client.close()
            samples = []
            with requests.Session() as reconnected:
                while time.monotonic() < deadline:
                    time.sleep(args.poll)
                    try:
                        current = post(reconnected, base, headers, target, action='status', budget_bytes=64000)
                    except requests.HTTPError as error:
                        if error.response is not None and error.response.status_code == 429:
                            wait_for_provider(error)
                            continue
                        if error.response is None or error.response.status_code not in (502, 503, 504):
                            raise
                        continue
                    except (requests.ConnectionError, requests.Timeout) as error:
                        print('Status transport unavailable', type(error).__name__, flush=True)
                        continue
                    job = current.get('index_job') or {}
                    require(job.get('id') == accepted['id'] and request_id in (job.get('accepted_request_ids') or []),
                            'Reconnect did not recover the accepted job and request identity')
                    sample = {key: job.get(key) for key in ('state', 'completed_files', 'total_files', 'batches', 'error_code')}
                    if not samples or samples[-1] != sample:
                        samples.append(sample)
                        print(sample, flush=True)
                    if job['state'] == 'COMPLETED':
                        break
                    require(job['state'] not in {'FAILED', 'CANCELLED', 'PAUSED'}, 'Index job stopped: ' + str(sample))
                else:
                    raise TimeoutError('Repository indexing exceeded the qualification deadline')
                require(job['processing_complete'] is True and job['completed_files'] == job['total_files']
                        and job['completed_files'] >= 2000 and job['failed_files'] == 0,
                        'Expected at least 2,000 processed files and no failed reads')
                require(current['graph']['commit_sha'] == args.commit and job['batches'] >= 2, 'Index revision or batch count mismatch')
            return {'scenario': 'Index thousands of source files', 'end_to_end_status': 'PASSED',
                    'source_revision': revision, 'environment': platform.system() + ' packaged Gateway, loopback HTTP and live anonymous GitHub',
                    'scope': 'Production launcher and durable graph worker with a fresh encrypted journal. Client reconnect used a new HTTP session.',
                    'gateway_manifest_sha256': hashlib.sha256((work/'gateway/manifest-v14.json').read_bytes()).hexdigest(),
                    'target': target, 'job_id': accepted['id'], 'start_attempts': starts, 'distinct_start_request_ids': 1, 'provider_waits': waits, 'elapsed_seconds': round(time.monotonic()-start, 3),
                    'job': {k: job.get(k) for k in ('state', 'completed_files', 'total_files', 'partial_files', 'failed_files', 'unsupported_files',
                                                    'coverage_complete', 'processing_complete', 'batches')}, 'observations': samples}
        finally:
            proc.terminate()
            try:
                proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime-ref', default='HEAD')
    parser.add_argument('--repository', required=True)
    parser.add_argument('--branch', required=True)
    parser.add_argument('--commit', required=True)
    parser.add_argument('--timeout', type=int, default=1800)
    parser.add_argument('--poll', type=int, default=15)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temporary:
        result = qualify(args, Path(temporary))
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
