"""Anonymous file and directory reads at immutable revisions on supported hosts."""
import base64
from contextlib import contextmanager, nullcontext
from dataclasses import dataclass
import hashlib
import json
import re
import time
from threading import local
from typing import Callable
from urllib.parse import parse_qs, quote, urlencode, urlsplit

import requests

from v14.batch import retry_delay
from v14.code_graph.extract import identity, permitted
from v14.code_graph.public_github import anonymous_get, bounded_chunks
from v14.engineering_backend import blob_sha, safe_path

MAX_BYTES = 1024 * 1024
MAX_PREVIEW = 8192
_PHYSICAL_OWNER = local()


@contextmanager
def physical_owner(observer):
    previous = getattr(_PHYSICAL_OWNER, 'observer', None)
    _PHYSICAL_OWNER.observer = observer
    try:
        yield
    finally:
        if previous is None:
            try:
                del _PHYSICAL_OWNER.observer
            except AttributeError:
                pass
        else:
            _PHYSICAL_OWNER.observer = previous


def fetch(url, maximum, *, page_info=None):
    def read():
        observer = getattr(_PHYSICAL_OWNER, 'observer', None)
        scope = (observer.context('PUBLIC_PROVIDER_API', urlsplit(url).path)
                 if observer is not None else nullcontext({'status': None}))
        with scope as receipt:
            with anonymous_get(url, retry=False) as response:
                receipt['status'] = response.status_code
                response.raise_for_status()
                if response.status_code != 200:
                    raise ValueError('Public file requires a direct successful response')
                content = b''.join(bounded_chunks(response, maximum, 15))
                if page_info is not None:
                    page_info['next'] = response.headers.get('X-Next-Page')
                return content

    try:
        return read()
    except requests.RequestException as error:
        # Restart the same bounded GET, discarding any bytes from the failed
        # transfer. Quota responses belong to the caller's cooldown handler.
        if error.response is not None and error.response.status_code == 429:
            raise
        delay = retry_delay(error, 0, max_retry_after=1)
        if delay is None:
            raise
        time.sleep(delay)
    return read()


def decoded_file(item, path, path_field, blob_field):
    if (not isinstance(item, dict) or item.get(path_field) != path or item.get('encoding') != 'base64'
            or not isinstance(item.get('content'), str) or type(item.get('size')) is not int
            or not 0 <= item['size'] <= MAX_BYTES):
        raise ValueError('Provider returned incompatible file metadata')
    raw = base64.b64decode(item['content'].replace('\n', ''), validate=True)
    if len(raw) != item['size'] or blob_sha(raw) != item.get(blob_field):
        raise ValueError('File does not match the observed provider blob')
    return raw


def github_file(repo, sha, path):
    url = f'https://api.github.com/repos/{repo}/contents/{quote(path)}?ref={sha}'
    item = json.loads(fetch(url, 2 * MAX_BYTES))
    if not isinstance(item, dict) or item.get('type') != 'file' or item.get('submodule_git_url'):
        raise ValueError('Select a regular GitHub file')
    return decoded_file(item, path, 'path', 'sha')


def gitlab_file(repo, sha, path, *, reader=None):
    read = reader or fetch
    url = f'https://gitlab.com/api/v4/projects/{quote(repo, safe="")}/repository/files/{quote(path, safe="")}?ref={sha}'
    item = json.loads(read(url, 2 * MAX_BYTES))
    if not isinstance(item, dict) or item.get('commit_id') != sha:
        raise ValueError('GitLab returned a different revision')
    raw = decoded_file(item, path, 'file_path', 'blob_id')
    if hashlib.sha256(raw).hexdigest() != item.get('content_sha256'):
        raise ValueError('GitLab file digest mismatch')
    return raw


