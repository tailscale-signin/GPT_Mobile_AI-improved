"""Host-selected private GitLab/Bitbucket source access, separate from GitHub jobs.

The configuration contains exact repository/account/principal bindings and secret
references only. Request bodies cannot choose credentials, hosts or mutations.
"""
from contextlib import contextmanager
from functools import partial
import hashlib
import json
import os
from pathlib import Path
import re
import threading
from urllib.parse import quote, urlsplit

import requests

from v14 import repository_providers as providers
from v14.agent_process import validate_worker_environment
from v14.code_graph.public_github import bounded_chunks
from v14.engineering_secret_scan import hold_credential
from v14.code_graph.sync_receipts import SynchronousGraphReceipts


CONFIG_ENV = 'GATEWAY_REPOSITORY_PROVIDER_CONFIG'
ENV_REFERENCE = re.compile(r'env:[A-Z_][A-Z0-9_]{0,63}')
CONNECTION_ID = re.compile(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,79}')
REQUEST_ID = re.compile(r'[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}')
ORIGINS = {'bitbucket': 'https://api.bitbucket.org', 'gitlab': 'https://gitlab.com'}
USER_PATHS = {'bitbucket': '/2.0/user', 'gitlab': '/api/v4/user'}


def branch_name(value):
    return (isinstance(value, str) and bool(re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._/-]{0,199}', value))
            and not value.startswith('refs/') and '..' not in value and not value.endswith(('/', '.'))
            and all(part and not part.startswith('.') and not part.endswith('.lock') for part in value.split('/')))


class ProviderAccessError(Exception):
    def __init__(self, code, status=409):
        super().__init__(code)
        self.code, self.status = code, status


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':'),
                                     allow_nan=False).encode()).hexdigest()


def validate_config(value):
    if (not isinstance(value, dict) or set(value) != {'schema_version', 'connections'}
            or type(value['schema_version']) is not int or value['schema_version'] != 1
            or not isinstance(value['connections'], dict) or len(value['connections']) > 32):
        raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
    for name, row in value['connections'].items():
        fields = {'provider', 'repository', 'account_id', 'principals', 'credential_reference', 'enabled'}
        if (not isinstance(name, str) or not CONNECTION_ID.fullmatch(name) or not isinstance(row, dict)
                or not fields <= set(row) or set(row) - fields - {'create_branch_prefix', 'commit_branch_prefix',
                                                                 'proposal_branch_prefix', 'proposal_target_branches'}
                or not isinstance(row['provider'], str) or row['provider'] not in ORIGINS or type(row['enabled']) is not bool):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        try:
            providers.selection(dict(provider=row['provider'], repository=row['repository'], commit_sha='0' * 40), None)
        except (ValueError, TypeError):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503) from None
        account = row['account_id']
        if (not isinstance(account, str) or not 1 <= len(account) <= 128
                or not re.fullmatch(r'[A-Za-z0-9{}:_-]+', account)
                or row['provider'] == 'gitlab' and not re.fullmatch(r'[1-9][0-9]{0,18}', account)):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        principals = row['principals']
        if (not isinstance(principals, list) or not 1 <= len(principals) <= 32
                or any(not isinstance(p, str) or not 1 <= len(p) <= 128 or any(ord(c) < 33 for c in p)
                       or p in {'unowned', 'network:shared', '*'} for p in principals)
                or len(set(principals)) != len(principals)
                or not isinstance(row['credential_reference'], str)
                or not ENV_REFERENCE.fullmatch(row['credential_reference'])
                or row['credential_reference'].startswith('env:GATEWAY_')
                and not row['credential_reference'].startswith('env:GATEWAY_PROVIDER_CREDENTIAL_')):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        for field in ('create_branch_prefix', 'commit_branch_prefix', 'proposal_branch_prefix'):
            prefix = row.get(field)
            if prefix is not None and (not isinstance(prefix, str) or len(prefix) > 100
                                       or not prefix.endswith('/') or not branch_name(prefix + 'candidate')):
                raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        targets = row.get('proposal_target_branches')
        if ('proposal_branch_prefix' in row) != ('proposal_target_branches' in row):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        if targets is not None and (not isinstance(targets, list) or not 1 <= len(targets) <= 20
                                    or any(not branch_name(target) for target in targets)
                                    or len(set(targets)) != len(targets)):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
        if 'proposal_branch_prefix' in row and (not row['proposal_branch_prefix'] or not targets):
            raise ProviderAccessError('PROVIDER_CONFIG_INVALID', 503)
    return value


