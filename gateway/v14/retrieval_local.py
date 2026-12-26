"""Pinned local inference sessions for retrieval, chat and engineering."""
from __future__ import annotations

import contextvars
import json
import os
import re
from contextlib import contextmanager
from dataclasses import dataclass
from urllib.parse import urlencode, urlsplit

import httpx
import requests

from v14.execution_binding import ExecutionBindingError
from v14.private_inference import MAX_BYTES, local_backend


_lease = contextvars.ContextVar('gateway_retrieval_local_lease', default=None)
_bound_session = contextvars.ContextVar('gateway_bound_local_session', default=None)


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


@contextmanager
def bound_local_scope(route, binding):
    """Pin metadata, tokenizer and generation requests to the same local origin."""
    if 'LOCAL_ONLY' not in binding['required_capability_policy']:
        yield
        return
    try:
        root = local_backend(route['endpoint'])
        if binding['requested_model_id'].lower().endswith((':cloud', '-cloud')):
            raise ValueError()
    except (TypeError, ValueError) as error:
        raise ExecutionBindingError('EXECUTION_PRIVACY_BLOCKED', 'The selected model requires a local backend.') from error
    with LocalSession(root) as session:
        token = _bound_session.set(session)
        try:
            yield
        finally:
            _bound_session.reset(token)


def bound_local_session():
    return _bound_session.get()


def _local_llama_allocation(props):
    path = props.get('model_path')
    return (isinstance(path, str) and path.lower().endswith('.gguf')
            and '://' not in path and not path.startswith(('//', '\\\\'))
            and not props.get('remote_host') and not props.get('remote_model'))


def local_llama_weights(rows, model, props):
    """Router catalogues need a unique exact entry and a model-scoped allocation."""
    matches = [item for item in rows if item['id'] == model]
    identity = props.get('model_alias') or props.get('model_id')
    return (len(matches) == 1 and (identity == model or not identity and len(rows) == 1)
            and _local_llama_allocation(props)
            and not matches[0].get('remote_host') and not matches[0].get('remote_model'))


def local_ollama_digest(catalog, model):
    matches = [item for item in catalog if isinstance(item, dict) and item.get('name') == model]
    if len(matches) != 1 or model.lower().endswith((':cloud', '-cloud')):
        return None
    item = matches[0]
    digest = item.get('digest')
    if (item.get('remote_host') or item.get('remote_model') or not isinstance(digest, str)
            or not re.fullmatch(r'(?:sha256:)?[0-9a-f]{64}', digest)
            or not isinstance(item.get('details'), dict) or item['details'].get('format') != 'gguf'
            or type(item.get('size')) is not int or item['size'] <= 0):
        return None
    return digest.removeprefix('sha256:')


def local_ollama_weights(show):
    return (not show.get('remote_host') and not show.get('remote_model')
            and isinstance(show.get('details'), dict) and show['details'].get('format') == 'gguf'
            and isinstance(show.get('model_info'), dict) and bool(show['model_info'].get('general.architecture')))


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
                query = urlencode({'model': model, 'autoload': 'false'})
                props = _json(client, 'GET', root + '/props?' + query)
                if not _local_llama_allocation(props):
                    raise unavailable()
                models = _json(client, 'GET', root + '/v1/models')['data']
                if not local_llama_weights(models, model, props):
                    raise unavailable()
            elif kind == 'OLLAMA':
                catalog = _json(client, 'GET', root + '/api/tags')['models']
                if not local_ollama_digest(catalog, model):
                    raise unavailable()
                show = _json(client, 'POST', root + '/api/show', {'model': model})
                if not local_ollama_weights(show):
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
    return current.session if current else bound_local_session()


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