def bitbucket_file(repo, sha, path, *, reader=None):
    read = reader or fetch
    url = f'https://api.bitbucket.org/2.0/repositories/{repo}/src/{sha}/{quote(path)}'
    item = json.loads(read(url + '?format=meta', 32768))
    if (not isinstance(item, dict) or item.get('type') != 'commit_file' or item.get('path') != path
            or (item.get('commit') or {}).get('hash') != sha or type(item.get('size')) is not int
            or not 0 <= item['size'] <= MAX_BYTES or set(item.get('attributes', [])) - {'executable'}):
        raise ValueError('Select a regular Bitbucket file at the requested revision')
    raw = read(url, MAX_BYTES)
    if len(raw) != item['size']:
        raise ValueError('Bitbucket file size mismatch')
    return raw


TREE_PAGE_SIZE = 20


def gitlab_tree(repo, sha, path, page, *, reader=None):
    read = reader or fetch
    page = page or '1'
    if not re.fullmatch(r'[1-9][0-9]{0,8}', page):
        raise ValueError('Invalid GitLab tree page')
    query = urlencode(dict(ref=sha, path=path, page=page, per_page=TREE_PAGE_SIZE))
    url = f'https://gitlab.com/api/v4/projects/{quote(repo, safe="")}/repository/tree?{query}'
    info = {}
    items = json.loads(read(url, 256 * 1024, page_info=info))
    if not isinstance(items, list) or len(items) > TREE_PAGE_SIZE:
        raise ValueError('Invalid GitLab tree page')
    more = info.get('next')
    if more is None and len(items) == TREE_PAGE_SIZE:
        more = str(int(page) + 1)
    if more and more != str(int(page) + 1):
        raise ValueError('Unexpected GitLab tree continuation')
    rows = []
    kinds = {('tree', '040000'): 'directory', ('blob', '100644'): 'file', ('blob', '100755'): 'file'}
    for item in items:
        obj = item['id']
        if not isinstance(obj, str) or not re.fullmatch('[a-f0-9]{40}', obj):
            raise ValueError('Invalid GitLab tree object identity')
        kind = kinds.get((item['type'], item['mode']))
        rows.append((item['path'], kind, obj))
    return rows, more or None


def bitbucket_tree(repo, sha, path, page, *, reader=None):
    read = reader or fetch
    base = f'https://api.bitbucket.org/2.0/repositories/{repo}/src/{sha}/{quote(path)}'
    query = urlencode(dict(page=page, pagelen=TREE_PAGE_SIZE) if page else dict(pagelen=TREE_PAGE_SIZE))
    result = json.loads(read(base + '?' + query, 256 * 1024))
    items = result['values']
    if not isinstance(items, list) or len(items) > TREE_PAGE_SIZE:
        raise ValueError('Invalid Bitbucket tree page')
    more = None
    if result.get('next'):
        link = urlsplit(result['next'])
        # Only carry the observed page parameter. Each new request builds its
        # endpoint from the validated repository, revision and directory.
        pages = parse_qs(link.query).get('page', [])
        if (link._replace(query='', fragment='').geturl().rstrip('/') != base.rstrip('/')
                or len(pages) != 1 or pages[0] == page or not valid_tree_page(pages[0])):
            raise ValueError('Unexpected Bitbucket tree continuation')
        more = pages[0]
    rows = []
    for item in items:
        if item['commit']['hash'] != sha:
            raise ValueError('Bitbucket tree entry belongs to a different revision')
        kind = {'commit_directory': 'directory', 'commit_file': 'file'}.get(item['type'])
        if set(item.get('attributes', [])) - {'executable'}:
            kind = None
        rows.append((item['path'], kind, None))
    return rows, more


def valid_tree_page(page):
    return isinstance(page, str) and bool(re.fullmatch(r'[a-zA-Z0-9_.~=-]{1,128}', page))


@dataclass(frozen=True)
class PublicFileProvider:
    read: Callable[[str, str, str], bytes]
    max_repository_parts: int = 2
    list_directory: Callable | None = None


PROVIDERS = {'github': PublicFileProvider(github_file), 'gitlab': PublicFileProvider(gitlab_file, 20, gitlab_tree),
             'bitbucket': PublicFileProvider(bitbucket_file, list_directory=bitbucket_tree)}


