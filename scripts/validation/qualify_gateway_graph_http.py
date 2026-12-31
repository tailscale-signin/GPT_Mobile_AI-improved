"""Exercise a packaged Gateway over loopback HTTP against a pinned public GitHub repository."""
import argparse
import hashlib
import json
import math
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


ROOT = Path(__file__).resolve().parents[2]
GRAPH = '/v1/gateway/engineering/graph'
# The runner's own read-only access. Shared runner addresses have usually spent the limit without an account.
LOGIN_VARIABLE = 'QUALIFICATION_GITHUB_TOKEN'
QUALIFIER_SHA256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


class ProviderWaitDeadline(TimeoutError):
    """An explicitly retryable provider wait cannot fit the qualification budget."""


def provider_wait_seconds(retry_at, wall_now, consecutive_waits):
    if type(retry_at) not in (int, float) or not math.isfinite(retry_at):
        raise ValueError('Invalid provider retry deadline')
    # Never shorten an upstream wait. Repeated throttles without progress
    # add bounded local backoff instead of probing at the same cadence.
    floor = min(300, 60 * 2 ** min(consecutive_waits - 1, 3)) if consecutive_waits else 1
    return max(floor, retry_at - wall_now)


def status_delay(job, poll, unchanged, wall_now):
    """Avoid polling a blocked worker before its persisted provider reset."""
    if poll <= 0:
        raise ValueError('Polling interval must be positive')
    delay = max(poll, min(120, poll * 2 ** min(unchanged, 4)))
    retry_at = job.get('retry_at')
    if retry_at is not None:
        delay = max(delay, provider_wait_seconds(retry_at, wall_now, 0))
    return delay


def post(session, base, headers, target, **action):
    response = session.post(base + GRAPH, headers=headers, json={**target, **action}, timeout=(5, 150))
    if response.status_code in (429, 502, 503, 504):
        response.raise_for_status()
    if response.status_code != 200:
        raise RuntimeError(f"Graph {action['action']}: HTTP {response.status_code}: {response.text[:500]}")
    return response.json()


def gateway_environment(source):
    """The host environment without its own GitHub or Gateway settings, and how GitHub is queried."""
    env = {key: value for key, value in source.items()
           if not key.startswith(('GATEWAY_', 'GITHUB_', 'GH_')) and key not in {'PYTHONPATH', 'MCP_CONFIG_PATH', LOGIN_VARIABLE}}
    login = source.get(LOGIN_VARIABLE, '').strip()
    if login:
        env['GATEWAY_PUBLIC_GITHUB_TOKEN'] = login
    return env, ('signed-in read-only' if login else 'anonymous') + ' GitHub queries, anonymous source download'


def wait_for_capabilities(client, process, base, log_path, *, deadline):
    """Retry transient startup transport failures within the existing deadline."""
    import requests
    from qualify_gateway_output_paging import startup_evidence

    while (remaining := deadline - time.monotonic()) > 0:
        if process.poll() is not None:
            raise RuntimeError(f'Packaged Gateway exited before readiness (exit={process.returncode}; {startup_evidence(log_path)})')
        try:
            live = client.get(base + '/gateway/live', timeout=min(1, remaining))
            if live.status_code == 200:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                response = client.get(base + '/v1/gateway/engineering/capabilities', timeout=min(15, remaining))
                if response.status_code not in (502, 503, 504):
                    response.raise_for_status()
                    return response.json()
        except (requests.ConnectionError, requests.Timeout):
            pass
        time.sleep(min(.15, max(0, deadline - time.monotonic())))
    raise TimeoutError('Gateway startup exceeded its deadline: ' + startup_evidence(log_path))


