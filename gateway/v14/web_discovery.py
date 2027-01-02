"""One metered search path for operator-approved providers."""
import json
import os
import socket
import time
from urllib.parse import urlsplit

import httpx

from gateway_multisearch import search_shape
from v14.exclusive_tools import catalog, configured_names, dispatch_binding
from v14.exclusive_contract import physical_observer
from v14.execution_binding import ExecutionBindingError
from v14.research import merge
from v14 import web_filters
from v14.web_crawl_policy import CrawlControl, WebError, crawl_identity
from v14.web_performance import WebPerformance, context as performance_context, key as performance_key, quality, failure_outcome

ATTEMPTS = {'instant': 2, 'fast': 2, 'medium': 2, 'high': 3, 'extra_high': 4, 'pro': 6, 'ultra': 6}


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


def _search_arguments(definition, query, filters=None):
    """Search can supply the query and declared defaults, never a guessed filter."""
    shape = search_shape(definition)
    if not shape:
        return None
    _, query_key, props, required = shape
    args = {k: props[k]['default'] for k in required if k in props and 'default' in props[k]}
    options = web_filters.provider_options(props, filters)
    if options is None:
        return None
    args.update(options)
    args[query_key] = query
    return args if set(required) <= args.keys() else None


def has_search_provider(approved, definitions):
    return bool(searxng_address() or any(
        item['function']['name'] in approved and _search_arguments(item, '') is not None
        for item in definitions))


def search_configured(runtime=None):
    """Passive hint only. Never start discovery or invoke a provider during a capability read."""
    try:
        approved = configured_names()
        if not approved:
            return bool(searxng_address())
        cache = getattr(runtime, 'gateway_catalogue', None)
        definitions = getattr(runtime, 'mcp_tools_cache', None) or ()
        # Exclusive admission requires every configured read tool to be bound.
        if cache is None or not cache.task_readiness(sorted(approved))['ready']:
            return False
        return has_search_provider(approved, definitions)
    except (OSError, ValueError, RuntimeError):
        return False


def filter_routes(runtime):
    """Describe compatible choices without exposing engine names or initiating discovery."""
    if not search_configured(runtime):
        return []
    rows = [web_filters.support('local.searxng')] if searxng_address() else []
    approved = configured_names()
    for item in getattr(runtime, 'mcp_tools_cache', None) or ():
        shape = search_shape(item)
        if shape and shape[0] in approved and _search_arguments(item, '') is not None:
            row = web_filters.support(shape[0], shape[2])
            if row not in rows:
                rows.append(row)
    return rows