def selection(request, providers):
    providers = PROVIDERS if providers is None else providers
    name = request.get('provider')
    provider = providers.get(name) if isinstance(name, str) else None
    if provider is None:
        raise ValueError('Choose a supported public repository provider')
    repository = request.get('repository')
    parts = repository.split('/') if isinstance(repository, str) and len(repository) <= 400 else []
    if (not 2 <= len(parts) <= provider.max_repository_parts or
            any(not re.fullmatch(r'[a-zA-Z0-9_.-]{1,100}', p) or p in {'.', '..'} for p in parts)):
        raise ValueError('Select a repository on the requested provider')
    sha = request.get('commit_sha')
    if not isinstance(sha, str) or not re.fullmatch('[a-f0-9]{40}', sha):
        raise ValueError('Select a full commit SHA')
    return provider, repository, sha


def directory_selection(request, providers=None):
    provider, repository, sha = selection(request, providers)
    directory = request.get('path', '')
    if directory != '':
        safe_path(directory)
        if not permitted(directory + '/source.py'):
            raise ValueError('Select an eligible source directory')
    if provider.list_directory is None:
        raise ValueError('This provider does not offer public directory pages')
    binding = identity('public-tree-v1', request['provider'], repository, sha, directory, TREE_PAGE_SIZE)
    page = None
    token = request.get('result_cursor')
    if token is not None:
        if not isinstance(token, str) or len(token) > 170:
            raise ValueError('Invalid tree cursor')
        prefix, _, page = token.partition(':')
        if prefix != binding or not valid_tree_page(page):
            raise ValueError('Tree cursor does not match the selected directory')
    return provider, repository, sha, directory, binding, page


def inspect_directory(request, *, providers=None):
    provider, repository, sha, directory, binding, page = directory_selection(request, providers)
    rows, more = provider.list_directory(repository, sha, directory, page)
    entries = []
    seen = set()
    for path, kind, obj in rows:
        safe_path(path)
        if path.rpartition('/')[0] != directory or path in seen:
            raise ValueError('Inconsistent directory listing')
        seen.add(path)
        if kind and permitted(path + '/source.py' if kind == 'directory' else path):
            entry = {'path': path, 'kind': kind}
            if obj:
                entry['object_sha'] = obj
            entries.append(entry)
    return {'provider': request['provider'], 'repository': repository, 'commit_sha': sha, 'path': directory,
            'entries': entries, 'omitted_entries': len(rows) - len(entries),
            'next_cursor': binding + ':' + more if more else None}


def file_selection(request, providers=None):
    provider, repository, sha = selection(request, providers)
    expected = request.get('blob_sha')
    if expected is not None and (not isinstance(expected, str) or not re.fullmatch('[a-f0-9]{40}', expected)):
        raise ValueError('Invalid expected blob SHA')
    path = safe_path(request.get('path'))
    offset = request.get('offset', 0)
    if not permitted(path) or type(offset) is not int or not 0 <= offset <= MAX_BYTES:
        raise ValueError('Select an eligible source path and a valid byte offset')
    return provider, repository, sha, path, offset, expected


def inspect_file(request, *, providers=None):
    provider, repository, sha, path, offset, expected = file_selection(request, providers)
    raw = provider.read(repository, sha, path)
    blob = blob_sha(raw)
    if len(raw) > MAX_BYTES or offset > len(raw) or expected is not None and blob != expected:
        raise ValueError('Source differs from the requested identity or range')
    page = raw[offset:offset + MAX_PREVIEW]
    end = offset + len(page)
    return {'provider': request['provider'], 'repository': repository, 'commit_sha': sha, 'path': path,
            'blob_sha': blob, 'bytes': len(raw), 'offset': offset, 'encoding': 'base64',
            'content': base64.b64encode(page).decode('ascii'), 'next_offset': end if end < len(raw) else None}
