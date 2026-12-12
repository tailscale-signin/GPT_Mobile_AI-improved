"""Named GitHub inspections inside the current engineering execution owner.

Model arguments never contain URLs, query documents, credentials or mutations.
Collection pages and their continuations are retained in the existing encrypted
artifact store. Completeness describes the observed pagination, not an atomic
snapshot of mutable GitHub state or independent acceptance proof.
"""
import copy
import hashlib
import re
import time
from urllib.parse import parse_qsl, urlencode, urlsplit

from v14 import github_collection
from v14.execution_binding import canonical, fingerprint
from v14.workspace_checkpoint import save
from v14.workspace_process import identifier

PAGE_SIZE = 50
MAX_PAGES = 128
MAX_CAPTURES = 16
MAX_PAGE_BYTES = 256 * 1024
MAX_PREVIEW_BYTES = 12000

# path, collection key, required identifier, supported state filters.
REST_OPERATIONS = {
    'milestones': ('/milestones', None, None, {'open', 'closed', 'all'}),
    'issue_blocked_by': ('/issues/{issue_number}/dependencies/blocked_by', None, 'issue_number', set()),
    'issue_blocking': ('/issues/{issue_number}/dependencies/blocking', None, 'issue_number', set()),
    'environments': ('/environments', 'environments', None, set()),
    'deployments': ('/deployments', None, None, set()),
    'deployment_statuses': ('/deployments/{deployment_id}/statuses', None, 'deployment_id', set()),
    'dependabot_alerts': ('/dependabot/alerts', None, None, {'open', 'fixed', 'dismissed', 'auto_dismissed'}),
    'code_scanning_alerts': ('/code-scanning/alerts', None, None, {'open', 'dismissed', 'fixed'}),
    'secret_scanning_alerts': ('/secret-scanning/alerts?hide_secret=true', None, None, {'open', 'resolved'}),
    'webhooks': ('/hooks', None, None, set()),
    'webhook_deliveries': ('/hooks/{hook_id}/deliveries', None, 'hook_id', set()),
}

# These collections do not accept an offset-based first-page parameter.
CURSOR_FIRST = {'webhook_deliveries': 'cursor', 'dependabot_alerts': 'after'}
CURSOR_CONTROLS = {'webhook_deliveries': {'cursor'}, 'dependabot_alerts': {'after', 'before'}}

# Fixed, version-reviewed query selections. Values are always GraphQL variables.
CONNECTION = 'totalCount pageInfo { hasNextPage endCursor } nodes { %s }'
GRAPH_OPERATIONS = {
    'projects': ('collection: projectsV2(first:$first,after:$after) { ' +
                 CONNECTION % 'id number title url closed createdAt updatedAt' + ' }', None),
    'issue_project_items': ('parent: issue(number:$number) { number collection: projectItems(first:$first,after:$after,includeArchived:true) { ' +
                 CONNECTION % 'id type isArchived createdAt updatedAt project { id number title url closed }' + ' } }', 'issue_number'),
    'discussions': ('collection: discussions(first:$first,after:$after,orderBy:{field:CREATED_AT,direction:ASC}) { ' +
                 CONNECTION % 'id number title url closed createdAt updatedAt category { id name } comments { totalCount }' + ' }', None),
    'discussion_comments': ('parent: discussion(number:$number) { number collection: comments(first:$first,after:$after) { ' +
                 CONNECTION % 'id bodyText url createdAt updatedAt isAnswer author { login } replies { totalCount }' + ' } }', 'discussion_number'),
    'packages': ('collection: packages(first:$first,after:$after,repositoryId:$repositoryId) { ' +
                 CONNECTION % 'id name packageType repository { nameWithOwner } latestVersion { id version platform preRelease }' + ' }', None),
}