def load_config(path=None):
    selected = os.getenv(CONFIG_ENV, '') if path is None else path
    if not selected:
        return {'schema_version': 1, 'connections': {}}
    try:
        file = Path(selected)
        if file.is_symlink() or not file.is_file() or file.stat().st_size > 65536:
            raise ValueError('Unavailable configuration')
        with file.open('rb') as stream:
            data = stream.read(65537)
        if len(data) > 65536:
            raise ValueError('Oversized configuration')
        return validate_config(json.loads(data.decode('utf-8-sig')))
    except (OSError, UnicodeError, ValueError, TypeError):
        raise ProviderAccessError('PROVIDER_CONFIG_UNAVAILABLE', 503) from None


def token_for(row, environment=None):
    value = (os.environ if environment is None else environment).get(row['credential_reference'][4:])
    if (not isinstance(value, str) or not 1 <= len(value) <= 8192
            or any(ord(char) < 33 or ord(char) > 126 for char in value)):
        raise ProviderAccessError('PROVIDER_CREDENTIAL_UNAVAILABLE', 412)
    try:
        validate_worker_environment({row['credential_reference'][4:]: value}, environment)
    except ValueError:
        raise ProviderAccessError('PROVIDER_SIGNING_CREDENTIAL_FORBIDDEN', 403) from None
    return hold_credential(value)


@contextmanager
def private_request(method, url, **options):
    # Provider credentials do not inherit ambient proxy, netrc, CA or cookie
    # configuration. This cloud-host adapter uses normal TLS verification.
    with requests.Session() as session:
        session.trust_env = False
        with session.request(method, url, **options) as response:
            yield response


