"""Explicit host-owned GitHub destinations and repository identity fences.

Only operator configuration chooses an origin. A task, Link header, API result
or model response may confirm that selection but can never replace it.
"""
from dataclasses import dataclass
import hashlib
import re
from urllib.parse import unquote, urlsplit


@dataclass(frozen=True)
class GitHubOrigins:
    web: str = 'https://github.com'
    rest: str = 'https://api.github.com'
    graphql: str = 'https://api.github.com/graphql'

    @classmethod
    def from_endpoint(cls, value=None):
        if value is None or value == '':
            return cls()
        if not isinstance(value, str) or len(value) > 512 or any(ord(c) <= 32 or ord(c) == 127 for c in value) or '\\' in value:
            raise ValueError('Configure one fixed HTTPS GitHub origin')
        try:
            uri = urlsplit(value if '://' in value else 'https://' + value)
            port = uri.port
            host = uri.hostname
        except ValueError:
            raise ValueError('Configure one fixed HTTPS GitHub origin') from None
        if (uri.scheme != 'https' or not host or uri.username is not None or uri.password is not None or uri.query or uri.fragment
                or uri.path not in {'', '/', '/api/v3', '/api/v3/'}
                or port is not None and not 1 <= port <= 65535 or '%' in uri.netloc
                or host.endswith('.') or any(c not in 'abcdefghijklmnopqrstuvwxyz0123456789.-:' for c in host.lower())):
            raise ValueError('Configure one fixed HTTPS GitHub origin')
        host = host.lower()
        if host in {'github.com', 'api.github.com'}:
            if port not in {None, 443} or uri.path not in {'', '/'}:
                raise ValueError('GitHub.com requires its standard HTTPS origin')
            return cls()
        authority = ('[' + host + ']' if ':' in host else host) + (':' + str(port) if port not in {None, 443} else '')
        origin = 'https://' + authority
        return cls(origin, origin + '/api/v3', origin + '/api/graphql')

    @property
    def host(self):
        return urlsplit(self.web).netloc

    @property
    def enterprise(self):
        return self.web != 'https://github.com'

    def api_url(self, path):
        if not isinstance(path, str) or not 1 <= len(path) <= 8192 or any(ord(c) < 32 or ord(c) == 127 for c in path) or '\\' in path:
            raise ValueError('Use a bounded relative GitHub API resource')
        uri = urlsplit(path)
        if uri.scheme or uri.netloc or uri.fragment or not uri.path.startswith('/') or uri.path.startswith('//'):
            raise ValueError('Use a relative GitHub API resource')
        decoded = uri.path
        for _ in range(3):
            if any(part in {'.', '..'} for part in decoded.split('/')) or '\\' in decoded:
                raise ValueError('GitHub API resource cannot traverse its origin')
            following = unquote(decoded)
            if following == decoded:
                break
            decoded = following
        if any(part in {'.', '..'} for part in decoded.split('/')) or '\\' in decoded or re.search(r'%[0-9a-fA-F]{2}', decoded):
            raise ValueError('GitHub API resource cannot traverse its origin')
        if uri.path == '/graphql':
            if uri.query:
                raise ValueError('GraphQL arguments belong in the bounded request body')
            return self.graphql
        return self.rest + path

    def repository_url(self, repository):
        if (not isinstance(repository, str) or not re.fullmatch(r'[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}', repository)
                or {'.', '..'} & set(repository.split('/'))):
            raise ValueError('Select an explicit GitHub repository')
        return self.web + '/' + repository + '.git'

    def require_request(self, request, data=None):
        selected = self.from_endpoint(request.get('github_host'))
        if selected != self or data is not None and data.get('github_host', self.host) != self.host:
            raise PermissionError('The task belongs to a different GitHub host; retain its original connection')

    def pacing_identity(self, token):
        # Preserve historical public-GitHub pacing. Identical opaque values on
        # independent Enterprise installations cannot share quotas or actors.
        return hashlib.sha256((self.rest + '\0' + token).encode()).hexdigest() if self.enterprise else token


PUBLIC_GITHUB = GitHubOrigins()


def require_policy_origin(policy, request):
    if GitHubOrigins.from_endpoint(policy.get('github_host')) != GitHubOrigins.from_endpoint(request.get('github_host')):
        raise ValueError('The approved validation policy belongs to a different GitHub host')


def storage_hosts(value):
    """Optional exact object-storage origins, supplied by the host operator."""
    if value is None or value == '':
        return ()
    if not isinstance(value, str) or len(value) > 4096:
        raise ValueError('Configure a bounded list of HTTPS artifact storage origins')
    result = []
    for item in value.split(','):
        origin = GitHubOrigins.from_endpoint(item.strip())
        if not item.strip() or not origin.enterprise or len(result) >= 16:
            raise ValueError('Configure exact Enterprise artifact storage origins')
        result.append(origin.web)
    return tuple(dict.fromkeys(result))


def accepts_storage_url(value, origins=PUBLIC_GITHUB, approved=()):
    try:
        uri = urlsplit(value)
        if (uri.scheme != 'https' or not uri.hostname or uri.username is not None or uri.password is not None or uri.fragment
                or any(ord(c) <= 32 or ord(c) == 127 for c in value) or '\\' in value):
            return False
        selected = GitHubOrigins.from_endpoint('https://' + uri.netloc)
        if origins.enterprise and selected.web in (origins.web, *approved):
            return True
        return uri.port in {None, 443} and uri.hostname.endswith(('.blob.core.windows.net', '.actions.githubusercontent.com'))
    except (TypeError, ValueError):
        return False


def job_token(backend, job, *, read_only=False):
    accessor = getattr(backend, 'job_token', None)
    if callable(accessor):
        return accessor(job, read_only=read_only)
    # Existing injected backends only model public GitHub. They cannot gain an
    # Enterprise destination merely because a task contains a new field.
    PUBLIC_GITHUB.require_request(job['request'], job.get('data'))
    return backend.token(read_only=True) if read_only else backend.token()