FIELDS = {
    'milestones': ('id', 'number', 'title', 'state', 'open_issues', 'closed_issues', 'due_on', 'updated_at', 'html_url'),
    'issue_blocked_by': ('id', 'number', 'title', 'state', 'html_url', 'repository_url'),
    'issue_blocking': ('id', 'number', 'title', 'state', 'html_url', 'repository_url'),
    'environments': ('id', 'name', 'created_at', 'updated_at', 'html_url'),
    'deployments': ('id', 'sha', 'ref', 'task', 'environment', 'original_environment', 'created_at', 'updated_at',
                    'production_environment', 'transient_environment'),
    'deployment_statuses': ('id', 'state', 'created_at', 'updated_at', 'environment'),
    'dependabot_alerts': ('number', 'state', 'created_at', 'updated_at', 'fixed_at', 'dismissed_at', 'dismissed_reason', 'html_url'),
    'code_scanning_alerts': ('number', 'state', 'created_at', 'updated_at', 'fixed_at', 'dismissed_at', 'dismissed_reason', 'html_url'),
    'secret_scanning_alerts': ('number', 'state', 'secret_type', 'secret_type_display_name', 'created_at', 'updated_at',
                              'resolution', 'resolved_at', 'validity', 'push_protection_bypassed', 'publicly_leaked', 'html_url'),
    'webhooks': ('id', 'name', 'active', 'events', 'created_at', 'updated_at'),
    'webhook_deliveries': ('id', 'guid', 'delivered_at', 'redelivery', 'duration', 'status', 'status_code',
                           'event', 'action', 'installation_id', 'repository_id', 'throttled_at'),
    'projects': ('id', 'number', 'title', 'url', 'closed', 'createdAt', 'updatedAt'),
    'issue_project_items': ('id', 'type', 'isArchived', 'createdAt', 'updatedAt'),
    'discussions': ('id', 'number', 'title', 'url', 'closed', 'createdAt', 'updatedAt'),
    'discussion_comments': ('id', 'bodyText', 'url', 'createdAt', 'updatedAt', 'isAnswer'),
    'packages': ('id', 'name', 'packageType'),
}


def fields(value, names, *, limit=2000):
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid record')
    result, omissions = {}, {}
    for name in names:
        if name not in value:
            continue
        child = value[name]
        if isinstance(child, str):
            result[name] = child[:limit]
            if len(child) > limit:
                omissions[name] = len(child) - limit
        elif child is None or type(child) in (int, float, bool):
            result[name] = child
        elif name == 'events' and isinstance(child, list) and all(isinstance(item, str) for item in child):
            result[name] = [item[:80] for item in child[:100]]
            if len(child) > 100 or any(len(item) > 80 for item in child):
                omissions[name] = 'BOUNDED_EVENT_NAMES'
        else:
            raise ValueError('GitHub returned an invalid field shape')
    if omissions:
        result['field_omissions'] = omissions
    return result


def record(operation, value):
    """Whitelist diagnostic fields before raw provider data enters any receipt."""
    if not isinstance(value, dict):
        raise ValueError('GitHub returned an invalid record')
    identity = value.get('id', value.get('number'))
    if (type(identity) not in (int, str) or type(identity) is int and identity <= 0
            or isinstance(identity, str) and (not 1 <= len(identity) <= 256 or any(ord(char) < 32 for char in identity))):
        raise ValueError('GitHub returned an invalid record identity')
    result = fields(value, FIELDS[operation])
    if operation == 'environments':
        policy = value.get('deployment_branch_policy')
        if policy is not None:
            result['deployment_branch_policy'] = fields(policy, ('protected_branches', 'custom_branch_policies'))
        rules = value.get('protection_rules', [])
        if not isinstance(rules, list) or len(rules) > 20:
            raise ValueError('Invalid environment protection rules')
        result['protection_rules'] = [fields(row, ('id', 'type', 'wait_timer', 'prevent_self_review')) for row in rules]
    elif operation == 'dependabot_alerts':
        dependency = value.get('dependency')
        vulnerability = value.get('security_vulnerability')
        advisory = value.get('security_advisory')
        if dependency is not None:
            result['dependency'] = fields(dependency, ('manifest_path', 'scope', 'relationship'))
            if dependency.get('package') is not None:
                result['dependency']['package'] = fields(dependency['package'], ('ecosystem', 'name'))
        if vulnerability is not None:
            result['vulnerability'] = fields(vulnerability, ('severity', 'vulnerable_version_range'))
            if vulnerability.get('first_patched_version') is not None:
                result['vulnerability']['first_patched_version'] = fields(vulnerability['first_patched_version'], ('identifier',))
        if advisory is not None:
            result['advisory'] = fields(advisory, ('ghsa_id', 'cve_id', 'severity', 'summary', 'updated_at'))
    elif operation == 'code_scanning_alerts':
        for name, keys in (('rule', ('id', 'name', 'severity', 'security_severity_level')),
                           ('tool', ('name', 'version', 'guid'))):
            if value.get(name) is not None:
                result[name] = fields(value[name], keys)
        instance = value.get('most_recent_instance')
        if instance is not None:
            result['instance'] = fields(instance, ('ref', 'commit_sha', 'state', 'analysis_key', 'category'))
            if instance.get('location') is not None:
                result['instance']['location'] = fields(instance['location'], ('path', 'start_line', 'end_line', 'start_column', 'end_column'))
    elif operation == 'issue_project_items':
        result['project'] = fields(value.get('project'), ('id', 'number', 'title', 'url', 'closed'))
    elif operation in {'discussions', 'discussion_comments'}:
        name = 'category' if operation == 'discussions' else 'author'
        if value.get(name) is not None:
            result[name] = fields(value[name], ('id', 'name') if name == 'category' else ('login',))
        counts = 'comments' if operation == 'discussions' else 'replies'
        if value.get(counts) is not None:
            count = value[counts].get('totalCount')
            if type(count) is not int or count < 0:
                raise ValueError('Invalid discussion comment count')
            result[counts + '_count'] = count
    elif operation == 'packages' and value.get('latestVersion') is not None:
        result['latestVersion'] = fields(value['latestVersion'], ('id', 'version', 'platform', 'preRelease'))
    return result


