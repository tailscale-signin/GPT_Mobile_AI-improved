"""Qualify bounded output on a real loopback Gateway reading an immutable public GitHub blob."""
import argparse
import base64
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import time
import uuid

import requests


ROOT = Path(__file__).resolve().parents[2]
REPO = 'tailscale-signin/GPT_Mobile_AI-improved'
SOURCE = 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/tool/RepositoryGraphTool.kt'


def startup_evidence(path):
    """Preserve bounded failure categories, never the raw logs or credentials."""
    import re
    try:
        with path.open('rb') as source:
            source.seek(0, 2)
            source.seek(max(0, source.tell() - 16384))
            tail = source.read().decode('utf-8', errors='replace')
    except OSError:
        return 'startup_log_unavailable'
    if 'Package hash mismatch:' in tail:
        return 'package_hash_mismatch'
    if 'Incomplete or incompatible v14 manifest' in tail:
        return 'package_manifest_incomplete'
    exceptions = re.findall(r'^([a-zA-Z_][a-zA-Z0-9_.]{0,100}(?:Error|Exception)):', tail, re.MULTILINE)
    permitted = {'ImportError', 'ModuleNotFoundError', 'PermissionError', 'FileNotFoundError',
                 'OSError', 'ValueError', 'RuntimeError', 'TypeError', 'AttributeError',
                 'SyntaxError', 'TimeoutError', 'sqlite3.OperationalError'}
    return exceptions[-1] if exceptions and exceptions[-1] in permitted else 'startup_failure'


@contextmanager
def gateway(work):
    with socket.socket() as reservation:
        reservation.bind(('127.0.0.1', 0))
        port = reservation.getsockname()[1]
    config = work / 'mcp.json'
    config.write_text('{"mcpServers":{}}', encoding='utf-8')
    env = dict(os.environ, GATEWAY_PORT=str(port), GATEWAY_HOST='127.0.0.1', GATEWAY_AUTH_MODE='loopback',
               GATEWAY_PUBLIC_REPOSITORY_MAPS='true', GATEWAY_JOB_DB=str(work / 'jobs.sqlite3'),
               GATEWAY_AUTH_DB=str(work / 'auth.sqlite3'), MCP_CONFIG_PATH=str(config), LLAMA_BASE='http://127.0.0.1:1')
    base = f'http://127.0.0.1:{port}'
    with (work / 'service.log').open('a') as log, requests.Session() as client:
        client.trust_env = False
        process = subprocess.Popen([sys.executable, str(ROOT / 'gateway/gateway.py')], cwd=work, env=env, stdout=log, stderr=log)
        try:
            deadline = time.monotonic() + 25
            while time.monotonic() < deadline:
                if process.poll() is not None:
                    raise RuntimeError(f'Gateway exited before readiness (exit={process.returncode}; {startup_evidence(work / "service.log")})')
                try:
                    if client.get(base + '/gateway/live', timeout=.5).status_code == 200:
                        break
                except requests.ConnectionError:
                    pass
                time.sleep(.1)
            else:
                raise TimeoutError('Gateway startup deadline exceeded: ' + startup_evidence(work / 'service.log'))
            yield client, base + '/v1/gateway/engineering/graph'
        finally:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()


def qualify(revision):
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway'], cwd=ROOT, check=True)
    resolved = subprocess.check_output(['git', 'rev-parse', '--verify', '--end-of-options', revision + '^{commit}'], cwd=ROOT, text=True).strip()
    raw = subprocess.check_output(['git', 'cat-file', 'blob', resolved + ':' + SOURCE], cwd=ROOT)
    digest = hashlib.sha1(f'blob {len(raw)}\0'.encode() + raw).hexdigest()
    request = {'action': 'public_source', 'provider': 'github', 'repository': REPO,
               'path': SOURCE, 'commit_sha': resolved}
    pages = []
    assembled = bytearray()
    with tempfile.TemporaryDirectory() as temp:
        for restart in (False, True):
            with gateway(Path(temp)) as (client, endpoint):
                while len(assembled) < len(raw):
                    offset = len(assembled)
                    request.update(offset=offset, public_request_id=str(uuid.uuid4()))
                    if offset:
                        request['blob_sha'] = digest
                    with client.post(endpoint, json=request, stream=True, timeout=(5, 45)) as response:
                        if response.status_code != 200:
                            raise RuntimeError(f'Gateway returned {response.status_code}: {response.text[:240]}')
                        wire = bytearray()
                        for chunk in response.iter_content(2048):
                            wire.extend(chunk)
                            if len(wire) > 16000:
                                raise ValueError('Page exceeded the client response budget')
                    page = json.loads(wire)
                    part = base64.b64decode(page['content'], validate=True)
                    end = offset + len(part)
                    if (not 0 < len(part) <= 8192 or part != raw[offset:end] or page['offset'] != offset
                            or page['next_offset'] != (end if end < len(raw) else None) or page['bytes'] != len(raw)
                            or page['blob_sha'] != digest or any(page[k] != request[k] for k in ('repository', 'path', 'commit_sha', 'provider'))):
                        raise ValueError('Invalid page identity, progress or continuation')
                    assembled.extend(part)
                    pages.append({'offset': offset, 'source_bytes': len(part), 'response_bytes': len(wire)})
                    if not restart:
                        break
    if assembled != raw or len(pages) < 3:
        raise ValueError('A multi-page source was not fully reassembled')
    return {'scenario': 'Handle oversized tool output', 'end_to_end_status': 'PASSED',
            'environment': 'Linux, real Gateway and HTTP client on loopback, live anonymous GitHub',
            'source_revision': subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip(),
            'qualifier_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
            'input_revision': resolved, 'path': SOURCE, 'blob_sha': digest, 'sha256': hashlib.sha256(raw).hexdigest(),
            'complete_bytes': len(assembled), 'client_response_limit': 16000, 'restart_after_page': 1, 'pages': pages,
            'scope': 'Public source evidence over the Gateway HTTP endpoint; the next request resumes with its byte offset and blob identity after the service restarts.'}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--revision', required=True, help='A public revision available in this checkout')
    print(json.dumps(qualify(parser.parse_args().revision), indent=2))
