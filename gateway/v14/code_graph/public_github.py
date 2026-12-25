"""GitHub reads for public repository maps, without an account unless the host provides one."""
import json
import os
import tempfile
import threading
import time
import zipfile
from contextlib import ExitStack, contextmanager, nullcontext
from functools import lru_cache
from urllib.parse import quote

import requests

from v14.engineering_backend import GitHubEngineeringBackend, blob_sha
from .extract import MAX_SOURCE_BYTES

API = 'https://api.github.com'
MAX_ARCHIVE_BYTES = 128 * 1024 * 1024


class PublicRepositoryUnavailable(Exception):
    """The selected repository could not be verified as public."""


class PublicGitHubRateLimited(requests.HTTPError):
    """GitHub throttled a request for public data."""


def public_login():
    """An optional read-only sign-in that raises GitHub's hourly limit for public repositories.

    It widens nothing: a repository still has to be public, and files are still downloaded without it.
    """
    value = os.getenv('GATEWAY_PUBLIC_GITHUB_TOKEN', '').strip()
    return GitHubEngineeringBackend.valid_token(value) if value else None


@contextmanager
def anonymous_get(url, *, headers=None, retry=True, observer=None, request_role=None, receipt_path=None):
    # An explicit no-op auth prevents requests from loading ~/.netrc.
    options = dict(auth=lambda request: request, headers=headers, allow_redirects=False, stream=True, timeout=(5, 12))
    if observer is not None and (not callable(getattr(observer, 'context', None))
                                 or not isinstance(request_role, str) or not request_role
                                 or not isinstance(receipt_path, str) or not receipt_path.startswith('/')):
        raise ValueError('Anonymous request observer requires a bounded role and canonical path')
    attempts = 2 if retry else 1
    for attempt in range(attempts):
        context = (observer.context(request_role, receipt_path) if observer is not None
                   else nullcontext({'status': None}))
        opened = False
        try:
            with context as receipt:
                response = requests.get(url, **options)
                opened = True
                receipt['status'] = response.status_code
                with response:
                    yield response
            return
        except (requests.ConnectionError, requests.Timeout):
            # Only an attempt that failed before returning response headers can
            # be repeated here. Body failures belong to the caller's bounded
            # continuation policy and cannot cause a second context yield.
            if opened or attempt + 1 >= attempts:
                raise


def require_ok(response):
    if response.status_code == 429 or (response.status_code == 403 and (
            response.headers.get('X-RateLimit-Remaining') == '0' or 'Retry-After' in response.headers)):
        raise PublicGitHubRateLimited(response=response)
    response.raise_for_status()
    if response.status_code != 200:
        raise ValueError('Unexpected public GitHub response')


def bounded_chunks(response, maximum, seconds):
    deadline = time.monotonic() + seconds
    total = 0
    for chunk in response.iter_content(64 * 1024):
        total += len(chunk)
        if total > maximum or time.monotonic() > deadline:
            raise ValueError('Public GitHub download exceeded its size or time limit')
        yield chunk