def _parameters(action):
    operation = action.get('operation')
    if not isinstance(operation, str) or operation not in REST_OPERATIONS and operation not in GRAPH_OPERATIONS:
        raise ValueError('Select an advertised GitHub inspection operation')
    path, key, required, states = (REST_OPERATIONS[operation] if operation in REST_OPERATIONS else
                                  (None, None, GRAPH_OPERATIONS[operation][1], set()))
    allowed = {'action', 'head_sha', 'operation', 'capture_id', 'cursor', 'state', 'result_offset'} | ({required} if required else set())
    if set(action) - allowed:
        raise ValueError('GitHub inspection does not accept paths, query documents or mutation parameters')
    parameters = {'operation': operation}
    if required:
        value = action.get(required)
        if type(value) is not int or not 0 < value < 2 ** 63:
            raise ValueError('Select a positive observed GitHub record identifier')
        parameters[required] = value
        if path is not None:
            path = path.format(**{required: value})
    state = action.get('state')
    if state is not None:
        if not isinstance(state, str) or state not in states:
            raise ValueError('Unsupported state filter for this GitHub collection')
        parameters['state'] = state
        path += ('&' if '?' in path else '?') + urlencode({'state': state})
    return parameters, path, key


def capabilities():
    return {'operations': [{'operation': name, 'required_identifier': row[2], 'state_filters': sorted(row[3])}
                           for name, row in REST_OPERATIONS.items()] +
                          [{'operation': name, 'required_identifier': row[1], 'state_filters': []}
                           for name, row in GRAPH_OPERATIONS.items()],
            'mode': 'READ_ONLY', 'page_size': PAGE_SIZE, 'maximum_pages': MAX_PAGES,
            'continuation': 'Reuse capture_id and exact next_cursor; page a bounded preview with next_result_offset as result_offset',
            'authority': 'Existing task account and repository only'}


def _scope(job, parameters, credential):
    actor = job.get('data', {}).get('actor_id')
    principal = job.get('principal')
    if type(actor) is not int or actor <= 0 or not isinstance(principal, str) or not principal:
        raise PermissionError('The accepted task account and principal are required')
    repository = job['request'].get('repository')
    if not isinstance(repository, str) or not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository):
        raise ValueError('Select the accepted GitHub repository')
    binding = fingerprint([job['id'], principal, repository, job['data']['head_sha'], actor, credential,
                           job.get('execution_binding'), job['request'].get('execution_binding_id'),
                           job['data'].get('permission_revision'), job['data'].get('admission'), parameters])
    return binding, actor, repository


def _live(backend, job):
    cancellation = backend.cancellation(job)
    if cancellation.is_set():
        raise InterruptedError('GitHub inspection stopped')
    store = getattr(getattr(backend, 'private_artifacts', None), 'store', None)
    if store is None or not callable(getattr(store, 'assert_claim', None)):
        raise ValueError('GitHub inspection requires the existing private execution journal')
    store.assert_claim(job)


