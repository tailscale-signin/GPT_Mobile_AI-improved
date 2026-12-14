"""Selected local-only authority for app-owned retrieval helper generations."""
from __future__ import annotations

import contextvars
import json
import os
from contextlib import contextmanager
from dataclasses import dataclass
from urllib.parse import urlsplit

import httpx
import requests

from v14.execution_binding import ExecutionBindingError
from v14.private_inference import MAX_BYTES, local_backend


_lease = contextvars.ContextVar('gateway_retrieval_local_lease', default=None)


def unavailable():
    return ExecutionBindingError('RETRIEVAL_LOCAL_ROUTE_UNAVAILABLE',
                                 'Retrieval helpers require the selected model on a verified local GGUF runtime.', 409)


def local_target(url):
    target = urlsplit(url)
    if target.username or target.password:
        raise unavailable()
    if target.hostname == 'localhost':
        target = target._replace(netloc='127.0.0.1' + (':' + str(target.port) if target.port else ''))
    return target


class LocalSession(requests.Session):
    def __init__(self, root):
        super().__init__()
        self.root = root
        self.trust_env = False

    def request(self, method, url, **kwargs):
        target, root = local_target(url), urlsplit(self.root)
        if (target.scheme, target.netloc) != (root.scheme, root.netloc) or target.username or target.password or target.fragment:
            raise unavailable()
        kwargs['allow_redirects'] = False
        kwargs['proxies'] = {}
        return super().request(method, target.geturl(), **kwargs)


def _json(client, method, url, payload=None):
    with client.stream(method, url, json=payload) as response:
        response.raise_for_status()
        body = bytearray()
        for part in response.iter_bytes():
            if len(body) + len(part) > MAX_BYTES:
                raise unavailable()
            body.extend(part)
        return json.loads(body)


def verify_model(root, model, kind):
    """Only metadata reaches the local runtime until the selected weights qualify."""
    try:
        with httpx.Client(follow_redirects=False, trust_env=False, timeout=5) as client:
            if kind == 'LLAMA':
                props = _json(client, 'GET', root + '/props')
                path = props.get('model_path')
                if not isinstance(path, str) or not path.lower().endswith('.gguf') or '://' in path:
                    raise unavailable()
                models = _json(client, 'GET', root + '/v1/models')['data']
                if len(models) != 1 or models[0]['id'] != model:
                    raise unavailable()
            elif kind == 'OLLAMA':
                import re
                catalog = _json(client, 'GET', root + '/api/tags')['models']
                matches = [item for item in catalog if isinstance(item, dict) and item.get('name') == model]
                if len(matches) != 1:
                    raise unavailable()
                item = matches[0]
                if (model.endswith((':cloud', '-cloud')) or item.get('remote_host') or item.get('remote_model')
                        or not re.fullmatch(r'(?:sha256:)?[0-9a-f]{64}', item.get('digest', ''))
                        or item.get('details', {}).get('format') != 'gguf' or item.get('size', 0) <= 0):
                    raise unavailable()
                show = _json(client, 'POST', root + '/api/show', {'model': model})
                if (show.get('remote_host') or show.get('remote_model') or show.get('details', {}).get('format') != 'gguf'
                        or not show.get('model_info', {}).get('general.architecture')):
                    raise unavailable()
            else:
                raise unavailable()
    except (ValueError, KeyError, IndexError, TypeError, AttributeError, RecursionError, httpx.HTTPError) as error:
        raise unavailable() from error


@dataclass
class LocalLease:
    root: str
    model: str
    kind: str
    session: LocalSession


@contextmanager
def retrieval_local_scope(base, model, provider=None, *, enabled):
    if not enabled:
        yield
        return
    try:
        root = local_backend(base)
        kind = str(provider or os.getenv('GATEWAY_INFERENCE_PROVIDER', 'LLAMA')).upper()
        if not isinstance(model, str) or not model or kind not in {'LLAMA', 'OLLAMA'}:
            raise unavailable()
        verify_model(root, model, kind)
    except (ValueError, TypeError, AttributeError) as error:
        raise unavailable() from error
    with LocalSession(root) as session:
        marker = _lease.set(LocalLease(root, model, kind, session))
        try:
            yield
        finally:
            _lease.reset(marker)


def local_http_session():
    current = _lease.get()
    return current.session if current else None


def verify_local_dispatch(url, payload):
    current = _lease.get()
    if current is None:
        return
    target, root = local_target(url), urlsplit(current.root)
    if ((target.scheme, target.netloc) != (root.scheme, root.netloc) or target.query or target.fragment
            or target.path not in {'/v1/chat/completions', '/chat/completions', '/completion', '/completions'}
            or not isinstance(payload, dict) or payload.get('model') != current.model):
        raise unavailable()
    # Admission may have waited while the runtime or model was replaced.
    verify_model(current.root, current.model, current.kind)
