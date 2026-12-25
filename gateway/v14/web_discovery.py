"""One metered search path for operator-approved providers."""
import json
import os
from urllib.parse import urlsplit

import httpx

from gateway_multisearch import search_shape
from v14.exclusive_tools import catalog, configured_names, dispatch_binding
from v14.execution_binding import ExecutionBindingError
from v14.research import merge
from v14.web_crawl_policy import WebError

ATTEMPTS = {'instant': 2, 'medium': 2, 'high': 3, 'extra_high': 4, 'pro': 6}


def searxng_address():
    """Optional operator-configured local service, never a model-supplied URL."""
    value = os.getenv('WEB_INTELLIGENCE_SEARXNG', '')
    try:
        url = urlsplit(value)
        if (url.scheme in ('http', 'https') and url.hostname in ('127.0.0.1', '::1')
                and url.port and url.netloc in (f'127.0.0.1:{url.port}', f'[::1]:{url.port}')
                and url.path in ('', '/') and not url.query and not url.fragment):
            return f'{url.scheme}://{url.netloc}/search'
    except ValueError:
        pass
    return None


def search_configured():
    # A configuration hint only. Recheck schema and binding on every dispatch.
    try:
        return bool(searxng_address() or configured_names())
    except ExecutionBindingError:
        return False


def searxng(endpoint, query, stop):
    with httpx.Client(timeout=6, trust_env=False, follow_redirects=False) as client:
        with client.stream('POST', endpoint, data={'q': query, 'format': 'json'},
                           headers={'Accept-Encoding': 'identity'}) as response:
            if response.status_code != 200 or response.headers.get('content-encoding', 'identity') != 'identity':
                return []
            body = bytearray()
            for block in response.iter_bytes(chunk_size=32768):
                if stop():
                    raise WebError('CANCELLED')
                if len(body) + len(block) > 1024 * 1024:
                    return []
                body.extend(block)
    parsed = json.loads(body)
    items = parsed.get('results') if isinstance(parsed, dict) else None
    if not isinstance(items, list):
        return []
    return [{'url': item.get('url'), 'title': item.get('title', ''), 'snippet': item.get('content', '')}
            for item in items[:100] if isinstance(item, dict)]


class Cancellation:
    def __init__(self, cancelled):
        self.is_set = cancelled


def search(runtime, query, cancelled):
    if cancelled():
        raise WebError('CANCELLED')
    level = getattr(cancelled, 'level', 'high')
    requested = min(100, max(1, getattr(cancelled, 'max_sources', 10)))
    providers = []
    if endpoint := searxng_address():
        providers.append(('local.searxng', endpoint, None))
    # Single dispatch avoids expanding an approved name to other installed providers.
    if approved := configured_names():
        definitions, bindings = catalog(runtime)
        for name, definition in definitions.items():
            if name not in approved:
                continue
            shape = search_shape(definition)
            if not shape:
                continue
            _, query_key, props, required = shape
            args = {k: props[k]['default'] for k in required if k in props and 'default' in props[k]}
            args[query_key] = query
            if set(required) <= args.keys():
                providers.append((name, args, bindings[name]))
    if not providers:
        raise WebError('SEARCH_REQUIRES_CONFIGURED_PROVIDER')
    order, outcomes = [], {}
    for name, args, binding in providers[:ATTEMPTS.get(level, 2)]:
        if cancelled():
            raise WebError('CANCELLED')
        if hasattr(cancelled, 'reserve'):
            cancelled.reserve()
        try:
            if binding is None:
                result = searxng(args, query, cancelled)
            else:
                marker = dispatch_binding.set((name, binding))
                try:
                    result = runtime._execute_mcp_tool_single(name, args, cancel_event=Cancellation(cancelled))
                finally:
                    dispatch_binding.reset(marker)
        except ExecutionBindingError:
            raise WebError('SEARCH_BINDING_CHANGED') from None
        except (OSError, ValueError, RuntimeError, httpx.HTTPError, RecursionError):
            continue
        if cancelled():
            raise WebError('CANCELLED')
        if isinstance(result, dict) and (result.get('error') or result.get('isError')):
            continue
        order.append(name)
        outcomes[name] = {'status': 'completed', 'result': result}
        if level == 'instant' and len(merge(outcomes, order, total=requested)) >= requested:
            break
    results = merge(outcomes, order, contribution=min(100, max(10, requested * 2)),
                    total=min(100, max(4, requested * 2)))
    if not results:
        raise WebError('SEARCH_UNAVAILABLE')
    return [dict(item, evidenceType='search_snippet', engine=item['foundBy'][0]) for item in results]
