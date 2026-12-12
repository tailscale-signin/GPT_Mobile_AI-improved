"""Interrupt a real selected model while the durable read job is waiting for synthesis."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import json
from pathlib import Path
import platform
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from types import SimpleNamespace

import requests

from qualify_gateway_context_http import MODEL_DIGEST, ROOT, free_port, ready, sha, stop

sys.path.insert(0, str(ROOT / 'gateway'))
from gateway_v13_runtime import GatewayContractError
from gateway_v13_transport import post_chat
from v14.engineering import EngineeringService, EngineeringStore
from v14.engineering_backend import GitHubEngineeringBackend
from v14.package import validate_package

MODEL = 'gateway-interruption-qualification'
REPOSITORY = 'tailscale-signin/GPT_Mobile_AI-improved'
SOURCE = 'gateway/v14/engineering_scope.py'


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT).decode()


def runtime(url, db, boot):
    def dispatch(destination, json, _gateway_job_mode, _gateway_cancel_event):
        with requests.Session() as session:
            return post_chat(session, destination, json, connect_timeout=3, idle_timeout=20, deadline_seconds=50,
                             cancelled=_gateway_cancel_event.is_set, progress=lambda event: None)
    return SimpleNamespace(LLAMA_BASE=url, gateway_instance_id=boot, get_http_session=requests.Session,
                           http_get=requests.get, http_post=dispatch, SELECTED_ONLY_PHYSICAL_GUARDS=True,
                           GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
                           _durable_connect=lambda: sqlite3.connect(db))


def qualify(server, weights, directory):
    if sha(weights) != MODEL_DIGEST:
        raise ValueError('Expected pinned SmolLM2-135M-Instruct Q4_0 weights')
    validate_package(ROOT / 'gateway')
    revision = git('rev-parse', 'HEAD').strip()
    git('diff', '--exit-code', '--quiet', 'HEAD', '--', 'gateway', str(Path(__file__).relative_to(ROOT)))
    blob = git('rev-parse', revision + ':' + SOURCE).strip()
    source = git('cat-file', 'blob', blob)
    db = directory / 'jobs.sqlite3'
    port = free_port()
    url = f'http://127.0.0.1:{port}'
    with ExitStack() as cleanup:
        log = cleanup.enter_context((directory / 'llama.log').open('w'))
        backend = subprocess.Popen([str(server), '-m', str(weights), '--alias', MODEL, '--host', '127.0.0.1',
                                    '--port', str(port), '--ctx-size', '16384', '--parallel', '1', '--threads', '1',
                                    '--chat-template', 'chatml', '--no-warmup', '--no-webui', '--slots'], stdout=log, stderr=log)
        cleanup.callback(stop, backend)
        ready(backend, url + '/health')
        rt = runtime(url, db, 'before')
        store = EngineeringStore(rt)
        service = EngineeringService(store, GitHubEngineeringBackend(rt))
        selection = {'profile_uid': 'local', 'profile_revision': '1', 'provider_connection_id': 'loopback',
                     'provider_connection_revision': '1', 'provider_kind': 'LLAMA', 'configured_endpoint': url,
                     'requested_model_id': MODEL, 'generation_parameters': {'temperature': 0.1, 'max_tokens': 512},
                     'privacy_scope': 'repository-' + REPOSITORY, 'tool_owner': 'GATEWAY',
                     'required_capability_policy': ['SELECTED_ONLY', 'MODEL_IDENTITY', 'CONTEXT_BUDGET']}
        binding = service.prepare_binding('local:single-user', selection)['binding']
        request = {'repository': REPOSITORY, 'branch': 'feature/windows-native-benchmark-kit', 'base': 'main',
                   'source_sha': revision, 'objective': 'Explain the scope validation rules in the pinned source.',
                   'model': MODEL, 'profile_id': 'local', 'request_id': 'interrupt-read', 'task_scope': 'read',
                   'execution_binding_id': binding['binding_id']}
        task = store.create('local:single-user', request)
        job, lease, _ = store.claim(task['id'])
        # Start at the READ checkpoint with a real, pinned local Git blob.
        # No GitHub token, remote permission claim or model fallback is needed.
        job['data'].update(head_sha=revision, tree={SOURCE: {'sha': blob, 'mode': '100644'}},
                           files={SOURCE: {'sha': blob, 'read_head_sha': revision, 'content': source}},
                           source_read_progress={'schema': 'gateway.source-read-progress.v1', 'state': 'COMPLETE',
                               'head_sha': revision, 'requested_count': 1, 'completed_count': 1, 'remaining_count': 0,
                               'completed_paths': [SOURCE], 'writes_authorized_by_progress': False})
        if not store.complete(job, lease, 'READ', {}):
            raise ValueError('Lost read checkpoint')
        job, _, _ = store.claim(task['id'])
        service.artifacts.restore_stage(job)
        payload = {'model': MODEL, 'stream': False, 'messages': [
            {'role': 'user', 'content': request['objective'] + '\n' + source}]}
        pool = cleanup.enter_context(ThreadPoolExecutor(max_workers=1))
        future = pool.submit(service.execute_model, job, 'repository answerer', payload, threading.Event())
        until = time.monotonic() + 30
        while time.monotonic() < until and not future.done():
            slots = requests.get(url + '/slots', timeout=3).json()
            if any(slot['is_processing'] for slot in slots):
                backend.kill()
                backend.wait(timeout=10)
                break
            time.sleep(.01)
        else:
            if future.done():
                future.result()
            raise ValueError('No active local generation was interrupted')
        try:
            future.result(timeout=30)
        except (GatewayContractError, requests.ConnectionError) as error:
            observed_failure = getattr(error, 'code', type(error).__name__)
        else:
            raise ValueError('An interrupted response must never be accepted')
        # Drop the original owner without running the outer stage completion.
        # Reopen the journal with the inference process still dead.
        fresh = runtime(url, db, 'after')
        reopened = EngineeringStore(fresh)
        observer = EngineeringService(reopened, GitHubEngineeringBackend(fresh))
        reopened.recover()
        saved = reopened.get(task['id'], 'local:single-user')
        visible = observer.job_response(saved)
        report = visible['partial_read']
        attempts = reopened.model_attempts(job['id'])
        checks = {'killed_active_slot': backend.returncode != 0,
                  'one_selected_dispatch': len(attempts) == 1 and attempts[0]['dispatched'] is True
                      and attempts[0]['requested_model_id'] == MODEL and attempts[0]['binding_id'] == binding['binding_id'],
                  'same_job_and_selection': saved['id'] == task['id'] and saved['request']['execution_binding_id'] == binding['binding_id'],
                  'failed_inference_never_accepted': attempts[0]['state'] == 'UNKNOWN_OUTCOME'
                      and visible['model_usage']['verified_responses'] == 0 and visible['model_usage']['total_tokens'] is None,
                  'retained_reservation': visible['model_usage']['reserved_tokens'] > 0,
                  'native_operation_completed': report['verified_files'] == report['requested_files'] == 1
                      and saved['data']['read_report']['paths'] == [SOURCE] and report['head_sha'] == revision,
                  'partial_only': report['status'] == 'PARTIAL' and report['analysis_complete'] is False
                      and saved['data']['scope_verification']['delivered'] is False and saved['state'] == 'READ',
                  'private_source_excluded': source not in json.dumps(visible) and SOURCE not in json.dumps(report),
                  'no_write_or_approval': saved['approval'] is None and saved['data']['scope_verification']['repository_mutations'] == 0}
        if not all(checks.values()):
            raise ValueError(f'Incomplete interruption qualification: {checks}')
        return {'scenario': 'Interrupt local inference', 'source_revision': revision, 'end_to_end_status': 'PASSED',
                'environment': platform.system() + ' Gateway engineering service with SQLite, pinned Git source and real CPU llama.cpp',
                'scope': 'Read checkpoint through live model termination, independent source verification and job readback after database reopen. Remote source acquisition and Android are outside this run.',
                'qualifier_sha256': sha(Path(__file__)), 'gateway_manifest_sha256': sha(ROOT / 'gateway/manifest-v14.json'),
                'server_binary_sha256': sha(server), 'model_file_sha256': MODEL_DIGEST, 'model': MODEL,
                'source_blob': blob, 'observed_failure': observed_failure, 'exit': backend.returncode,
                'report': report, 'model_usage': visible['model_usage'], 'checks': checks}


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--server', required=True, type=Path)
    parser.add_argument('--weights', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        result = qualify(args.server.resolve(), args.weights.resolve(), Path(folder))
    args.output.write_text(json.dumps(result, indent=2) + '\n')