class PrivateProviderSource:
    """An immutable one-call binding checked before and after every physical read."""
    def __init__(self, row, guard, observer, token, request=None):
        self.row, self.guard, self.observer = row, guard, observer
        self._token, self.request = token, request or partial(private_request, 'GET')
        self.origin = ORIGINS[row['provider']]
        self.root = ('/api/v4/projects/' + quote(row['repository'], safe='') + '/repository/'
                     if row['provider'] == 'gitlab' else '/2.0/repositories/' + row['repository'] + '/')

    def allowed_path(self, path):
        return path.startswith(self.root) or path == USER_PATHS[self.row['provider']]

    def fetch(self, url, maximum, *, page_info=None, missing_ok=False):
        parsed = urlsplit(url)
        if (parsed.scheme + '://' + parsed.netloc != self.origin or parsed.fragment
                or parsed.username or parsed.password
                or not self.allowed_path(parsed.path)):
            raise ProviderAccessError('PROVIDER_DESTINATION_REJECTED', 403)
        self.guard()
        headers = ({'PRIVATE-TOKEN': self._token} if self.row['provider'] == 'gitlab'
                   else {'Authorization': 'Bearer ' + self._token})
        # Explicit auth disables netrc; fixed origin and no redirects prevent
        # propagation to a different host. A failed GET is not silently retried.
        with self.observer.context('PRIVATE_PROVIDER_API', parsed.path) as receipt:
            try:
                with self.request(url, headers=headers, auth=lambda request: request,
                                  allow_redirects=False, stream=True, timeout=(5, 12)) as response:
                    receipt['status'] = response.status_code
                    if response.status_code == 404 and missing_ok:
                        self.guard()
                        return None
                    if response.status_code in {401, 403, 404}:
                        raise ProviderAccessError('PROVIDER_RESOURCE_UNAVAILABLE', 404)
                    if response.status_code == 429:
                        raise ProviderAccessError('PROVIDER_RATE_LIMITED', 429)
                    if response.status_code != 200:
                        raise ProviderAccessError('PROVIDER_RESPONSE_UNAVAILABLE', 503)
                    data = b''.join(bounded_chunks(response, maximum, 15))
                    self.guard()
                    if page_info is not None:
                        page_info['next'] = response.headers.get('X-Next-Page')
                    return data
            except requests.RequestException:
                # URLs, response text and arbitrary provider token shapes must
                # never appear in a shared HTTP error or diagnostic.
                raise ProviderAccessError('PROVIDER_TRANSPORT_UNAVAILABLE', 503) from None

    def verify_account(self):
        value = json.loads(self.fetch(self.origin + USER_PATHS[self.row['provider']], 32768))
        if not isinstance(value, dict):
            raise ProviderAccessError('PROVIDER_ACCOUNT_CHANGED', 403)
        account = value.get('id') if self.row['provider'] == 'gitlab' else value.get('uuid')
        if type(account) not in {str, int} or str(account) != self.row['account_id']:
            raise ProviderAccessError('PROVIDER_ACCOUNT_CHANGED', 403)

    def adapter(self):
        if self.row['provider'] == 'bitbucket':
            return providers.PublicFileProvider(partial(providers.bitbucket_file, reader=self.fetch),
                                                list_directory=partial(providers.bitbucket_tree, reader=self.fetch))
        return providers.PublicFileProvider(partial(providers.gitlab_file, reader=self.fetch), 20,
                                            partial(providers.gitlab_tree, reader=self.fetch))

    def branch_url(self, branch=None):
        suffix = 'branches' if self.row['provider'] == 'gitlab' else 'refs/branches'
        return self.origin + self.root + suffix + ('/' + quote(branch, safe='') if branch is not None else '')

    def verify_commit(self, sha):
        suffix = 'commits/' if self.row['provider'] == 'gitlab' else 'commit/'
        item = json.loads(self.fetch(self.origin + self.root + suffix + sha, 32768))
        key = 'id' if self.row['provider'] == 'gitlab' else 'hash'
        if not isinstance(item, dict) or item.get(key) != sha:
            raise ProviderAccessError('PROVIDER_COMMIT_CHANGED', 409)

    def branch(self, name, *, missing_ok=False):
        data = self.fetch(self.branch_url(name), 32768, missing_ok=missing_ok)
        if data is None:
            return None
        value = json.loads(data)
        if not isinstance(value, dict) or value.get('name') != name:
            raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
        target = value.get('commit') if self.row['provider'] == 'gitlab' else value.get('target')
        sha = target.get('id' if self.row['provider'] == 'gitlab' else 'hash') if isinstance(target, dict) else None
        if not isinstance(sha, str) or not re.fullmatch(r'[a-f0-9]{40}', sha):
            raise ProviderAccessError('PROVIDER_BRANCH_CHANGED', 409)
        return sha

    def create_branch(self, name, sha, before_dispatch, *, post=None):
        """Create only; there is deliberately no update/delete/force endpoint."""
        if not branch_name(name) or not re.fullmatch(r'[a-f0-9]{40}', sha) or not callable(before_dispatch):
            raise ProviderAccessError('PROVIDER_MUTATION_INVALID', 400)
        body = ({'branch': name, 'ref': sha} if self.row['provider'] == 'gitlab'
                else {'name': name, 'target': {'hash': sha}})
        headers = ({'PRIVATE-TOKEN': self._token} if self.row['provider'] == 'gitlab'
                   else {'Authorization': 'Bearer ' + self._token})
        url = self.branch_url()
        self.guard()
        with self.observer.context('PRIVATE_PROVIDER_BRANCH_CREATE', urlsplit(url).path, method='POST') as receipt:
            # Persist the exclusive dispatch transition before sending bytes.
            before_dispatch()
            self.guard()
            try:
                with (post or partial(private_request, 'POST'))(url, headers=headers, json=body, auth=lambda request: request,
                                             allow_redirects=False, stream=True, timeout=(5, 12)) as response:
                    receipt['status'] = response.status_code
                    if response.status_code != 201:
                        raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409)
                    raw = b''.join(bounded_chunks(response, 32768, 15))
                    self.guard()
                    value = json.loads(raw)
                    if not isinstance(value, dict):
                        raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409)
                    target = value.get('commit') if self.row['provider'] == 'gitlab' else value.get('target')
                    observed = target.get('id' if self.row['provider'] == 'gitlab' else 'hash') if isinstance(target, dict) else None
                    if value.get('name') != name or observed != sha:
                        raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409)
            except requests.RequestException:
                raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409) from None


