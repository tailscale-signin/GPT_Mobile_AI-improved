"""Anonymous reads of individual files at immutable revisions on supported hosts."""
import base64
from dataclasses import dataclass
import hashlib
import json
import re
from typing import Callable
from urllib.parse import quote

from v14.code_graph.extract import permitted
from v14.code_graph.public_github import anonymous_get, bounded_chunks
from v14.engineering_backend import blob_sha, safe_path

MAX_BYTES = 1024 * 1024
MAX_PREVIEW = 8192


def fetch(url, maximum):
    with anonymous_get(url) as response:
        response.raise_for_status()
        if response.status_code != 200:
            raise ValueError('Public file requires a direct successful response')
        return b''.join(bounded_chunks(response, maximum, 15))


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


def gitlab_file(repo, sha, path):
    url = f'https://gitlab.com/api/v4/projects/{quote(repo, safe="")}/repository/files/{quote(path, safe="")}?ref={sha}'
    item = json.loads(fetch(url, 2 * MAX_BYTES))
    if not isinstance(item, dict) or item.get('commit_id') != sha:
        raise ValueError('GitLab returned a different revision')
    raw = decoded_file(item, path, 'file_path', 'blob_id')
    if hashlib.sha256(raw).hexdigest() != item.get('content_sha256'):
        raise ValueError('GitLab file digest mismatch')
    return raw


def bitbucket_file(repo, sha, path):
    url = f'https://api.bitbucket.org/2.0/repositories/{repo}/src/{sha}/{quote(path)}'
    item = json.loads(fetch(url + '?format=meta', 32768))
    if (not isinstance(item, dict) or item.get('type') != 'commit_file' or item.get('path') != path
            or (item.get('commit') or {}).get('hash') != sha or type(item.get('size')) is not int
            or not 0 <= item['size'] <= MAX_BYTES or set(item.get('attributes', [])) - {'executable'}):
        raise ValueError('Select a regular Bitbucket file at the requested revision')
    raw = fetch(url, MAX_BYTES)
    if len(raw) != item['size']:
        raise ValueError('Bitbucket file size mismatch')
    return raw


@dataclass(frozen=True)
class PublicFileProvider:
    read: Callable[[str, str, str], bytes]
    max_repository_parts: int = 2


PROVIDERS = {'github': PublicFileProvider(github_file), 'gitlab': PublicFileProvider(gitlab_file, 20),
             'bitbucket': PublicFileProvider(bitbucket_file)}


def inspect_file(request, *, providers=None):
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
    expected = request.get('blob_sha')
    if not isinstance(sha, str) or not re.fullmatch('[a-f0-9]{40}', sha):
        raise ValueError('Select a full commit SHA')
    if expected is not None and (not isinstance(expected, str) or not re.fullmatch('[a-f0-9]{40}', expected)):
        raise ValueError('Invalid expected blob SHA')
    path = safe_path(request.get('path'))
    offset = request.get('offset', 0)
    if not permitted(path) or type(offset) is not int or not 0 <= offset <= MAX_BYTES:
        raise ValueError('Select an eligible source path and a valid byte offset')
    raw = provider.read(repository, sha, path)
    blob = blob_sha(raw)
    if len(raw) > MAX_BYTES or offset > len(raw) or expected is not None and blob != expected:
        raise ValueError('Source differs from the requested identity or range')
    page = raw[offset:offset + MAX_PREVIEW]
    end = offset + len(page)
    return {'provider': request['provider'], 'repository': repository, 'commit_sha': sha, 'path': path,
            'blob_sha': blob, 'bytes': len(raw), 'offset': offset, 'encoding': 'base64',
            'content': base64.b64encode(page).decode('ascii'), 'next_offset': end if end < len(raw) else None}
