"""Bounded REST collection reads using the transport's GitHub continuation links."""
import re
from urllib.parse import parse_qsl, urlencode, urlsplit

from requests.utils import parse_header_links


def next_query(link, original, query, size, page, *, pagination_parameters=frozenset({'page', 'after', 'before'})):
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
    alias = re.fullmatch(r'/repos/[^/]+/[^/]+(/.*)?', original.path)
    same_path = target.path == original.path or (
        alias and re.fullmatch(r'/repositories/[1-9][0-9]*' + re.escape(alias[1] or ''), target.path))
    if target.scheme != 'https' or target.netloc != 'api.github.com' or target.fragment or not same_path:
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


def collect(api, path, key, job, maximum):
    if type(maximum) is not int or maximum < 1:
        raise ValueError('A positive GitHub collection bound is required')
    original = urlsplit(path)
    query = parse_qsl(original.query, keep_blank_values=True)
    if any(name in {'page', 'before', 'after', 'per_page'} for name, _ in query):
        raise ValueError('The collection owns pagination parameters')
    size = min(100, maximum)
    position = ('page', '1')
    seen, identities, result = set(), set(), []
    total = None
    while position not in seen and len(seen) < maximum:
        seen.add(position)
        page_path = original.path + '?' + urlencode(query + [('per_page', size), position])
        observation = {}
        document = api(page_path, job=job, page_info=observation)
        rows = document.get(key) if key and isinstance(document, dict) else document if key is None else None
        if not isinstance(rows, list) or len(rows) > size or len(result) + len(rows) > maximum:
            raise ValueError('Invalid or incomplete GitHub collection at pagination bound')
        if key and 'total_count' in document:
            count = document['total_count']
            if type(count) is not int or count < 0 or total is not None and total != count:
                raise ValueError('GitHub collection count changed')
            total = count
        for row in rows:
            ident = row.get('id') if isinstance(row, dict) else None
            if isinstance(ident, (str, int)):
                if ident in identities:
                    raise ValueError('Duplicate GitHub collection record')
                identities.add(ident)
        result.extend(rows)
        if 'link' in observation:
            position = next_query(observation['link'], original, query, size, len(seen))
        else:
            # Adapters without HTTP metadata must demonstrate a short last page.
            position = ('page', str(len(seen) + 1)) if len(rows) == size else None
        if position is None:
            if total is not None and len(result) != total:
                raise ValueError('Incomplete GitHub collection count')
            return result
        if not rows or len(result) >= maximum:
            break
    raise ValueError('GitHub collection incomplete at pagination bound')