def searxng(endpoint, query, stop):
    data = {'q': query, 'format': 'json'}
    filters = getattr(stop, 'web_filters', None)
    if isinstance(filters, dict) and filters:
        data['safesearch'] = {'OFF': '0', 'MODERATE': '1', 'STRICT': '2'}[filters.get('safeSearch', 'MODERATE')]
        if filters.get('language'):
            data['language'] = filters['language']
    deadline = getattr(stop, 'deadline', None)
    remaining = deadline - time.monotonic() if type(deadline) in (int, float) else 6
    if remaining <= 0 or stop():
        raise WebError('CANCELLED')
    with httpx.Client(timeout=max(.01, min(6, remaining)), trust_env=False, follow_redirects=False) as client:
        with client.stream('POST', endpoint, data=data,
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
    return [{'url': item.get('url'), 'title': item.get('title', ''), 'snippet': item.get('content', ''),
             'publishedDate': item.get('publishedDate')}
            for item in items[:100] if isinstance(item, dict)]


class Cancellation:
    def __init__(self, cancelled):
        self.is_set = cancelled


def _spread_hosts(rows):
    """Keep the best eligible page from each host first, preserving original ranks and attribution."""
    first, rest, hosts = [], [], set()
    for row in rows:
        identity = crawl_identity(row['url'])
        host = urlsplit(identity).hostname.removeprefix('www.') if identity else None
        if host and host not in hosts:
            first.append(row)
            hosts.add(host)
        else:
            rest.append(row)
    return first, rest


def search(runtime, query, cancelled):
    if cancelled():
        raise WebError('CANCELLED')
    level = getattr(cancelled, 'level', 'high')
    requested = min(100, max(1, getattr(cancelled, 'max_sources', 10)))
    filters = getattr(cancelled, 'web_filters', None)
    filters = filters if isinstance(filters, dict) else {}
    if not filters.get('allowSearch', True):
        raise WebError('WEB_SEARCH_DISABLED')
    query = filters.get('queryOverride', query)
    job = cancelled.job if isinstance(cancelled, CrawlControl) else None

    def combined(*args, **kwargs):
        return merge(*args, **kwargs, accept=lambda row: web_filters.accept(row, filters),
                     page_identity=crawl_identity if job is not None else None)

    def diverse_pages():
        # Spread across hosts before applying the combined result window. Each engine
        # still contributes at most 100, and the original provider ranks stay intact.
        return _spread_hosts(combined(outcomes, order, contribution=100, total=100 * len(order)))

    providers = []
    if not filters.get('region') and (endpoint := searxng_address()):
        providers.append(('local.searxng', endpoint, None))
    # Single dispatch avoids expanding an approved name to other installed providers.
    if approved := configured_names():
        definitions, bindings = catalog(runtime)
        observer = physical_observer.get()
        if observer is not None:
            accepted = observer[0].get('permissions', {}).get('tools', {})
            if any(name not in accepted or accepted[name] != bindings.get(name) for name in approved):
                raise WebError('SEARCH_BINDING_CHANGED')
        for name, definition in definitions.items():
            if name not in approved:
                continue
            args = _search_arguments(definition, query, filters)
            if args is not None:
                providers.append((name, args, bindings[name]))
    if not providers:
        raise WebError('SEARCH_REQUIRES_CONFIGURED_PROVIDER')
    root = getattr(cancelled, 'parent', cancelled)
    scope = {name: binding or args for name, args, binding in providers}
    mutex = getattr(root, 'mutex', None)
    if hasattr(type(mutex), '__enter__'):
        with mutex:
            accepted = getattr(root, 'discovery_bindings', None)
            if accepted is not None and accepted != scope:
                raise WebError('SEARCH_BINDING_CHANGED')
            root.discovery_bindings = scope
    performance = getattr(getattr(cancelled, 'service', None), 'performance', None)
    if not isinstance(performance, WebPerformance):
        performance = None
    owner = getattr(cancelled, 'owner', None)
    permitted = getattr(cancelled, 'learning_allowed', lambda: False)

    def route(provider):
        name, args, binding = provider
        modes = {k: args[k] for k in ('mode', 'type', 'search_depth') if isinstance(args, dict) and k in args}
        endpoint = args if isinstance(args, str) else ''
        return performance_key('engine', name, binding or endpoint, modes, performance_context(filters))

    if level == 'instant' and performance is not None:
        def priority(provider):
            rank = performance.rank(owner, route(provider), permitted)
            # Preserve the configured order for unseen providers. Equal learned
            # priors use a stable name across changing discovery catalog order.
            return rank, provider[0] if rank[0] == 0 else ''
        providers.sort(key=priority)
    order, outcomes = [], {}
    attempted = 0
    for name, args, binding in providers:
        if attempted >= ATTEMPTS.get(level, 2):
            break
        if cancelled():
            raise WebError('CANCELLED')
        if binding is None and searxng_address() != args:
            raise WebError('SEARCH_BINDING_CHANGED')
        if job is not None:
            remaining = job['maxPhysicalRequests'] - job['physicalRequests']
            # Keep the last request for a page, plus a robots check if possible.
            # Standalone searches have no acquisition phase and retain their full budget.
            if remaining <= 2 and combined(outcomes, order, total=1):
                break
            if remaining <= 1:
                raise WebError('PHYSICAL_BUDGET_EXHAUSTED')
        try:
            if not web_filters.reserve_provider(cancelled, name, filters):
                continue
        except WebError as error:
            if error.code == 'PHYSICAL_BUDGET_EXHAUSTED' and combined(outcomes, order, total=1):
                break
            raise
        attempted += 1
        ticket = performance.begin(owner, route((name, args, binding)), permitted) if performance else None
        started = time.monotonic()

        cached = False

        def observe(outcome, value=0):
            if performance and not cached:
                performance.record(ticket, outcome, (time.monotonic() - started) * 1000, value, level=level)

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
        except WebError as error:
            observe('timeout' if error.code == 'CANCELLED' and time.monotonic() >= getattr(cancelled, 'deadline', float('inf'))
                    else failure_outcome(error.code))
            raise
        except (socket.gaierror, httpx.ConnectError):
            continue  # Local connectivity cannot establish a provider quality failure.
        except (OSError, ValueError, RuntimeError, httpx.HTTPError, RecursionError):
            observe('failure')
            continue
        if isinstance(result, dict):
            cached = any(isinstance(part, dict) and any(part.get(k) is True for k in ('cacheHit', 'cached', 'cachedFailure'))
                         for part in (result, result.get('structuredContent'), result.get('receipt')))
        if cancelled():
            observe('timeout' if time.monotonic() >= getattr(cancelled, 'deadline', float('inf')) else 'cancelled')
            raise WebError('CANCELLED')
        if isinstance(result, dict) and (result.get('error') or result.get('isError')):
            error = result.get('error') or {}
            code = error.get('code', '') if isinstance(error, dict) else ''
            observe(failure_outcome(code))
            continue
        order.append(name)
        outcomes[name] = {'status': 'completed', 'result': result}
        measured = combined({name: outcomes[name]}, [name], total=100)
        useful = max((quality(query, row) for row in measured), default=0)
        observe('useful' if useful >= 65 else 'irrelevant' if measured else 'empty', useful)
        if (level == 'instant' and len(combined(outcomes, order, total=requested)) >= requested
                and any(quality(query, row) >= 65 for row in combined(outcomes, order, total=requested))):
            break
        if level == 'ultra':
            # Do not spend the rest of the allowance once distinct hosts cover the request.
            first, _ = diverse_pages()
            if len(first) >= requested:
                break
    if not attempted:
        raise WebError('SEARCH_COST_UNAVAILABLE_OR_EXHAUSTED')
    limit = min(100, max(4, requested * 2))
    if level == 'ultra':
        first, rest = diverse_pages()
        results = (first + rest)[:limit]
    else:
        results = combined(outcomes, order, contribution=min(100, max(10, requested * 2)), total=limit)
    if not results:
        raise WebError('SEARCH_UNAVAILABLE')
    return [dict(item, evidenceType='search_snippet', engine=item['foundBy'][0]) for item in results]
