"""Owner-selected web restrictions. Query and model arguments never loosen a filter."""
from datetime import date, datetime, timezone
import json
import os
import re
from contextlib import nullcontext
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from v14.web_crawl_policy import WebError, crawl_identity

_KEYS = {'forceSearch', 'safeSearch', 'allowSearch', 'allowRead', 'includeDomains', 'excludeDomains', 'dateFrom', 'dateTo',
         'includeUndated', 'timeZone', 'allowedLinks', 'language', 'region', 'maxPages', 'maxWorkers', 'maxCostMicrousd', 'queryOverride', 'retainPerformance'}
_SAFE = ('OFF', 'MODERATE', 'STRICT')
_CONTEXT = [('language', ('language', 'search_lang', 'lang')), ('region', ('region', 'country'))]


def _host(value):
    if not isinstance(value, str) or not value or len(value) > 253:
        raise ValueError
    name = value.rstrip('.').encode('idna').decode('ascii').lower()
    if any(not re.fullmatch('[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?', part) for part in name.split('.')):
        raise ValueError
    return name


def _zone(name):
    return timezone.utc if name in ('UTC', 'Etc/UTC', 'Z') else ZoneInfo(name)


def _link(url):
    # Android normalizes the host, drops fragments and supplies the root path.
    # Do not use crawl_identity as the lookup key, as it removes tracking parameters.
    parsed = urlsplit(url)
    base = url.split('#', 1)[0]
    return 'https://' + parsed.netloc.lower() + (parsed.path or '/') + ('?' + parsed.query if '?' in base else '')


def normalize(filters):
    if filters is None:
        return {}
    try:
        if not isinstance(filters, dict) or set(filters) - _KEYS:
            raise ValueError
        result = dict(filters)
        if result.get('safeSearch', 'MODERATE') not in _SAFE:
            raise ValueError
        for k in ('allowSearch', 'allowRead', 'includeUndated', 'forceSearch', 'retainPerformance'):
            if k in result and type(result[k]) is not bool:
                raise ValueError
        for k in ('includeDomains', 'excludeDomains'):
            if k in result:
                if not isinstance(result[k], list) or len(result[k]) > 64:
                    raise ValueError
                result[k] = list(dict.fromkeys(_host(x) for x in result[k]))
        for k in ('dateFrom', 'dateTo'):
            if k in result and date.fromisoformat(result[k]).isoformat() != result[k]:
                raise ValueError
        if result.get('dateFrom', '') > result.get('dateTo', '9999-12-31'):
            raise ValueError
        if 'timeZone' in result:
            if not isinstance(result['timeZone'], str) or len(result['timeZone']) > 96:
                raise ValueError
            _zone(result['timeZone'])
        for k, pattern in [('language', r'[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,8}){0,3}'), ('region', r'[A-Za-z]{2}')]:
            if k in result and not re.fullmatch(pattern, result[k]):
                raise ValueError
        for k, low, high in [('maxWorkers', 1, 8), ('maxPages', 1, 100), ('maxCostMicrousd', 0, 2**63 - 1)]:
            if k in result and (type(result[k]) is not int or not low <= result[k] <= high):
                raise ValueError
        if 'allowedLinks' in result:
            links = result['allowedLinks']
            if (not isinstance(links, list) or len(links) > 100 or
                    any(not crawl_identity(x) for x in links) or sum(map(len, links)) > 16000):
                raise ValueError
            result['allowSearch'] = False
            result['allowedLinks'] = list(dict.fromkeys(_link(x) for x in links))
        if result.get('forceSearch') and not result.get('allowSearch', True):
            raise ValueError
        if 'queryOverride' in result:
            query = result['queryOverride']
            if (not isinstance(query, str) or not 1 <= len(query.strip()) <= 4000 or
                    not result.get('allowSearch', True) or any(ord(c) < 32 and c not in '\r\n\t' for c in query)):
                raise ValueError
            result['queryOverride'] = query.strip()
        return result
    except (TypeError, ValueError, ZoneInfoNotFoundError, OSError, UnicodeError):
        raise WebError('INVALID_WEB_FILTERS') from None


def site_allowed(url, filters):
    if 'allowedLinks' in filters and (not crawl_identity(url) or _link(url) not in filters['allowedLinks']):
        return False
    if not (filters.get('includeDomains') or filters.get('excludeDomains')):
        return True
    try:
        if not crawl_identity(url):
            return False
        host = _host(urlsplit(url).hostname)
    except (ValueError, UnicodeError):
        return False

    def matches(domain):
        return host == domain or host.endswith('.' + domain)
    included = filters.get('includeDomains', [])
    return (not included or any(map(matches, included))) and not any(map(matches, filters.get('excludeDomains', [])))