def _projection(operation, key):
    def project(document):
        rows = document.get(key) if key and isinstance(document, dict) else document if key is None else None
        if not isinstance(rows, list) or len(rows) > PAGE_SIZE:
            raise ValueError('GitHub returned an invalid collection page')
        result = {'items': [record(operation, row) for row in rows]}
        if key and 'total_count' in document:
            total = document['total_count']
            if type(total) is not int or total < 0:
                raise ValueError('GitHub returned an invalid collection total')
            result['total_count'] = total
        if len(canonical(result).encode()) > MAX_PAGE_BYTES:
            raise ValueError('Projected GitHub page exceeds the private evidence allowance')
        return result
    return project


def _graphql(backend, parameters, metadata, repository, position, api_options):
    operation = parameters['operation']
    selection, required = GRAPH_OPERATIONS[operation]
    owner, name = repository.split('/')
    variables = {'owner': owner, 'repo': name, 'first': PAGE_SIZE, 'after': position[1]}
    definitions = '$owner:String!,$repo:String!,$first:Int!,$after:String'
    if required:
        definitions += ',$number:Int!'
        variables['number'] = parameters[required]
    if operation == 'packages':
        node = metadata.get('node_id')
        if not isinstance(node, str) or not 1 <= len(node) <= 256:
            raise ValueError('Package inspection requires the observed repository node identity')
        definitions += ',$repositoryId:ID!'
        variables['repositoryId'] = node
    query = 'query GatewaySurface(' + definitions + '){repository(owner:$owner,name:$repo){id nameWithOwner ' + selection + '}}'

    def project(document):
        if not isinstance(document, dict) or document.get('errors'):
            raise ValueError('GitHub GraphQL capability unavailable or returned incomplete evidence')
        data = document.get('data')
        repo = data.get('repository') if isinstance(data, dict) else None
        if (not isinstance(repo, dict) or not isinstance(repo.get('nameWithOwner'), str)
                or repo['nameWithOwner'].casefold() != repository.casefold()
                or metadata.get('node_id') is not None and repo.get('id') != metadata['node_id']):
            raise ValueError('GraphQL evidence belongs to another repository')
        source = repo.get('parent') if required else repo
        if not isinstance(source, dict) or required and source.get('number') != parameters[required]:
            raise ValueError('GraphQL evidence belongs to another issue or discussion')
        collection = source.get('collection')
        if not isinstance(collection, dict):
            raise ValueError('GitHub did not provide the requested GraphQL collection')
        rows, info, total = (collection.get(field) for field in ('nodes', 'pageInfo', 'totalCount'))
        if (not isinstance(rows, list) or len(rows) > PAGE_SIZE or not isinstance(info, dict)
                or type(info.get('hasNextPage')) is not bool or type(total) is not int or total < 0):
            raise ValueError('Invalid GraphQL collection contract')
        next_cursor = info.get('endCursor') if info['hasNextPage'] else None
        if info['hasNextPage'] and (not isinstance(next_cursor, str) or not 1 <= len(next_cursor) <= 4096):
            raise ValueError('GraphQL omitted the next collection cursor')
        if operation == 'packages' and any(not isinstance(row, dict) or not isinstance(row.get('repository'), dict)
                or not isinstance(row['repository'].get('nameWithOwner'), str)
                or row['repository']['nameWithOwner'].casefold() != repository.casefold() for row in rows):
            raise ValueError('A package is not bound to the selected repository')
        result = {'items': [record(operation, row) for row in rows], 'total_count': total,
                  'next_position': ['after', next_cursor] if next_cursor is not None else None}
        if len(canonical(result).encode()) > MAX_PAGE_BYTES:
            raise ValueError('Projected GraphQL page exceeds the private evidence allowance')
        return result
    return backend.api('/graphql', 'POST', {'query': query, 'variables': variables},
                       result_projection=project, **api_options)


