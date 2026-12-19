"""Qualify a large PR inventory through the packaged Gateway HTTP entry point."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import zipfile

import requests


ROOT = Path(__file__).resolve().parents[2]
ENDPOINT = '/v1/gateway/engineering/graph'
QUALIFIER_SHA256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def readiness(client, base, process):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        require(process.poll() is None, 'Packaged Gateway exited before readiness')
        try:
            if client.get(base + '/gateway/live', timeout=1).status_code == 200:
                return
        except requests.ConnectionError:
            pass
        time.sleep(.15)
    raise TimeoutError('Gateway startup exceeded its deadline')


def qualify(args, work):
    revision = subprocess.check_output(
        ['git', 'rev-parse', '--verify', args.runtime_ref + '^{commit}'], cwd=ROOT, text=True).strip()
    archive = work / 'gateway.zip'
    subprocess.run(['git', 'archive', '-o', archive, revision, '--', 'gateway'], cwd=ROOT, check=True)
    with zipfile.ZipFile(archive) as package:
        package.extractall(work)

    mirror = work / 'repository.git'
    subprocess.run(['git', 'clone', '--quiet', '--mirror', '--no-local', str(ROOT), str(mirror)], check=True)
    subprocess.run(['git', '--git-dir=' + str(mirror), 'remote', 'set-url', 'origin',
                    'https://github.com/' + args.repository + '.git'], check=True)
    policy = work / 'validation.json'
    policy.write_text(json.dumps({args.repository.lower(): {
        'mirror': str(mirror), 'image': 'qualification@sha256:' + 'a' * 64,
        'commands': [['python3', '-m', 'unittest']], 'acceptance_map': []}}), encoding='utf-8')
    config = work / 'mcp.json'
    config.write_text('{"mcpServers":{}}', encoding='utf-8')
    with socket.socket() as reservation:
        reservation.bind(('127.0.0.1', 0))
        port = reservation.getsockname()[1]
    base = f'http://127.0.0.1:{port}'
    env = {key: value for key, value in os.environ.items()
           if not key.startswith(('GATEWAY_', 'GITHUB_', 'GH_')) and key not in {'PYTHONPATH', 'MCP_CONFIG_PATH'}}
    env.update(GATEWAY_PORT=str(port), GATEWAY_HOST='127.0.0.1', GATEWAY_AUTH_MODE='loopback',
               GATEWAY_PUBLIC_REPOSITORY_MAPS='true', GATEWAY_JOB_DB=str(work / 'jobs.sqlite3'),
               GATEWAY_AUTH_DB=str(work / 'auth.sqlite3'), MCP_CONFIG_PATH=str(config),
               GATEWAY_ENGINEERING_VALIDATION_POLICY=str(policy), LLAMA_BASE='http://127.0.0.1:1')
    target = {'action': 'pull_inventory', 'repository': args.repository, 'branch': args.branch,
              'base_branch': args.base_branch, 'commit_sha': args.head_sha, 'base_sha': args.base_sha,
              'pull_number': args.pull, 'limit': 500, 'budget_bytes': 64000}
    log = (work / 'server.log').open('a', encoding='utf-8')

    def launch():
        return subprocess.Popen([sys.executable, str(work / 'gateway/gateway.py')], cwd=work, env=env,
                                stdout=log, stderr=log)

    process = launch()
    files = []
    page_receipts = []
    started = time.monotonic()
    try:
        with requests.Session() as client:
            readiness(client, base, process)
            capabilities = client.get(base + '/v1/gateway/engineering/capabilities', timeout=15).json()
            require(capabilities['code_graph']['access'] == 'public_only', 'Anonymous repository reader required')
            request = dict(target)
            first = True
            while True:
                response = client.post(base + ENDPOINT, json=request, timeout=(5, 240))
                if response.status_code != 200:
                    raise RuntimeError(f'Gateway inventory HTTP {response.status_code}: {response.text[:500]}')
                page = response.json()
                require(page['result_offset'] == len(files), 'Inventory page offset changed')
                require(page['base_sha'] == args.base_sha and page['head_sha'] == args.head_sha,
                        'Inventory revision changed')
                require(page['pull_number'] == args.pull, 'Inventory pull request changed')
                files.extend(page['files'])
                page_receipts.append({'offset': page['result_offset'], 'files': len(page['files']),
                                      'response_bytes': len(response.content)})
                if first and page['has_more']:
                    process.kill()
                    process.wait(timeout=15)
                    process = launch()
                    readiness(client, base, process)
                first = False
                if not page['has_more']:
                    break
                request.update(result_offset=page['next_offset'], result_cursor=page['next_cursor'])
    finally:
        process.terminate()
        try:
            process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        log.close()

    encoded = json.dumps(files, ensure_ascii=False, separators=(',', ':')).encode()
    checks = {
        'complete_inventory': page['coverage']['complete'] is True,
        'expected_count': len(files) == args.expected == page['coverage']['expected'],
        'unique_paths': len({row['path'] for row in files}) == len(files),
        'approved_exact_objects': page['coverage']['source'] == 'APPROVED_GIT_MIRROR',
        'remote_revision_revalidated': page['coverage']['remote_revision_revalidated'] is True,
        'terminal_revision_revalidated': page.get('terminal_revalidated') is True,
        'inventory_digest': hashlib.sha256(encoded).hexdigest() == page['inventory_sha256'],
        'crossed_rest_ceiling': len(files) > 3000 and page['coverage']['remote_pages_read'] == 1,
        'durable_paging': len(page_receipts) > 1,
    }
    return {'scenario': 'Inspect thousands of changed files',
            'end_to_end_status': 'PASSED' if all(checks.values()) else 'FAILED',
            'source_revision': revision, 'environment': 'Linux packaged Gateway, loopback HTTP, live anonymous GitHub and isolated approved Git mirror',
            'scope': 'Production graph route and production changed-file collector. The service was forcibly restarted after the first page.',
            'target': target, 'checks': checks, 'coverage': page['coverage'],
            'inventory_sha256': page['inventory_sha256'], 'gateway_manifest_sha256': hashlib.sha256(
                (work / 'gateway/manifest-v14.json').read_bytes()).hexdigest(),
            'qualifier_sha256': QUALIFIER_SHA256, 'pages': page_receipts,
            'elapsed_seconds': round(time.monotonic() - started, 3)}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--runtime-ref', default='HEAD')
    parser.add_argument('--repository', required=True)
    parser.add_argument('--branch', required=True)
    parser.add_argument('--base-branch', required=True)
    parser.add_argument('--pull', type=int, required=True)
    parser.add_argument('--base-sha', required=True)
    parser.add_argument('--head-sha', required=True)
    parser.add_argument('--expected', type=int, required=True)
    parser.add_argument('--output', type=Path, required=True)
    arguments = parser.parse_args()
    with tempfile.TemporaryDirectory() as temporary:
        result = qualify(arguments, Path(temporary))
    arguments.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    if result['end_to_end_status'] != 'PASSED':
        raise SystemExit('Qualification failed: ' + ', '.join(key for key, passed in result['checks'].items() if not passed))
