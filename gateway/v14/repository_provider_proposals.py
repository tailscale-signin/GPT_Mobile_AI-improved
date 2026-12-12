"""Provider-native draft proposals with exact retained source and target identities."""
from functools import partial
import json
import re
from urllib.parse import parse_qs, quote, urlencode, urlsplit

import requests

from v14.engineering_secret_scan import require_safe_publication
from v14.code_graph.public_github import bounded_chunks
from v14.repository_provider_access import PrivateProviderSource, ProviderAccessError, private_request, branch_name


def proposal_request(request):
    if (not branch_name(request.get('target_branch')) or request.get('target_branch') == request.get('branch')
            or not isinstance(request.get('base_sha'), str) or not re.fullmatch(r'[a-f0-9]{40}', request['base_sha'])
            or not isinstance(request.get('title'), str) or not request['title'].strip()
            or len(request['title'].encode()) > 200 or any(ord(c) < 32 for c in request['title'])
            or not isinstance(request.get('description'), str) or '\0' in request['description']
            or len(request['description'].encode()) > 8192):
        raise ProviderAccessError('PROVIDER_PROPOSAL_INVALID', 400)
    require_safe_publication([], request['title'] + '\n' + request['description'])


def description(request):
    return request['description'] + '\n\n<!-- gateway-provider-operation:' + request['operation_id'] + ' -->'


def title(row, request):
    return ('Draft: ' if row['provider'] == 'gitlab' and not request['title'].lower().startswith('draft:') else '') + request['title']