def _preview(artifacts, job, reference, *, reused, offset=0):
    page = artifacts.json_value(job, reference)
    if not 0 <= offset <= len(page['items']):
        raise ValueError('GitHub preview offset exceeds the retained page')
    result = {key: value for key, value in page.items() if key != 'items'}
    result.update(result_ref=reference, items=[], omitted_items=0, retained_page=reused,
                  evidence_scope='MUTABLE_GITHUB_OBSERVATION', atomic_snapshot=False,
                  completion_authority=False)
    for index, row in enumerate(page['items'][offset:], offset):
        if len(canonical(dict(result, items=result['items'] + [row])).encode()) > MAX_PREVIEW_BYTES - 512:
            if not result['items']:
                # A single multi-field/Unicode record may exceed the model
                # window. Preserve its exact identity and original artifact row
                # without returning a cursor which makes no forward progress.
                compact = {key: row[key] for key in ('id', 'number') if key in row}
                compact.update(preview_omitted=True, artifact_row_index=index,
                               retained_field_names=sorted(set(row) - set(compact)))
                if len(canonical(dict(result, items=[compact])).encode()) > MAX_PREVIEW_BYTES - 512:
                    raise ValueError('GitHub record identity exceeds the preview allowance')
                result['items'].append(compact)
            break
        result['items'].append(row)
    result['omitted_items'] = len(page['items']) - len(result['items'])
    result['preview_complete'] = result['omitted_items'] == 0 and not any(row.get('preview_omitted') for row in result['items'])
    result['result_offset'] = offset
    end = offset + len(result['items'])
    result['next_result_offset'] = end if end < len(page['items']) else None
    return result


def _deliver(backend, job, reference, scope, parameters, *, reused, offset=0):
    result = _preview(backend.private_artifacts, job, reference, reused=reused, offset=offset)
    # Ciphertext readback can overlap retirement or a connection-settings change.
    # Recheck the original owner and account after materializing the result.
    _live(backend, job)
    credential = hashlib.sha256(backend.token(read_only=True).encode()).hexdigest()
    if _scope(job, parameters, credential)[0] != scope:
        raise PermissionError('GitHub capture authority changed before delivery')
    return result