def qualify(args, work):
    import requests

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
    env, access = gateway_environment(os.environ)
    env.update(GATEWAY_PORT=str(port), GATEWAY_HOST='127.0.0.1', GATEWAY_AUTH_MODE='loopback',
               GATEWAY_PUBLIC_REPOSITORY_MAPS='true', GATEWAY_JOB_DB=str(work/'jobs.sqlite3'),
               GATEWAY_AUTH_DB=str(work/'auth.sqlite3'), MCP_CONFIG_PATH=str(config), LLAMA_BASE='http://127.0.0.1:1')
    target = dict(repository=args.repository, branch=args.branch, commit_sha=args.commit)
    start = time.monotonic()
    deadline = start + args.timeout
    waits = []
    consecutive_waits = 0

    def wait_for_provider(error):
        nonlocal consecutive_waits
        response = error.response
        if response is None or response.status_code != 429:
            raise error
        detail = response.json().get('error', {})
        retry_at = detail.get('retry_at_epoch_seconds')
        if detail.get('retryable') is not True:
            raise error
        try:
            wait = provider_wait_seconds(retry_at, time.time(), consecutive_waits)
        except (ValueError, OverflowError):
            raise error from None
        consecutive_waits += 1
        fits = time.monotonic() + wait < deadline
        waits.append({'code': detail['code'], 'retry_at': retry_at, 'delay_seconds': round(wait),
                      'will_retry': fits})
        if not fits:
            raise ProviderWaitDeadline('Upstream reset exceeds qualification deadline') from error
        print('Respecting provider reset', waits[-1], flush=True)
        time.sleep(wait)
    def capabilities(client, process):
        return wait_for_capabilities(client, process, base, work / 'server.log',
                                     deadline=min(deadline, time.monotonic() + 40))

    def launch(log):
        return subprocess.Popen([sys.executable, str(work/'gateway/gateway.py')], cwd=work, env=env,
                                stdout=log, stderr=log)

    request_id = 'qualification-' + uuid.uuid4().hex
    with (work/'server.log').open('w', encoding='utf-8') as log, requests.Session() as client:
        proc = launch(log)
        restart = None
        accepted = None
        samples = []
        starts = 0
        try:
            info = capabilities(client, proc)
            require(info['code_graph']['access'] == 'public_only', 'Public repository reader required')
            headers = {'X-Gateway-Installation-ID': info['gateway_id'], 'X-Gateway-Principal-ID': info['principal_id']}
            while True:
                starts += 1
                try:
                    accepted = post(client, base, headers, target, action='index', background=True, request_id=request_id)['index_job']
                    consecutive_waits = 0
                    break
                except requests.HTTPError as error:
                    wait_for_provider(error)
            print('Accepted', accepted['id'], flush=True)
            client.close()
            with requests.Session() as reconnected:
                if args.restart_after_admission:
                    require(platform.system() == 'Windows', 'The Windows restart scenario requires a Windows runner')
                    require(accepted['state'] in {'QUEUED', 'RUNNING'}, 'The accepted job was already terminal')
                    old_pid = proc.pid
                    proc.kill()
                    proc.wait(timeout=15)
                    proc = launch(log)
                    restored = capabilities(reconnected, proc)
                    require(all(restored[key] == info[key] for key in ('gateway_id', 'principal_id')),
                            'Restart changed the Gateway or principal identity')
                    restart = {'accepted_state': accepted['state'], 'before_pid': old_pid, 'after_pid': proc.pid,
                               'termination': 'forced', 'additional_job_submissions': 0}
                job = accepted
                unchanged = 0
                while time.monotonic() < deadline:
                    delay = status_delay(job, args.poll, unchanged, time.time())
                    if time.monotonic() + delay >= deadline:
                        if job.get('retry_at') and job['retry_at'] > time.time():
                            waits.append({'code': job.get('error_code'), 'retry_at': job['retry_at'],
                                          'delay_seconds': round(delay), 'will_retry': False})
                            raise ProviderWaitDeadline('Worker reset exceeds qualification deadline')
                        raise TimeoutError('No status poll fits the qualification deadline')
                    time.sleep(delay)
                    try:
                        current = post(reconnected, base, headers, target, action='status', budget_bytes=64000)
                        consecutive_waits = 0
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
                    sample = {key: job.get(key) for key in ('state', 'completed_files', 'total_files', 'batches', 'failed_files', 'unsupported_files', 'partial_files', 'processing_complete', 'error_code')}
                    if not samples or samples[-1] != sample:
                        unchanged = 0
                        samples.append(sample)
                        print(sample, flush=True)
                    else:
                        unchanged += 1
                    if job['state'] == 'COMPLETED':
                        break
                    require(job['state'] not in {'FAILED', 'CANCELLED', 'PAUSED'}, 'Index job stopped: ' + str(sample))
                else:
                    raise TimeoutError('Repository indexing exceeded the qualification deadline')
                print('Final graph file states', current['graph'].get('file_statuses'), flush=True)
                counts = current['graph'].get('file_statuses') or {}
                checks = {
                    'complete_job': job['processing_complete'] is True and job['completed_files'] == job['total_files'],
                    'scale': isinstance(job['completed_files'], int) and job['completed_files'] >= 2000,
                    'no_failed_files': job['failed_files'] == 0 and counts.get('failed', 0) == 0,
                    'pinned_revision': current['graph']['commit_sha'] == args.commit,
                    'multiple_batches': job['batches'] >= 2,
                }
                if args.expected_files is not None:
                    checks['pinned_tree_file_count'] = job['total_files'] == args.expected_files
                warm_metrics = None
                if not restart and all(checks.values()):
                    # The completed job already belongs to the reconnected client.
                    # A synchronous index read now checks reuse of its exact tree.
                    while True:
                        try:
                            warm = post(reconnected, base, headers, target, action='index', budget_bytes=64000)
                            consecutive_waits = 0
                            break
                        except requests.HTTPError as error:
                            wait_for_provider(error)
                    previous_metrics = current['graph'].get('index_metrics') or {}
                    warm_graph = warm.get('graph') or {}
                    warm_metrics = warm_graph.get('index_metrics') or {}
                    checks['warm_reuse'] = (
                        warm.get('has_more') is False and warm_graph.get('commit_sha') == args.commit and
                        warm_graph.get('processed_files') == job['total_files'] and
                        all(type(previous_metrics.get(key)) is int and previous_metrics[key] > 0 and
                            warm_metrics.get(key) == previous_metrics[key] for key in ('parsed_files', 'read_bytes')))
            return {'scenario': 'Restart Windows Gateway' if restart else 'Index thousands of source files',
                    'end_to_end_status': 'PASSED' if all(checks.values()) else 'FAILED',
                    'checks': checks, 'file_statuses': counts, 'warm_index_metrics': warm_metrics,
                    'source_revision': revision, 'environment': platform.system() + ' packaged Gateway, loopback HTTP, ' + access,
                    'scope': 'Production launcher and durable graph worker with a fresh encrypted journal. Client reconnect used a new HTTP session.',
                    'gateway_manifest_sha256': hashlib.sha256((work/'gateway/manifest-v14.json').read_bytes()).hexdigest(),
                    'qualifier_sha256': QUALIFIER_SHA256,
                    'process_restart': restart, 'target': target, 'job_id': accepted['id'], 'start_attempts': starts, 'distinct_start_request_ids': 1, 'provider_waits': waits, 'elapsed_seconds': round(time.monotonic()-start, 3),
                    'job': {k: job.get(k) for k in ('state', 'completed_files', 'total_files', 'partial_files', 'failed_files', 'unsupported_files',
                                                    'coverage_complete', 'processing_complete', 'batches')}, 'observations': samples}
        except ProviderWaitDeadline:
            # Keep a revision-bound negative receipt, never a passing job or
            # restart observation when the provider blocked admission.
            return {'scenario': 'Restart Windows Gateway' if args.restart_after_admission else 'Index thousands of source files',
                    'end_to_end_status': 'FAILED', 'checks': {'provider_wait_within_deadline': False},
                    'failure_code': 'PUBLIC_PROVIDER_WAIT_EXCEEDS_DEADLINE',
                    'source_revision': revision, 'environment': platform.system() + ' packaged Gateway, loopback HTTP, ' + access,
                    'scope': 'Provider wait prevented qualification; no completion or restart success is inferred.',
                    'gateway_manifest_sha256': hashlib.sha256((work/'gateway/manifest-v14.json').read_bytes()).hexdigest(),
                    'qualifier_sha256': QUALIFIER_SHA256, 'target': target,
                    'process_restart': restart, 'job_id': accepted['id'] if accepted else None,
                    'start_attempts': starts, 'distinct_start_request_ids': 1 if starts else 0,
                    'provider_waits': waits, 'elapsed_seconds': round(time.monotonic()-start, 3),
                    'observations': samples}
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
    parser.add_argument('--restart-after-admission', action='store_true', help='Qualify forced service restart on a Windows host')
    parser.add_argument('--repository', required=True)
    parser.add_argument('--branch', required=True)
    parser.add_argument('--commit', required=True)
    parser.add_argument('--expected-files', type=int, help='Independently counted admitted files in the pinned Git tree')
    parser.add_argument('--timeout', type=int, default=1800)
    parser.add_argument('--poll', type=int, default=15)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temporary:
        result = qualify(args, Path(temporary))
    args.output.write_text(json.dumps(result, indent=2) + '\n', encoding='utf-8')
    if result['end_to_end_status'] != 'PASSED':
        sys.exit('Qualification failed: ' + ', '.join(key for key, passed in result['checks'].items() if not passed))