class ProviderProposals(PrivateProviderSource):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, **kwargs)
        self.project_path = (self.root.removesuffix('/repository/') if self.row['provider'] == 'gitlab' else self.root.rstrip('/'))
        self.proposal_path = self.project_path + ('/merge_requests' if self.row['provider'] == 'gitlab' else '/pullrequests')

    def allowed_path(self, path):
        return (super().allowed_path(path) or path == self.project_path or path == self.proposal_path
                or path.startswith(self.proposal_path + '/'))

    def repository_id(self):
        value = json.loads(self.fetch(self.origin + self.project_path, 32768))
        if not isinstance(value, dict):
            raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
        name = value.get('path_with_namespace' if self.row['provider'] == 'gitlab' else 'full_name')
        identity = value.get('id' if self.row['provider'] == 'gitlab' else 'uuid')
        if name != self.row['repository'] or type(identity) not in {int, str} or not str(identity):
            raise ProviderAccessError('PROVIDER_REPOSITORY_CHANGED', 409)
        return str(identity)

    def verify_refs(self, request):
        if self.branch(request['branch']) != request['commit_sha'] or self.branch(request['target_branch']) != request['base_sha']:
            raise ProviderAccessError('PROVIDER_PROPOSAL_REFS_CHANGED', 409)

    def projection(self, value, request, repository_id):
        """Inspect only identity fields; arbitrary provider URLs/text never become authority."""
        if not isinstance(value, dict):
            raise ProviderAccessError('PROVIDER_PROPOSAL_CHANGED', 409)
        identifier = value.get('iid' if self.row['provider'] == 'gitlab' else 'id')
        if (type(identifier) is not int or not 0 < identifier < 2 ** 63 or value.get('draft') is not True
                or value.get('title') != title(self.row, request) or value.get('description') != description(request)):
            raise ProviderAccessError('PROVIDER_PROPOSAL_CHANGED', 409)
        author = value.get('author')
        if not isinstance(author, dict):
            raise ProviderAccessError('PROVIDER_PROPOSAL_CHANGED', 409)
        if self.row['provider'] == 'gitlab':
            valid = (value.get('state') == 'opened' and str(author.get('id')) == self.row['account_id']
                     and value.get('source_branch') == request['branch'] and value.get('target_branch') == request['target_branch']
                     and value.get('sha') == request['commit_sha']
                     and str(value.get('source_project_id')) == repository_id
                     and str(value.get('target_project_id')) == repository_id)
            url = 'https://gitlab.com/' + self.row['repository'] + '/-/merge_requests/' + str(identifier)
        else:
            valid = value.get('state') == 'OPEN' and author.get('uuid') == self.row['account_id']
            for key, branch, sha in [('source', request['branch'], request['commit_sha']),
                                      ('destination', request['target_branch'], request['base_sha'])]:
                ref = value.get(key)
                if not isinstance(ref, dict):
                    valid = False
                    break
                target = ref.get('repository')
                valid = (valid and isinstance(ref.get('branch'), dict) and ref['branch'].get('name') == branch
                         and isinstance(ref.get('commit'), dict) and ref['commit'].get('hash') == sha
                         and isinstance(target, dict) and target.get('full_name') == self.row['repository']
                         and target.get('uuid') == repository_id)
            url = 'https://bitbucket.org/' + self.row['repository'] + '/pull-requests/' + str(identifier)
        if not valid:
            raise ProviderAccessError('PROVIDER_PROPOSAL_CHANGED', 409)
        return {'proposal_id': identifier, 'proposal_url': url, 'draft': True, 'repository_id': repository_id}

    def get(self, identifier, request, repository_id):
        if type(identifier) is not int or not 0 < identifier < 2 ** 63:
            raise ProviderAccessError('PROVIDER_PROPOSAL_CHANGED', 409)
        value = json.loads(self.fetch(self.origin + self.proposal_path + '/' + str(identifier), 65536))
        return self.projection(value, request, repository_id)

    def create(self, request, repository_id, before_dispatch, *, post=None):
        if self._token in request['title'] or self._token in request['description']:
            raise ProviderAccessError('PROVIDER_GENERATED_CREDENTIAL', 400)
        if self.row['provider'] == 'gitlab':
            body = {'source_branch': request['branch'], 'target_branch': request['target_branch'],
                    'title': title(self.row, request), 'description': description(request),
                    'remove_source_branch': False, 'squash': False}
            headers = {'PRIVATE-TOKEN': self._token}
        else:
            body = {'source': {'branch': {'name': request['branch']}, 'commit': {'hash': request['commit_sha']}},
                    'destination': {'branch': {'name': request['target_branch']}, 'commit': {'hash': request['base_sha']}},
                    'title': request['title'], 'description': description(request), 'draft': True, 'close_source_branch': False}
            headers = {'Authorization': 'Bearer ' + self._token}
        self.guard()
        with self.observer.context('PRIVATE_PROVIDER_DRAFT_CREATE', self.proposal_path, method='POST') as receipt:
            before_dispatch()
            self.guard()
            try:
                with (post or partial(private_request, 'POST'))(self.origin + self.proposal_path, headers=headers,
                        json=body, auth=lambda request: request, allow_redirects=False, stream=True, timeout=(5, 12)) as response:
                    receipt['status'] = response.status_code
                    if response.status_code != 201:
                        raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409)
                    raw = b''.join(bounded_chunks(response, 65536, 15))
                    self.guard()
                    value = json.loads(raw)
                    return self.projection(value, request, repository_id)
            except requests.RequestException:
                raise ProviderAccessError('PROVIDER_MUTATION_UNCONFIRMED', 409) from None

    def find(self, request, repository_id):
        matches, seen = [], set()
        for page in range(1, 11):
            if self.row['provider'] == 'gitlab':
                query = dict(scope='all', state='all', source_branch=request['branch'], target_branch=request['target_branch'],
                             per_page=20, page=page)
            else:
                query = dict(state=['OPEN', 'MERGED', 'DECLINED', 'SUPERSEDED'], pagelen=20, page=page,
                             q='source.branch.name = "' + request['branch'] + '" AND destination.branch.name = "' + request['target_branch'] + '"')
            info = {}
            value = json.loads(self.fetch(self.origin + self.proposal_path + '?' + urlencode(query, doseq=True),
                                         512 * 1024, page_info=info))
            if self.row['provider'] == 'gitlab':
                rows, more = value, info.get('next')
                if more is None and isinstance(rows, list) and len(rows) == 20:
                    more = str(page + 1)
                if more and more != str(page + 1):
                    raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
            else:
                if not isinstance(value, dict):
                    raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
                rows, more = value.get('values'), value.get('next')
                if more:
                    url = urlsplit(more)
                    if (url._replace(query='', fragment='').geturl() != self.origin + self.proposal_path
                            or url.fragment or parse_qs(url.query).get('page') != [str(page + 1)]):
                        raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
            if not isinstance(rows, list) or len(rows) > 20:
                raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
            for row in rows:
                if not isinstance(row, dict):
                    raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
                identifier = row.get('iid' if self.row['provider'] == 'gitlab' else 'id')
                if type(identifier) is not int or identifier in seen:
                    raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_CHANGED', 409)
                seen.add(identifier)
                if row.get('description') == description(request):
                    matches.append(self.projection(row, request, repository_id))
            if not more:
                if len(matches) > 1:
                    raise ProviderAccessError('PROVIDER_PROPOSAL_AMBIGUOUS', 409)
                return matches[0] if matches else None
        raise ProviderAccessError('PROVIDER_PROPOSAL_INVENTORY_INCOMPLETE', 409)