def accept(row, filters):
    if not filters:
        return True
    if not isinstance(row, dict) or not isinstance(row.get('url'), str) or not site_allowed(row['url'], filters):
        return False
    if not (filters.get('dateFrom') or filters.get('dateTo') or not filters.get('includeUndated', True)):
        return True
    value = row.get('publishedDate', '')
    try:
        if len(value) == 10:
            observed = date.fromisoformat(value)
        else:
            stamp = datetime.fromisoformat(value)
            zone = _zone(filters.get('timeZone', 'UTC'))
            observed = stamp.astimezone(zone).date() if stamp.tzinfo else stamp.date()
        return filters.get('dateFrom', '') <= observed.isoformat() <= filters.get('dateTo', '9999-12-31')
    except (TypeError, ValueError, OverflowError):
        return filters.get('includeUndated', True)


def price(name):
    """Only the built-in loopback adapter has a default cost. Respect explicit overrides."""
    try:
        prices = json.loads(os.getenv('WEB_INTELLIGENCE_SEARCH_LIMITS', '{}'))
        if not isinstance(prices, dict):
            return None
        amount = prices.get(name, 0 if name == 'local.searxng' else None)
        return amount if type(amount) is int and 0 <= amount <= 500000 else None
    except (ValueError, RecursionError):
        return None


def _field(props, names):
    return next((k for k in names if isinstance(props.get(k), dict) and props[k].get('type') == 'string'), None)


def provider_options(props, filters):
    """Use advertised values only. Reject unsupported options before spending a provider call."""
    if not filters:
        return {}
    result = {}
    safe = filters.get('safeSearch', 'MODERATE')
    key = _field(props, ('safeSearch', 'safe_search', 'safesearch'))
    if key:
        options = props[key].get('enum', ['off', 'moderate', 'strict'])
        if not isinstance(options, list):
            return None
        value = next((v for v in options if isinstance(v, str) and v.upper() == safe), None)
        if value is None:
            return None
        result[key] = value
    elif safe != 'MODERATE':
        return None
    for field, names in _CONTEXT:
        if field in filters:
            key = _field(props, names)
            if not key:
                return None
            choices = props[key].get('enum', [filters[field]])
            if not isinstance(choices, list) or filters[field] not in choices:
                return None
            result[key] = filters[field]
    return result


def support(name, props=None):
    if props is None:
        row = dict(safeSearch=list(_SAFE), language=True, region=False)
    else:
        row = dict(safeSearch=[v for v in _SAFE if provider_options(props, {'safeSearch': v}) is not None])
        for key, names in _CONTEXT:
            field = _field(props, names)
            row[key] = bool(field)
            if field and 'enum' in props[field]:
                choices = props[field]['enum']
                row[key + 'Values'] = [x for x in choices if isinstance(x, str) and len(x) <= 32][:100] if isinstance(choices, list) else []
    maximum = price(name)
    if maximum is not None:
        row['maxCostMicrousd'] = maximum
    return row


def metering():
    return dict(searchRequests=0, providerReservedMicrousd=0, providerCostUnknown=False, retryCount=0)


def reserve_provider(stop, name, filters):
    """Record the reservation before I/O and retain uncertain charges after a failure."""
    mutex = getattr(stop, 'mutex', None)
    with mutex if hasattr(type(mutex), '__enter__') else nullcontext():
        return _reserve_provider(stop, name, filters)


def _reserve_provider(stop, name, filters):
    job = getattr(stop, 'job', None)
    if not isinstance(job, dict):
        job = {}
    amount = price(name)
    cap = filters.get('maxCostMicrousd')
    total = job.get('providerReservedMicrousd', 0) + job.get('reservedCostMicrousd', 0)
    if cap is not None and (amount is None or total + amount > cap):
        return False
    if hasattr(stop, 'reserve'):
        stop.reserve()
    job['searchRequests'] = job.get('searchRequests', 0) + 1
    if amount is None:
        job['providerCostUnknown'] = True
    else:
        job['providerReservedMicrousd'] = job.get('providerReservedMicrousd', 0) + amount
    if hasattr(stop, 'checkpoint'):
        stop.checkpoint()
    return True
