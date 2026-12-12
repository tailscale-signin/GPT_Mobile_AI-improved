"""Named GitHub inspections inside the current engineering execution owner.

Model arguments never contain URLs, query documents, credentials or mutations.
Collection pages and their continuations are retained in the existing encrypted
artifact store. Completeness describes the observed pagination, not an atomic
snapshot of mutable GitHub state or independent acceptance proof.
"""
from v14.github_origins import job_token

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
    'milestone_issues': ('/issues?milestone={milestone_number}', None, 'milestone_number', {'open', 'closed', 'all'}),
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
# Global node IDs may only come from a previous verified page under this job.
PARENTS = {'discussion_replies': 'discussion_comments', 'package_versions': 'packages'}
PARENT_IDENTITIES = {
    'discussion_replies': '... on DiscussionComment { id discussion { number repository { id nameWithOwner } } }',
    'package_versions': '... on Package { id repository { id nameWithOwner } }',
}
GRAPH_OPERATIONS = {
    'pull_request_project_items': ('parent: pullRequest(number:$number) { number collection: projectItems(first:$first,after:$after,includeArchived:true) { ' +
                 CONNECTION % 'id type isArchived createdAt updatedAt project { id number title url closed }' + ' } }', 'pull_request_number'),
    'discussion_replies': ('... on DiscussionComment { id discussion { number repository { id nameWithOwner } } collection: replies(first:$first,after:$after) { ' +
                 CONNECTION % 'id bodyText url createdAt updatedAt isAnswer author { login } replyTo { id }' + ' } }', 'comment_id'),
    'package_versions': ('... on Package { id repository { id nameWithOwner } collection: versions(first:$first,after:$after) { ' +
                 CONNECTION % 'id version platform preRelease package { id }' + ' } }', 'package_id'),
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
    'milestone_issues': ('id', 'number', 'title', 'state', 'updated_at', 'html_url'),
    'pull_request_project_items': ('id', 'type', 'isArchived', 'createdAt', 'updatedAt'),
    'discussion_replies': ('id', 'bodyText', 'url', 'createdAt', 'updatedAt', 'isAnswer'),
    'package_versions': ('id', 'version', 'platform', 'preRelease'),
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
    elif operation == 'milestone_issues':
        result['kind'] = 'PULL_REQUEST' if value.get('pull_request') is not None else 'ISSUE'
        result['milestone'] = fields(value.get('milestone'), ('id', 'number', 'title', 'state'))
    elif operation in {'issue_project_items', 'pull_request_project_items'}:
        result['project'] = fields(value.get('project'), ('id', 'number', 'title', 'url', 'closed'))
    elif operation in {'discussions', 'discussion_comments', 'discussion_replies'}:
        name = 'category' if operation == 'discussions' else 'author'
        if value.get(name) is not None:
            result[name] = fields(value[name], ('id', 'name') if name == 'category' else ('login',))
        counts = 'comments' if operation == 'discussions' else 'replies'
        if value.get(counts) is not None:
            count = value[counts].get('totalCount')
            if type(count) is not int or count < 0:
                raise ValueError('Invalid discussion comment count')
            result[counts + '_count'] = count
        if operation == 'discussion_replies':
            result['replyTo'] = fields(value.get('replyTo'), ('id',))
    elif operation == 'packages' and value.get('latestVersion') is not None:
        result['latestVersion'] = fields(value['latestVersion'], ('id', 'version', 'platform', 'preRelease'))
    elif operation == 'package_versions':
        result['package'] = fields(value.get('package'), ('id',))
    return result


def _parameters(action):
    operation = action.get('operation')
    if not isinstance(operation, str) or operation not in REST_OPERATIONS and operation not in GRAPH_OPERATIONS:
        raise ValueError('Select an advertised GitHub inspection operation')
    path, key, required, states = (REST_OPERATIONS[operation] if operation in REST_OPERATIONS else
                                  (None, None, GRAPH_OPERATIONS[operation][1], set()))
    allowed = {'action', 'head_sha', 'operation', 'capture_id', 'cursor', 'state', 'result_offset'} | ({required} if required else set())
    if operation in PARENTS:
        allowed |= {'parent_capture_id', 'parent_page_cursor'}
    if set(action) - allowed:
        raise ValueError('GitHub inspection does not accept paths, query documents or mutation parameters')
    parameters = {'operation': operation}
    if operation in PARENTS:
        value = action.get(required)
        cursor = action.get('parent_page_cursor', 'FIRST')
        if (not isinstance(value, str) or not re.fullmatch(r'[A-Za-z0-9_+=/-]{1,256}', value)
                or not isinstance(cursor, str) or not re.fullmatch('FIRST|[a-f0-9]{64}', cursor)):
            raise ValueError('Select an exact parent ID and its retained page')
        parameters.update(parent_capture_id=identifier(action.get('parent_capture_id')), parent_page_cursor=cursor)
        parameters[required] = value
    elif required:
        value = action.get(required)
        maximum = 2 ** 31 if operation in GRAPH_OPERATIONS else 2 ** 63
        if type(value) is not int or not 0 < value < maximum:
            raise ValueError('Select a positive observed GitHub record identifier')
        parameters[required] = value
        if path is not None:
            path = path.format(**{required: value})
    state = action.get('state', 'all' if operation == 'milestone_issues' else None)
    if state is not None:
        if not isinstance(state, str) or state not in states:
            raise ValueError('Unsupported state filter for this GitHub collection')
        parameters['state'] = state
        path += ('&' if '?' in path else '?') + urlencode({'state': state})
    return parameters, path, key


# Fixed operation lists. The caller cannot supply a URL, an API version, a
# fallback mutation, or an arbitrary sequence of steps.
REST_PIN = '2022-11-28'
WORKFLOWS = {
    'issue_review': ('issue_number', 'has_issues', ('issue_blocked_by', 'issue_blocking', 'issue_project_items')),
    'pull_request_review': ('pull_request_number', None, ('projects', 'pull_request_project_items')),
    'discussion_review': ('discussion_number', 'has_discussions', ('discussions', 'discussion_comments')),
    'milestone_review': ('milestone_number', 'has_issues', ('milestones', 'milestone_issues')),
    'delivery_inventory': (None, None, ('environments', 'deployments', 'packages')),
}
WORKFLOW_PAGE_LIMIT = 4


def _workflow(backend, job, action):
    name = action.get('workflow')
    if not isinstance(name, str) or name not in WORKFLOWS:
        raise ValueError('Select a supported read-only workflow')
    required, feature, operations = WORKFLOWS[name]
    expected = {'action', 'head_sha', 'operation', 'workflow', 'capture_id'} | ({required} if required else set())
    if set(action) != expected or required and (type(action[required]) is not int or not 0 < action[required] < 2**31):
        raise ValueError('Use the exact workflow parameters and observed resource number')
    base = identifier(action['capture_id'])
    _live(backend, job)
    credential = hashlib.sha256(job_token(backend, job, read_only=True).encode()).hexdigest()
    owner, actor, repository = _scope(job, action, credential)
    options = dict(job=job, read_only=True, expected_actor=actor, expected_credential_digest=credential)

    def supported(value):
        if (not isinstance(value, list) or len(value) > 64 or REST_PIN not in value
                or not all(isinstance(item, str) and re.fullmatch(r'[0-9]{4}-[0-9]{2}-[0-9]{2}', item) for item in value)):
            raise ValueError('The selected GitHub server did not advertise the pinned REST version')
        return {'selected_version': REST_PIN}

    backend.api('/versions', result_projection=supported, **options)
    metadata = backend.api(backend.root(job), result_projection=lambda value: fields(
        value, ('id', 'full_name', 'has_issues', 'has_discussions')), **options)
    if (type(metadata.get('id')) is not int or metadata['id'] <= 0
            or str(metadata.get('full_name', '')).casefold() != repository.casefold()):
        raise PermissionError('The selected repository identity changed')
    if feature and metadata.get(feature) is not True:
        raise ValueError('The repository did not confirm the requested feature')

    def guard():
        _live(backend, job)
        current = hashlib.sha256(job_token(backend, job, read_only=True).encode()).hexdigest()
        if _scope(job, action, current)[0] != owner:
            raise PermissionError('The workflow account or task authority changed')

    # Each component commits its own encrypted page. Replaying the workflow
    # uses the original cursor, including after interruption between steps.
    steps, used = [], 0
    for operation in operations:
        guard()
        capture = 'wf_' + fingerprint([base, name, operation])[:40]
        step = dict(action='github_surface', head_sha=action['head_sha'], operation=operation, capture_id=capture)
        needed = REST_OPERATIONS[operation][2] if operation in REST_OPERATIONS else GRAPH_OPERATIONS[operation][1]
        if needed:
            step[needed] = action[needed]
        if operation == 'milestones':
            step['state'] = 'all'
        parameters, _, _ = _parameters(step)
        while True:
            state = job['data'].get('workspace_github_captures', {}).get(capture)
            if state:
                if state['scope'] != _scope(job, parameters, credential)[0] or state['repository_id'] != metadata['id']:
                    raise PermissionError('A retained workflow step belongs to another task, repository or request')
                if state['next_cursor'] is None or used >= WORKFLOW_PAGE_LIMIT:
                    break
                step['cursor'] = state['next_cursor']
            elif used >= WORKFLOW_PAGE_LIMIT:
                break
            guard()
            act(backend, job, step, workflow_guard=(credential, metadata['id']))
            used += 1
        steps.append({'operation': operation, 'transport': 'REST' if operation in REST_OPERATIONS else 'GRAPHQL',
                      'capture_id': capture, 'pages': state['page_count'] if state else 0,
                      'records': state['record_count'] if state else 0, 'parameters': parameters,
                      'pagination_complete': bool(state and state['next_cursor'] is None)})
    guard()
    return {'workflow': name, 'capture_id': base, 'steps': steps, 'rest_version': REST_PIN,
            'pages_fetched': used, 'pagination_complete': all(step['pagination_complete'] for step in steps),
            'atomic_snapshot': False, 'completion_authority': False}


def capabilities():
    return {'workflows': [{'operation': 'workflow', 'workflow': name, 'required_identifier': entry[0],
                           'steps': list(entry[2]), 'page_limit': WORKFLOW_PAGE_LIMIT,
                           'continuation': 'Repeat the original workflow with the same capture_id. Inspect step pages using their capture_id and parameters.'}
                          for name, entry in WORKFLOWS.items()],
            'operations': [{'operation': name, 'required_identifier': row[2], 'state_filters': sorted(row[3])}
                           for name, row in REST_OPERATIONS.items()] +
                          [{'operation': name, 'required_identifier': row[1], 'state_filters': [],
                            **({'parent_operation': PARENTS[name], 'parent_capture_id': 'required',
                                'parent_page_cursor': 'Cursor used for the parent page, omitted for first page'}
                               if name in PARENTS else {})}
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
                           job['data'].get('permission_revision'), job['data'].get('admission'), parameters, job['request'].get('github_host')])
    return binding, actor, repository


def _live(backend, job):
    cancellation = backend.cancellation(job)
    if cancellation.is_set():
        raise InterruptedError('GitHub inspection stopped')
    store = getattr(getattr(backend, 'private_artifacts', None), 'store', None)
    if store is None or not callable(getattr(store, 'assert_claim', None)):
        raise ValueError('GitHub inspection requires the existing private execution journal')
    store.assert_claim(job)


def _projection(operation, key, parameters=None):
    def project(document):
        rows = document.get(key) if key and isinstance(document, dict) else document if key is None else None
        if not isinstance(rows, list) or len(rows) > PAGE_SIZE:
            raise ValueError('GitHub returned an invalid collection page')
        result = {'items': [record(operation, row) for row in rows]}
        if operation == 'milestone_issues' and any(type(item['milestone'].get('number')) is not int
                or item['milestone']['number'] != parameters['milestone_number']
                or parameters['state'] != 'all' and item.get('state') != parameters['state'] for item in result['items']):
            raise ValueError('GitHub returned an issue outside the selected milestone or state')
        if key and 'total_count' in document:
            total = document['total_count']
            if type(total) is not int or total < 0:
                raise ValueError('GitHub returned an invalid collection total')
            result['total_count'] = total
        if len(canonical(result).encode()) > MAX_PAGE_BYTES:
            raise ValueError('Projected GitHub page exceeds the private evidence allowance')
        return result
    return project


def _observed_parent(backend, job, parameters, credential, repository_id):
    operation = parameters['operation']
    parent = job['data'].get('workspace_github_captures', {}).get(parameters['parent_capture_id'])
    if (not parent or parent['parameters']['operation'] != PARENTS[operation]
            or parent['repository_id'] != repository_id
            or parent['scope'] != _scope(job, parent['parameters'], credential)[0]):
        raise PermissionError('Select a parent inspection in the same authorized task')
    reference = parent['pages'].get(parameters['parent_page_cursor'])
    if reference is None:
        raise ValueError('Read the parent page before inspecting its children')
    page = backend.private_artifacts.json_value(job, reference)
    if (page.get('capture_id') != parameters['parent_capture_id'] or page.get('operation') != PARENTS[operation]
            or page.get('repository') != job['request']['repository'] or page.get('source_sha') != job['data']['head_sha']
            or page.get('filters') != {key: value for key, value in parent['parameters'].items() if key != 'operation'}):
        raise ValueError('The original parent page no longer matches its retained capture')
    ident = parameters[GRAPH_OPERATIONS[operation][1]]
    if sum(row['id'] == ident for row in page['items']) != 1:
        raise ValueError('The selected node was not present in this parent page')
    # Artifact materialization may overlap owner retirement or account changes.
    # Fence again before any global-node query can observe private children.
    _live(backend, job)
    if (hashlib.sha256(backend.token(read_only=True).encode()).hexdigest() != credential
            or parent['scope'] != _scope(job, parent['parameters'], credential)[0]):
        raise PermissionError('The parent capture authority changed during readback')
    return parent['parameters']


def _graphql(backend, parameters, metadata, repository, position, api_options, parent=None, *, parent_only=False):
    operation = parameters['operation']
    selection, required = GRAPH_OPERATIONS[operation]
    owner, name = repository.split('/')
    variables = {'owner': owner, 'repo': name, 'first': PAGE_SIZE, 'after': position[1]}
    definitions = '$owner:String!,$repo:String!,$first:Int!,$after:String'
    if operation in PARENTS:
        definitions += ',$node:ID!'
        variables['node'] = parameters[required]
        if parent_only:
            selection = PARENT_IDENTITIES[operation]
            definitions = '$owner:String!,$repo:String!,$node:ID!'
            variables.pop('first')
            variables.pop('after')
    elif required:
        definitions += ',$number:Int!'
        variables['number'] = parameters[required]
    if operation == 'packages':
        node = metadata.get('node_id')
        if not isinstance(node, str) or not 1 <= len(node) <= 256:
            raise ValueError('Package inspection requires the observed repository node identity')
        definitions += ',$repositoryId:ID!'
        variables['repositoryId'] = node
    target = 'repository(owner:$owner,name:$repo){id nameWithOwner '
    if operation in PARENTS:
        if not metadata.get('node_id'):
            raise ValueError('The repository node identity is required')
        target += '} parent: node(id:$node){'
    query = 'query GatewaySurface(' + definitions + '){' + target + selection + '}}'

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
        if operation in PARENTS:
            source = data.get('parent')
            if not isinstance(source, dict) or source.get('id') != parameters[required]:
                raise ValueError('GitHub returned another parent node')
            container = source
            if operation == 'discussion_replies':
                container = source.get('discussion')
                if (not isinstance(container, dict) or type(container.get('number')) is not int
                        or container['number'] != parent['discussion_number']):
                    raise ValueError('The selected comment belongs to another discussion')
            owner_repo = container.get('repository')
            if (not isinstance(owner_repo, dict) or owner_repo.get('id') != repo['id']
                    or str(owner_repo.get('nameWithOwner', '')).casefold() != repository.casefold()):
                raise ValueError('The parent node belongs to another repository')
            if parent_only:
                return {'parent_id': source['id'], 'repository_id': metadata['id']}
        elif not isinstance(source, dict) or required and (type(source.get('number')) is not int or source['number'] != parameters[required]):
            raise ValueError('GraphQL evidence belongs to another issue, pull request or discussion')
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
        if operation == 'discussion_replies' and any(not isinstance(row, dict) or not isinstance(row.get('replyTo'), dict)
                or row['replyTo'].get('id') != parameters['comment_id'] for row in rows):
            raise ValueError('GitHub returned a reply to another comment')
        if operation == 'package_versions' and any(not isinstance(row, dict) or not isinstance(row.get('package'), dict)
                or row['package'].get('id') != parameters['package_id'] for row in rows):
            raise ValueError('GitHub returned a version belonging to another package')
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
    credential = hashlib.sha256(job_token(backend, job, read_only=True).encode()).hexdigest()
    if _scope(job, parameters, credential)[0] != scope:
        raise PermissionError('GitHub capture authority changed before delivery')
    return result


def act(backend, job, action, *, workflow_guard=None):
    if action.get('head_sha') != job['data']['head_sha']:
        raise ValueError('GitHub inspection must retain the accepted source identity')
    if action.get('operation') == 'workflow':
        return _workflow(backend, job, action)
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
    credential = hashlib.sha256(job_token(backend, job, read_only=True).encode()).hexdigest()
    if workflow_guard and workflow_guard[0] != credential:
        raise PermissionError('The workflow credential changed')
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
    if workflow_guard and workflow_guard[1] != metadata['id']:
        raise PermissionError('The workflow repository changed')
    if saved is not None and saved['repository_id'] != metadata['id']:
        raise PermissionError('The selected repository identity changed')
    artifacts = backend.private_artifacts
    parent = (_observed_parent(backend, job, parameters, credential, metadata['id'])
              if parameters['operation'] in PARENTS else None)
    if saved is not None and page_key in saved['pages']:
        if parent is not None:
            _graphql(backend, parameters, metadata, repository, ['after', None], api_options, parent, parent_only=True)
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
        document = _graphql(backend, parameters, metadata, repository, position, api_options, parent)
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
        document = backend.api(path, page_info=info, result_projection=_projection(parameters['operation'], key, parameters), **api_options)
        if 'link' not in info:
            raise ValueError('The GitHub transport did not retain pagination metadata')
        following = github_collection.next_query(info['link'], original, query, PAGE_SIZE, state['page_count'] + 1,
                                                 pagination_parameters=pagination, api_origin=info.get('api_origin', 'https://api.github.com'))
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
            'filters': {name: value for name, value in parameters.items() if name != 'operation'},
            **({'github_host': job['request']['github_host']} if 'github_host' in job['request'] else {})}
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
