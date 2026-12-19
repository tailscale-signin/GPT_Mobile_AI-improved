"""Bounded REST collection reads using the transport's GitHub continuation links."""
import hashlib
import json
import re
from urllib.parse import parse_qsl, urlencode, urlsplit

from requests.utils import parse_header_links


def next_query(link, original, query, size, page, *, pagination_parameters=frozenset({'page', 'after', 'before'}), api_origin='https://api.github.com'):
    if not pagination_parameters or not set(pagination_parameters) <= {'page', 'after', 'before', 'cursor', 'since'}:
        raise ValueError('Unsupported GitHub pagination parameter contract')
    if not link:
        return None
    entries = parse_header_links(link)
    if not entries or any(not entry.get('rel') or not entry.get('url') for entry in entries):
        raise ValueError('Malformed GitHub pagination links')
    following = [entry['url'] for entry in entries if 'next' in entry['rel'].split()]
    if not following:
        return None
    if len(following) != 1:
        raise ValueError('Ambiguous GitHub continuation')
    target = urlsplit(following[0])
    # GitHub may canonicalize /repos/owner/name to /repositories/123. Only
    # pagination parameters are replayed on the caller's original resource.
    from v14.github_origins import GitHubOrigins
    origin = urlsplit(GitHubOrigins.from_endpoint(api_origin).rest)
    alias = re.fullmatch(r'/repos/[^/]+/[^/]+(/.*)?', original.path)
    expected_path = origin.path + original.path
    same_path = target.path == expected_path or (
        alias and re.fullmatch(re.escape(origin.path) + r'/repositories/[1-9][0-9]*' + re.escape(alias[1] or ''), target.path))
    if target.scheme != 'https' or target.netloc != origin.netloc or target.username or target.password or target.fragment or not same_path:
        raise ValueError('GitHub continuation changed its resource')
    params = parse_qsl(target.query, keep_blank_values=True)
    controls = [(key, value) for key, value in params if key in pagination_parameters]
    sizes = [value for key, value in params if key == 'per_page']
    filters = [(key, value) for key, value in params if key not in set(pagination_parameters) | {'per_page'}]
    if sorted(filters) != sorted(query) or sizes != [str(size)] or len(controls) != 1:
        raise ValueError('GitHub continuation changed its filters')
    key, value = controls[0]
    if not value or len(value) > 4096 or (key == 'page' and value != str(page + 1)):
        raise ValueError('Invalid GitHub continuation position')
    return controls[0]


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, allow_nan=False, separators=(',', ':'),
                                     ensure_ascii=False).encode()).hexdigest()


class Inventory:
    """One bounded collection of observed pages. Cursors and private rows stay out of summaries."""

    def __init__(self, path, key, maximum, size, job=None):
        self.job, self.maximum, self.size = job, maximum, size
        data = job.get('data', {}) if job else {}
        request = job.get('request', {}) if job else {}
        self.binding = digest(['rest:v1', path, key, maximum, size,
                               request.get('repository'), request.get('execution_binding_id'),
                               data.get('head_sha'), data.get('actor_id'), data.get('permission_revision'), request.get('github_host')])
        self.chain = self.binding
        self.seen, self.identities = set(), set()
        self.rows = []
        self.pages = 0
        self.total = None

    def begin(self, position):
        if position in self.seen:
            raise ValueError('GitHub repeated a collection continuation')
        self.seen.add(position)

    def observe(self, rows, count, following, *, require_id=False):
        if not isinstance(rows, list) or len(rows) > self.size or len(self.rows) + len(rows) > self.maximum:
            raise ValueError('Invalid or incomplete GitHub collection at pagination bound')
        if count is not None:
            if type(count) is not int or count < 0 or self.total is not None and self.total != count:
                raise ValueError('GitHub collection count changed')
            self.total = count
        if following is not None and (not rows or following in self.seen):
            raise ValueError('GitHub returned an empty or repeated collection continuation')
        for row in rows:
            if not isinstance(row, dict):
                raise ValueError('Invalid GitHub collection record')
            if require_id:
                ident = row.get('id', row.get('number'))
                if type(ident) is not int or not 0 < ident < 2 ** 63:
                    raise ValueError('Invalid GitHub collection record identity')
                identity = ('id', ident)
            else:
                identity = next(((key, row[key]) for key in ('id', 'filename', 'sha', 'node_id', 'number')
                                 if key in row), None)
            if identity is not None:
                value = identity[1]
                if type(value) not in (int, str) or value == '' or identity in self.identities:
                    raise ValueError('Duplicate or invalid GitHub collection record')
                self.identities.add(identity)
        self.pages += 1
        self.rows.extend(rows)
        self.chain = digest([self.chain, self.pages, rows, following])
        if self.total is not None and (len(self.rows) > self.total or following is None and len(self.rows) != self.total):
            raise ValueError('Incomplete GitHub collection count')

    def receipt(self, reason):
        complete = reason in {'TERMINAL_LINK', 'SHORT_ADAPTER_PAGE'}
        receipt = dict(schema='gateway.rest-inventory.v1', scope_sha256=self.binding, chain_sha256=self.chain,
                       pages=self.pages, observed_count=len(self.rows), expected_count=self.total,
                       maximum=self.maximum, page_size=self.size, complete=complete, terminal_reason=reason,
                       atomic_snapshot=False, completion_authority=False)
        if self.job is not None:
            data = self.job['data']
            # Retain the latest observation for a query, even if a later read failed.
            history = [r for r in data.get('collection_receipts', []) if r['scope_sha256'] != self.binding]
            data['collection_receipts'] = (history + [receipt])[-32:]
        return receipt


def collect(api, path, key, job, maximum):
    if type(maximum) is not int or maximum < 1:
        raise ValueError('A positive GitHub collection bound is required')
    original = urlsplit(path)
    query = parse_qsl(original.query, keep_blank_values=True)
    if (original.scheme or original.netloc or original.fragment or not original.path.startswith('/')
            or any(name in {'page', 'before', 'after', 'per_page'} for name, _ in query)):
        raise ValueError('The collection owns pagination parameters and resource identity')
    size = min(100, maximum)
    inventory = Inventory(path, key, maximum, size, job)
    position = ('page', '1')
    reason = 'INTERRUPTED'
    try:
        while len(inventory.rows) < maximum:
            inventory.begin(position)
            page_path = original.path + '?' + urlencode(query + [('per_page', size), position])
            observation = {}
            document = api(page_path, job=job, page_info=observation)
            rows = document.get(key) if key and isinstance(document, dict) else document if key is None else None
            if not isinstance(rows, list):
                raise ValueError('Invalid GitHub collection envelope')
            count = None
            if key and 'total_count' in document:
                count = document['total_count']
                if type(count) is not int:
                    raise ValueError('Invalid GitHub collection total')
            if 'link' in observation:
                position = next_query(observation['link'], original, query, size, inventory.pages + 1,
                                      api_origin=observation.get('api_origin', 'https://api.github.com'))
            else:
                # An adapter without HTTP metadata must demonstrate a short last page.
                position = ('page', str(inventory.pages + 2)) if len(rows) == size else None
            inventory.observe(rows, count, position)
            if position is None:
                reason = 'TERMINAL_LINK' if 'link' in observation else 'SHORT_ADAPTER_PAGE'
                return inventory.rows
        reason = 'PAGE_BOUND_REACHED'
        raise ValueError('GitHub collection incomplete at pagination bound')
    finally:
        inventory.receipt(reason)