class RepositoryProviderAccess:
    def __init__(self, service, *, config=None, environment=None, request=None, post=None):
        self.service, self.store = service, service.store
        self.load = config or load_config
        self.environment, self.request, self.post = environment, request, post
        self.admission = threading.BoundedSemaphore(2)
        self.receipts = SynchronousGraphReceipts(self.store)

    def authorized(self, principal):
        if (not isinstance(principal, str) or principal in {'', 'unowned', 'network:shared'}
                or not self.service.authorized({'principal': principal}) or self.service.stop.is_set()):
            raise ProviderAccessError('PROVIDER_SCOPE_REQUIRED', 403)

    def catalog(self, principal):
        self.authorized(principal)
        document = validate_config(self.load())
        rows = []
        for name, row in document['connections'].items():
            if row['enabled'] and principal in row['principals']:
                grants = {action: row[key] for action, key in (('create_branch', 'create_branch_prefix'),
                          ('commit_changes', 'commit_branch_prefix'),
                          ('open_draft_proposal', 'proposal_branch_prefix')) if row.get(key)}
                rows.append({'connection_id': name, 'provider': row['provider'], 'repository': row['repository'],
                             'account_id': row['account_id'], 'connection_revision': digest([name, row]),
                             'actions': ['file', 'directory'] + list(grants),
                             'mutations_supported': bool(grants), 'mutation_prefixes': grants,
                             'proposal_target_branches': row.get('proposal_target_branches', [])})
        self.authorized(principal)
        return {'schema': 'gateway.repository-provider-access.v1', 'connections': rows}

    def bind(self, principal, connection_id, expected_revision):
        self.authorized(principal)
        document = validate_config(self.load())
        row = document['connections'].get(connection_id)
        if not row or not row['enabled'] or principal not in row['principals']:
            raise ProviderAccessError('PROVIDER_SCOPE_REQUIRED', 403)
        revision = digest([connection_id, row])
        if expected_revision != revision:
            raise ProviderAccessError('PROVIDER_CONNECTION_CHANGED', 409)
        token = token_for(row, self.environment)
        def guard():
            self.authorized(principal)
            current = validate_config(self.load())['connections'].get(connection_id)
            if current != row or token_for(current, self.environment) != token:
                raise ProviderAccessError('PROVIDER_CONNECTION_CHANGED', 409)
        return row, revision, token, guard

    def inspect(self, principal, connection_id, request):
        allowed = {'action', 'connection_revision', 'request_id', 'commit_sha', 'path', 'blob_sha', 'offset', 'result_cursor'}
        if (not isinstance(request, dict) or set(request) - allowed or not isinstance(request.get('action'), str)
                or request.get('action') not in {'file', 'directory'}
                or not isinstance(request.get('request_id'), str) or not REQUEST_ID.fullmatch(request['request_id'])
                or request['action'] == 'directory' and set(request) & {'blob_sha', 'offset'}
                or request['action'] == 'file' and 'result_cursor' in request):
            raise ProviderAccessError('PROVIDER_REQUEST_INVALID', 400)
        row, revision, token, guard = self.bind(principal, connection_id, request.get('connection_revision'))
        binding = digest([principal, connection_id, row, hashlib.sha256(token.encode()).hexdigest()])

        selected = dict(request, provider=row['provider'], repository=row['repository'],
                        provider_request_id=request['request_id'])
        # Public cursors and another principal/account's cursors cannot become
        # private continuations, even for the same repository and commit.
        cursor = request.get('result_cursor')
        if cursor is not None:
            if not isinstance(cursor, str) or not cursor.startswith(binding + '.') or len(cursor) > 256:
                raise ProviderAccessError('PROVIDER_CURSOR_CHANGED', 409)
            selected['result_cursor'] = cursor[len(binding) + 1:]
        if request['action'] == 'file':
            providers.file_selection(selected)
        else:
            providers.directory_selection(selected)
        if not self.admission.acquire(blocking=False):
            raise ProviderAccessError('PROVIDER_CAPACITY_OCCUPIED', 429)
        try:
            observer = self.receipts.begin_provider(principal, selected, binding)
            try:
                reader = PrivateProviderSource(row, guard, observer, token, self.request)
                reader.verify_account()
                action = providers.inspect_file if request['action'] == 'file' else providers.inspect_directory
                result = action(selected, providers={row['provider']: reader.adapter()})
                reader.verify_account()
                guard()
                if result.get('next_cursor'):
                    result['next_cursor'] = binding + '.' + result['next_cursor']
                result.update(connection_id=connection_id, connection_revision=revision,
                              account_id=row['account_id'], private=True, mutations_supported=False)
                result['request_receipts'] = self.receipts.page(observer.identity, 0, 100)
                guard()
                return result
            finally:
                observer.end()
        finally:
            self.admission.release()
