"""Qualify requirement retention through packaged Gateway HTTP and an actual local llama.cpp model."""
import argparse
import hashlib
import json
import os
import platform
import socket
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit

import requests

ROOT = Path(__file__).resolve().parents[2]
MODEL = 'gateway-context-qualification'
MODEL_DIGEST = 'bcc3af2849ad6095af57e9b5cd43775256efdc66e306acb529172f92d0c04b03'


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def free_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]


def stop(process):
    if process.poll() is None:
        process.terminate()
    try:
        process.wait(10)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()


def ready(process, url):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline and process.poll() is None:
        try:
            if requests.get(url, timeout=1).ok:
                return
        except requests.RequestException:
            pass
        time.sleep(.15)
    raise RuntimeError('Qualification service did not become ready')


def observed_transport(upstream, observations):
    """Forward requests unchanged and observe counts and messages at the real generation boundary."""
    class Observer(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass

        def relay(self):
            path = urlsplit(self.path)
            if path.netloc or path.scheme or not self.path.startswith('/'):
                self.send_error(400)
                return
            body = self.rfile.read(int(self.headers.get('Content-Length', 0)))
            with requests.request(self.command, upstream + self.path, data=body or None,
                                  headers={'Content-Type': 'application/json'}, timeout=(4, 90),
                                  allow_redirects=False) as response:
                output = response.content
                if self.command == 'POST' and path.path == '/v1/chat/completions/input_tokens' and response.ok:
                    result = response.json()
                    observations.append(('count', result.get('input_tokens', result.get('prompt_tokens'))))
                if self.command == 'POST' and path.path == '/v1/chat/completions':
                    payload = json.loads(body)
                    observations.append(('generation', (payload.get('model'), payload['messages'])))
                self.send_response(response.status_code)
                self.send_header('Content-Type', response.headers.get('Content-Type', 'application/json'))
                self.send_header('Content-Length', str(len(output)))
                self.end_headers()
                self.wfile.write(output)

        do_GET = do_POST = relay
    return Observer


def qualify(server, weights, ref, directory):
    if sha(weights) != MODEL_DIGEST:
        raise ValueError('Expected the pinned SmolLM2-135M-Instruct Q4_0 GGUF')
    revision = subprocess.check_output(['git', 'rev-parse', '--verify', ref + '^{commit}'], cwd=ROOT, text=True).strip()
    archive = directory / 'runtime.zip'
    subprocess.run(['git', 'archive', '-o', archive, revision, '--', 'gateway'], cwd=ROOT, check=True)
    with zipfile.ZipFile(archive) as zipped:
        zipped.extractall(directory)
    evidence = {'scenario': 'Exhaust model context', 'source_revision': revision,
                'environment': platform.system() + ' packaged Gateway over HTTP with CPU llama.cpp and SmolLM2-135M-Instruct',
                'qualifier_sha256': sha(Path(__file__)), 'gateway_manifest_sha256': sha(directory / 'gateway/manifest-v14.json'),
                'model_file_sha256': MODEL_DIGEST, 'server_binary_sha256': sha(server)}
    users = [f'Requirement {n}: keep item {n} in the accepted list.' for n in range(1, 15)]
    messages = []
    for n, goal in enumerate(users):
        messages.append({'role': 'user', 'content': goal})
        if n < len(users) - 1:
            messages.append({'role': 'assistant', 'content': 'Prior source observation. ' * (350 if 1 <= n <= 8 else 1)})
    observations = []
    with ExitStack() as cleanup:
        port = free_port()
        upstream = f'http://127.0.0.1:{port}'
        log = cleanup.enter_context((directory / 'llama.log').open('w'))
        backend = subprocess.Popen([str(server), '-m', str(weights), '--alias', MODEL, '--host', '127.0.0.1',
                                    '--port', str(port), '--ctx-size', '4096', '--parallel', '1', '--threads', '1',
                                    '--chat-template', 'chatml', '--no-warmup', '--no-webui'], stdout=log, stderr=log)
        cleanup.callback(stop, backend)
        ready(backend, upstream + '/health')
        proxy = ThreadingHTTPServer(('127.0.0.1', 0), observed_transport(upstream, observations))
        cleanup.callback(proxy.server_close)
        threading.Thread(target=proxy.serve_forever, daemon=True).start()
        cleanup.callback(proxy.shutdown)
        gateway_port = free_port()
        base = f'http://127.0.0.1:{gateway_port}'
        env = {k: v for k, v in os.environ.items() if not k.startswith(('GATEWAY_', 'GH_', 'GITHUB_'))
               and k not in {'PYTHONPATH', 'MCP_CONFIG_PATH'}}
        config = directory / 'mcp.json'
        config.write_text('{"mcpServers":{}}')
        env.update(GATEWAY_HOST='127.0.0.1', GATEWAY_PORT=str(gateway_port), GATEWAY_AUTH_MODE='loopback',
                   GATEWAY_JOB_DB=str(directory / 'jobs.sqlite3'), GATEWAY_AUTH_DB=str(directory / 'auth.sqlite3'),
                   LLAMA_BASE=f'http://127.0.0.1:{proxy.server_port}', GATEWAY_INFERENCE_PROVIDER='LLAMA', MCP_CONFIG_PATH=str(config))
        log = cleanup.enter_context((directory / 'gateway.log').open('w'))
        gateway = subprocess.Popen([sys.executable, str(directory / 'gateway/gateway.py')], cwd=directory,
                                   env=env, stdout=log, stderr=log)
        cleanup.callback(stop, gateway)
        ready(gateway, base + '/gateway/live')
        caps = requests.get(base + '/v1/gateway/capabilities', params={'model': MODEL}, timeout=15)
        caps.raise_for_status()
        limits = caps.json()['selectedModel']
        headers = {'Origin': base}
        session = requests.get(base + '/gateway/session', headers=headers, timeout=5)
        session.raise_for_status()
        headers['X-Gateway-CSRF'] = session.json()['csrfToken']
        response = requests.post(base + '/v1/chat/completions', headers=headers,
                                 json={'model': MODEL, 'messages': messages, 'max_tokens': 16, 'stream': False}, timeout=(5, 120))
        completion = response.json()
        generations = [value for kind, value in observations if kind == 'generation']
        measured = []
        for kind, value in observations:
            if kind == 'generation':
                break
            if type(value) is int:
                measured.append(value)
        sent_users = [row.get('content') for row in generations[0][1] if row.get('role') == 'user'] if generations else []
        usage = completion.get('usage') or {}
        checks = {'capacity_observed': limits.get('limitsVerified') is True and limits.get('contextTokens') == 4096,
                  'original_exceeded_limit': any(count > 4096 for count in measured),
                  'compacted_before_generation': bool(measured) and measured[-1] + 16 <= 4096,
                  'single_selected_model_generation': len(generations) == 1 and generations[0][0] == MODEL and completion.get('model') == MODEL,
                  'all_user_requirements_kept_in_order': sent_users == users,
                  'completion_observed': response.ok and (usage.get('completion_tokens') or 0) > 0}
        evidence.update(checks=checks, end_to_end_status='PASSED' if all(checks.values()) else 'FAILED',
                        selected_model=MODEL, declared_context=limits.get('contextTokens'), initial_requirements=len(users),
                        observed_requirements=len(sent_users), counts_before_generation=measured,
                        physical_generations=len(generations), actual_usage=usage, http_status=response.status_code)
    return evidence


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server', type=Path, required=True, help='llama-server executable')
    parser.add_argument('--weights', type=Path, required=True, help='SmolLM2-135M-Instruct-Q4_0.gguf')
    parser.add_argument('--runtime-ref', default='HEAD')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        receipt = qualify(args.server.resolve(), args.weights.resolve(), args.runtime_ref, Path(temp))
    args.output.write_text(json.dumps(receipt, indent=2) + '\n')
    print(json.dumps(receipt))
    sys.exit(0 if receipt['end_to_end_status'] == 'PASSED' else 1)