class PublicGitHubReader:
    def __init__(self, login=None):
        self._login = login
        self._confirmed_public = set()
        self._archive = ExitStack()
        self._source = None
        self._revision = None
        self._physical = threading.local()

    @contextmanager
    def physical_owner(self, observer):
        if observer is not None and not callable(getattr(observer, 'context', None)):
            raise TypeError('Public graph request owner must provide a physical-request context')
        previous = getattr(self._physical, 'observer', None)
        self._physical.observer = observer
        try:
            yield self
        finally:
            self._physical.observer = previous

    def _physical_owner(self):
        return getattr(self._physical, 'observer', None)

    def physical_observer(self):
        """Capture the admitted owner before work crosses a thread boundary."""
        return self._physical_owner()

    def close(self):
        self._archive.close()
        self._revision = None
        self._source = None

    def api(self, path, job=None, *, page_info=None):
        if job is not None or not path.startswith('/repos/'):
            raise PermissionError('Public maps only read GitHub repositories')
        login = self._login_for(path)
        while True:
            headers = {'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28',
                       'Cache-Control': 'no-cache', **({'Authorization': 'Bearer ' + login} if login else {})}
            with anonymous_get(API + path, headers=headers, observer=self._physical_owner(),
                               request_role='SIGNED_IN_GRAPH_API' if login else 'ANONYMOUS_GRAPH_API',
                               receipt_path=path) as response:
                if login and response.status_code == 401:
                    # An expired sign-in must not stop what works without one.
                    self._login = login = None
                    continue
                require_ok(response)
                if page_info is not None:
                    page_info['link'] = response.headers.get('Link')
                return json.loads(b''.join(bounded_chunks(response, 8 * 1024 * 1024, 20)))

    def _login_for(self, path):
        """The sign-in may ask whether a repository is public. Everything else needs that answer first."""
        root = '/'.join(path.split('?', 1)[0].split('/')[:4])
        return self._login if path == root or root.lower() in self._confirmed_public else None

    def authorize(self, root, repository, branch, sha):
        self._confirmed_public.discard(root.lower())
        try:
            metadata = self.api(root)
        except requests.HTTPError as error:
            if error.response is not None and error.response.status_code in {401, 404}:
                raise PublicRepositoryUnavailable() from None
            raise
        if (metadata.get('private') is not False or metadata.get('visibility', 'public') != 'public' or
                metadata.get('full_name', '').lower() != repository.lower()):
            raise PublicRepositoryUnavailable()
        if len(self._confirmed_public) >= 256:
            self._confirmed_public.clear()
        self._confirmed_public.add(root.lower())
        head = self.api(root + '/git/ref/heads/' + quote(branch, safe=''))['object']['sha']
        if head != sha:
            self.verify_commit(root, sha)
        return head

    @lru_cache(maxsize=32)
    def verify_commit(self, root, sha):
        if self.api(root + '/commits/' + sha).get('sha') != sha:
            raise ValueError('Graph source revision changed')

    def paged(self, path, key=None, maximum=1000):
        return GitHubEngineeringBackend.paged(self, path, key=key, maximum=maximum)

    def prepare_sources(self, repository, sha):
        # Called under the graph index lock. ZIP members are read in place,
        # never extracted, and are checked against the pinned Git tree.
        revision = (repository.lower(), sha)
        if self._revision == revision:
            return self._source is not None
        self.close()
        with ExitStack() as stack:
            try:
                archive_file = stack.enter_context(tempfile.TemporaryFile())
                with anonymous_get(f'https://codeload.github.com/{repository}/zip/{sha}',
                                   observer=self._physical_owner(), request_role='ANONYMOUS_GRAPH_ARCHIVE',
                                   receipt_path=f'/repos/{repository}/archive/{sha}.zip') as response:
                    require_ok(response)
                    for chunk in bounded_chunks(response, MAX_ARCHIVE_BYTES, 45):
                        archive_file.write(chunk)
                archive = stack.enter_context(zipfile.ZipFile(archive_file))
                root = archive.infolist()[0].filename.split('/', 1)[0]
                self._source = (archive, root)
                self._archive = stack.pop_all()
            except PublicGitHubRateLimited:
                raise
            except (IndexError, OSError, requests.RequestException, ValueError, zipfile.BadZipFile):
                # Oversize or unavailable archives can still use pinned raw files.
                pass
        self._revision = revision
        return self._source is not None

    def source(self, repository, sha, path, expected_blob):
        if self._source:
            archive, root = self._source
            try:
                member = archive.getinfo(root + '/' + path)
                if not member.is_dir() and member.file_size <= MAX_SOURCE_BYTES:
                    with archive.open(member) as stream:
                        raw = stream.read(MAX_SOURCE_BYTES + 1)
                    if len(raw) <= MAX_SOURCE_BYTES and blob_sha(raw) == expected_blob:
                        return raw
            except (KeyError, OSError, RuntimeError, zipfile.BadZipFile):
                pass
        # Archives may omit export-ignored files or substitute LFS objects.
        with anonymous_get(f'https://raw.githubusercontent.com/{repository}/{sha}/' + quote(path, safe='/'),
                           observer=self._physical_owner(), request_role='ANONYMOUS_GRAPH_SOURCE',
                           receipt_path=f'/repos/{repository}/raw/{sha}/' + quote(path, safe='/')) as response:
            require_ok(response)
            return b''.join(bounded_chunks(response, MAX_SOURCE_BYTES, 15))