def act(backend, job, action):
    if action.get('head_sha') != job['data']['head_sha']:
        raise ValueError('GitHub inspection must retain the accepted source identity')
    if action.get('operation') == 'capabilities':
        if set(action) - {'action', 'head_sha', 'operation'}:
            raise ValueError('Capability discovery takes no provider arguments')
        return capabilities()
    parameters, relative, key = _parameters(action)
    capture_id = identifier(action.get('capture_id'))
    offset = action.get('result_offset', 0)
    if type(offset) is not int or not 0 <= offset <= PAGE_SIZE:
        raise ValueError('Select a bounded nonnegative result_offset')
    cursor = action.get('cursor')
    if cursor is not None and (not isinstance(cursor, str) or not re.fullmatch('[a-f0-9]{64}', cursor)):
        raise ValueError('Use the exact retained GitHub continuation')
    page_key = cursor or 'FIRST'
    _live(backend, job)
    credential = hashlib.sha256(backend.token(read_only=True).encode()).hexdigest()
    scope, actor, repository = _scope(job, parameters, credential)
    captures = job['data'].get('workspace_github_captures', {})
    saved = captures.get(capture_id)
    if saved is not None and saved['scope'] != scope:
        raise PermissionError('This capture belongs to another task, account, source or query')
    if saved is None and (cursor is not None or len(captures) >= MAX_CAPTURES):
        raise ValueError('Select an existing capture or a remaining bounded capture slot')
    if offset and (saved is None or page_key not in saved['pages']):
        raise ValueError('Read the provider page before paging its retained result')
    if saved is not None and page_key not in saved['pages'] and cursor != saved['next_cursor']:
        raise ValueError('The requested continuation was not observed in this capture')
    if saved is not None and page_key not in saved['pages'] and saved['page_count'] >= MAX_PAGES:
        raise ValueError('GitHub inspection reached its accepted pagination bound')
    # A retained private page still requires live access to its selected repository.
    # The captured credential and actor are rechecked by the normal transport.
    api_options = dict(job=job, read_only=True, expected_actor=actor, expected_credential_digest=credential)
    root = backend.root(job)
    metadata = backend.api(root, result_projection=lambda value: fields(value, ('id', 'full_name', 'node_id')), **api_options)
    if (type(metadata.get('id')) is not int or metadata['id'] <= 0
            or str(metadata.get('full_name', '')).casefold() != repository.casefold()):
        raise PermissionError('The selected repository identity changed')
    if saved is not None and saved['repository_id'] != metadata['id']:
        raise PermissionError('The selected repository identity changed')
    artifacts = backend.private_artifacts
    if saved is not None and page_key in saved['pages']:
        _live(backend, job)
        return _deliver(backend, job, saved['pages'][page_key], scope, parameters, reused=True, offset=offset)
    state = copy.deepcopy(saved) if saved is not None else {
        'scope': scope, 'parameters': parameters, 'repository_id': metadata['id'], 'pages': {}, 'positions': [],
        'page_count': 0, 'record_count': 0, 'next_cursor': None,
        'next_position': ([CURSOR_FIRST[parameters['operation']], ''] if parameters['operation'] in CURSOR_FIRST else ['page', '1'])
                         if relative is not None else ['after', None], 'total': None}
    position = state['next_position']
    if position is None:
        raise ValueError('This GitHub capture is already complete')
    if relative is None:
        document = _graphql(backend, parameters, metadata, repository, position, api_options)
        following = document['next_position']
    else:
        original = urlsplit(root + relative)
        query = parse_qsl(original.query, keep_blank_values=True)
        pagination = CURSOR_CONTROLS.get(parameters['operation'], {'page', 'after', 'before'})
        if position[0] not in pagination:
            raise ValueError('Retained GitHub continuation uses an unsupported pagination parameter')
        controls = [tuple(position)] if position[1] else []
        path = original.path + '?' + urlencode(query + [('per_page', PAGE_SIZE)] + controls)
        info = {}
        document = backend.api(path, page_info=info, result_projection=_projection(parameters['operation'], key), **api_options)
        if 'link' not in info:
            raise ValueError('The GitHub transport did not retain pagination metadata')
        following = github_collection.next_query(info['link'], original, query, PAGE_SIZE, state['page_count'] + 1,
                                                 pagination_parameters=pagination)
    rows = document['items']
    position_hash = fingerprint(position)
    if position_hash in state['positions'] or following is not None and (not rows or fingerprint(list(following)) in state['positions'] + [position_hash]):
        raise ValueError('GitHub returned a repeating or empty continuation')
    identities = artifacts.json_value(job, state['identities_ref']) if state.get('identities_ref') else []
    seen = set(identities)
    for row in rows:
        identity = row.get('id', row.get('number'))
        if type(identity) not in (int, str) or type(identity) is int and identity <= 0 or isinstance(identity, str) and not identity:
            raise ValueError('GitHub collection contains a record without identity')
        digest = fingerprint([type(identity).__name__, identity])
        if digest in seen:
            raise ValueError('GitHub collection contains duplicate or overlapping records')
        seen.add(digest)
        identities.append(digest)
    total = document.get('total_count')
    if total is not None and state['total'] is not None and total != state['total']:
        raise ValueError('GitHub collection total changed during capture')
    total = total if total is not None else state['total']
    count = state['record_count'] + len(rows)
    if total is not None and (count > total or following is None and count != total):
        raise ValueError('GitHub collection does not match its observed total')
    next_cursor = fingerprint([scope, state['page_count'] + 1, following, rows]) if following is not None else None
    page = {'capture_id': capture_id, 'operation': parameters['operation'], 'repository': repository,
            'source_sha': job['data']['head_sha'], 'observed_at_ms': int(time.time() * 1000),
            'page_number': state['page_count'] + 1, 'page_count': state['page_count'] + 1,
            'page_record_count': len(rows), 'record_count': count, 'total_count': total,
            'pagination_complete': following is None, 'next_cursor': next_cursor, 'items': rows,
            'filters': {name: value for name, value in parameters.items() if name != 'operation'}}
    _live(backend, job)
    # Only completely checked pages can advance the durable continuation. A lost
    # HTTP response retries the original read; it cannot skip an unread page.
    def retain(db):
        reference = artifacts.put_json(job, page, 'github-inspection-page', transaction=db)
        state.update(page_count=state['page_count'] + 1, record_count=count, total=total,
                     next_position=list(following) if following else None, next_cursor=next_cursor,
                     identities_ref=artifacts.put_json(job, identities, 'github-inspection-identities', transaction=db))
        state['positions'].append(position_hash)
        state['pages'][page_key] = reference
        # The original state/revision/lease/epoch fence and both new artifact pins
        # commit together. A turnover or checkpoint failure rolls back every byte.
        save(backend, job, 'workspace_github_captures', state, member=capture_id, transaction=db)
        return reference
    reference = artifacts.store.tx(retain)
    job['data'].setdefault('workspace_github_captures', {})[capture_id] = state
    return _deliver(backend, job, reference, scope, parameters, reused=False)
