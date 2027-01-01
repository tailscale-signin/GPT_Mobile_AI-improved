"""Collect exact-head CI evidence across GraphQL pages and applicable branch rules."""
import hashlib
import json
import re
from urllib.parse import quote

import requests

from v14.batch import is_rate_limit_response

HEALTH_QUERY = '''query($owner:String!,$repo:String!,$number:Int!,$after:String) {
 repository(owner:$owner,name:$repo) { viewerPermission pullRequest(number:$number) {
 id state isDraft headRefOid baseRefOid headRefName baseRefName headRepository { nameWithOwner } mergeable mergeStateStatus reviewDecision
 isInMergeQueue mergeQueue { id configuration { mergeMethod } }
 mergeQueueEntry { id state mergeQueue { id } pullRequest { id headRefOid } }
 baseRef { name target { oid } branchProtectionRule { id requiresStatusChecks requiredStatusChecks { context app { databaseId } } } }
 commits(last:1) { nodes { commit { oid statusCheckRollup { state contexts(first:100,after:$after) {
 totalCount pageInfo { hasNextPage endCursor } nodes { __typename
 ... on CheckRun { id detailsUrl name status conclusion checkSuite { app { databaseId } } isRequired(pullRequestNumber:$number) }
 ... on StatusContext { id context state isRequired(pullRequestNumber:$number) }
 } } } } } }
 } } }'''

MAX_CHECKS = 10000
PREVIEW_ROWS = 128
INVENTORY_SCHEMA = 'gateway.ci-context-inventory.v1'
PR_FIELDS = ('id', 'headRefOid', 'baseRefOid', 'state', 'isDraft', 'mergeable', 'mergeStateStatus', 'reviewDecision', 'baseRef', 'isInMergeQueue', 'mergeQueue', 'mergeQueueEntry')


def public_inventory_receipt(job):
    """Expose only bounded inventory evidence for the job's current PR head."""
    data = job['data']
    readiness = data.get('readiness') or {}
    if not isinstance(readiness, dict):
        return None
    inventory = readiness.get('check_inventory')
    receipt = inventory.get('completeness') if isinstance(inventory, dict) else None
    if not isinstance(receipt, dict) or receipt.get('schema') != INVENTORY_SCHEMA:
        return None
    pr = data.get('pr')
    head = data.get('head_sha')
    base = readiness.get('base_sha')
    if (type(pr) is not int or pr < 1 or type(readiness.get('pr')) is not int or readiness['pr'] != pr
            or type(receipt.get('pr')) is not int or receipt['pr'] != pr
            or receipt.get('repository') != job['request']['repository']
            or readiness.get('head_sha') != head or receipt.get('head_sha') != head
            or receipt.get('base_sha') != base
            or not all(isinstance(sha, str) and re.fullmatch(r'[0-9a-f]{40}', sha) for sha in (head, base))):
        return None
    status = receipt.get('status')
    expected, observed, pages, digest = (receipt.get(key) for key in
                                         ('expected_count', 'observed_count', 'pages', 'contexts_sha256'))
    if type(observed) is not int or type(pages) is not int:
        return None
    if status == 'COMPLETE':
        if (type(expected) is not int or not 0 <= expected == observed <= MAX_CHECKS or not 1 <= pages <= min(100, max(1, observed))
                or observed > pages * 100
                or not isinstance(digest, str) or not re.fullmatch(r'[0-9a-f]{64}', digest)):
            return None
    elif status != 'ROLLUP_UNAVAILABLE' or expected is not None or observed != 0 or pages != 0 or digest is not None:
        return None
    for field, count in (('context_count', observed), ('graphql_pages', pages or 1)):
        if field in inventory and (type(inventory[field]) is not int or inventory[field] != count):
            return None
    return {'schema': INVENTORY_SCHEMA, 'status': status, 'repository': job['request']['repository'],
            'pr': pr, 'head_sha': head, 'base_sha': base, 'expected_count': expected, 'observed_count': observed,
            'pages': pages, 'contexts_sha256': digest}


def check_key(name, app):
    if not isinstance(name, str) or not name.strip() or (app is not None and (type(app) is not int or app <= 0)):
        raise ValueError('Invalid required check or integration identity')
    return name, app


def classic_requirements(backend, job, pr, permission):
    ref = pr.get('baseRef')
    if (not isinstance(ref, dict) or ref.get('name') != pr['baseRefName']
            or (ref.get('target') or {}).get('oid') != pr['baseRefOid'] or 'branchProtectionRule' not in ref):
        return None
    classic = ref['branchProtectionRule']
    keys = set()
    if classic is None:
        if permission != 'ADMIN':
            path = backend.root(job) + '/branches/' + quote(pr['baseRefName'], safe='') + '/protection'
            try:
                protection = backend.api(path, job=job)
            except requests.HTTPError as error:
                if getattr(error, 'classic_unprotected', False):
                    protection = {}
                elif error.response is not None and error.response.status_code in {401, 403, 404} and not is_rate_limit_response(
                        error.response.status_code, error.response.headers):
                    return None
                else:
                    raise
            policy = protection.get('required_status_checks')
            if policy is not None:
                if not isinstance(policy, dict) or not isinstance(policy.get('checks', policy.get('contexts')), list):
                    raise ValueError('Invalid classic branch protection')
                for item in policy.get('checks', []):
                    app = item.get('app_id')
                    keys.add(check_key(item['context'], None if type(app) is int and app == -1 else app))
                detailed = {context for context, _ in keys}
                for name in policy.get('contexts', []):
                    if name not in detailed:
                        keys.add(check_key(name, None))
    elif type(classic.get('requiresStatusChecks')) is not bool:
        return None
    elif classic['requiresStatusChecks']:
        for item in classic['requiredStatusChecks']:
            app = item['app']
            keys.add(check_key(item['context'], app['databaseId'] if app is not None else None))
            if app is not None and app['databaseId'] is None:
                raise ValueError('Missing required integration identity')
    return keys


def requirements(backend, job, pr, permission):
    # Rulesets can be readable even when classic protection is hidden. Observe
    # both independently so an empty rules list never erases the visibility gap.
    keys = classic_requirements(backend, job, pr, permission)
    path = backend.root(job) + '/rules/branches/' + quote(pr['baseRefName'], safe='')
    try:
        rules = backend.paged(path, job=job)
    except requests.HTTPError as error:
        response = error.response
        if response is None or response.status_code not in {401, 403, 404} or is_rate_limit_response(
                response.status_code, {k.lower(): v for k, v in response.headers.items()}):
            raise
        return None
    if keys is None:
        return None
    requires_queue = False
    for rule in rules:
        if not isinstance(rule, dict) or not isinstance(rule.get('type'), str) or not rule['type']:
            raise ValueError('Invalid active branch rule')
        if rule['type'] == 'merge_queue':
            requires_queue = True
        if rule['type'] == 'required_status_checks':
            rows = rule['parameters']['required_status_checks']
            if not isinstance(rows, list):
                raise ValueError('Invalid required checks in active branch rule')
            for item in rows:
                keys.add(check_key(item['context'], item.get('integration_id')))
    return keys, requires_queue


class PublicationPolicyUnavailable(ValueError):
    """The active policy could not be established for the selected PR."""


def require_current_draft(backend, job, evidence):
    """Read the current PR and return its node only when promotion may proceed."""
    current, inventory = collect(backend, job)
    if (current['id'] != evidence.get('node_id') or current['headRefOid'] != job['data']['head_sha']
            or current['baseRefOid'] != evidence.get('base_sha') or current['state'] != 'OPEN'
            or current['isDraft'] is not True):
        raise ValueError('Draft promotion requires the same open draft and exact revisions')
    if not inventory['policy_observed'] or inventory['required_check_policy']['state'] == 'UNOBSERVED':
        raise PublicationPolicyUnavailable('Draft promotion requires verified branch policy')
    if inventory['checks_passed'] is not True:
        raise ValueError('Draft promotion requires current successful checks')
    return current['id']


def queue_receipt(pr, required):
    queue, entry, joined = pr.get('mergeQueue'), pr.get('mergeQueueEntry'), pr.get('isInMergeQueue')
    result = {'policy_required': required, 'head_sha': pr['headRefOid'], 'base_sha': pr['baseRefOid'],
              'direct_merge_permitted': False, 'status': 'UNOBSERVED'}
    if type(joined) is not bool or 'mergeQueue' not in pr or 'mergeQueueEntry' not in pr:
        return result
    if queue is None:
        if not joined and entry is None and required is not None:
            result.update(status='REQUIRED' if required else 'NOT_CONFIGURED', direct_merge_permitted=not required)
        return result
    if not isinstance(queue, dict) or not isinstance(queue.get('id'), str) or not queue['id']:
        return result
    result['queue_id'] = queue['id']
    configuration = queue.get('configuration')
    if isinstance(configuration, dict) and configuration.get('mergeMethod') in ('MERGE', 'SQUASH'):
        result['method'] = configuration['mergeMethod'].lower()
    if entry is None and not joined:
        return dict(result, status='REQUIRED')
    if not joined or not isinstance(entry, dict):
        return result
    subject = entry.get('pullRequest') or {}
    if ((entry.get('mergeQueue') or {}).get('id') == queue['id'] and subject.get('id') == pr['id']
            and subject.get('headRefOid') == pr['headRefOid'] and isinstance(entry.get('id'), str) and entry['id']
            and entry.get('state') in {'AWAITING_CHECKS', 'LOCKED', 'MERGEABLE', 'QUEUED', 'UNMERGEABLE'}):
        result.update(status='ENQUEUED', entry_id=entry['id'], entry_state=entry['state'])
    return result


class RequiredCheckPolicy:
    """Project the live branch policy independently of the job's stricter success criteria."""
    def __init__(self, required):
        self.required = required
        self.named = {name for name, _ in required or ()}
        self.observed = set()
        self.counts = {'accepted': 0, 'failed': 0, 'pending': 0, 'unknown': 0}
        self.blockers = []

    def observe(self, name, app, flag, completed, status):
        if self.required is None:
            return
        identities = {(name, None), (name, app)} & self.required
        if flag is not True:
            if flag is not False and identities:
                self.counts['unknown'] += 1
            return
        # A same-name run from another app cannot pass or fail an explicitly
        # integration-pinned requirement. An unknown origin cannot verify it.
        if name in self.named and not identities:
            if app is None:
                self.counts['unknown'] += 1
            return
        self.observed.update(identities)
        if not completed:
            state = 'pending'
        elif status in {'SUCCESS', 'SKIPPED', 'NEUTRAL'}:
            state = 'accepted'
        elif status in {'FAILURE', 'ERROR', 'CANCELLED', 'TIMED_OUT', 'STALE', 'STARTUP_FAILURE', 'ACTION_REQUIRED'}:
            state = 'failed'
        else:
            state = 'unknown'
        self.counts[state] += 1
        if state != 'accepted' and len(self.blockers) < PREVIEW_ROWS:
            self.blockers.append({'name': name, 'app_id': app, 'status': status, 'state': state})

    def receipt(self):
        missing = sorted((self.required or set()) - self.observed, key=lambda row: (row[0], row[1] or 0))
        if self.required is None or self.counts['unknown']:
            state = 'UNOBSERVED'
        elif self.counts['failed']:
            state = 'FAILED'
        elif missing or self.counts['pending']:
            state = 'PENDING'
        elif self.counts['accepted']:
            state = 'SATISFIED'
        else:
            state = 'NO_REQUIRED_CHECKS'
        return {'state': state, 'counts': self.counts, 'blockers': self.blockers,
                'missing_count': len(missing) if self.required is not None else None,
                'missing': [{'name': name, 'app_id': app} for name, app in missing[:PREVIEW_ROWS]]}


def collect(backend, job):
    owner, repo = job['request']['repository'].split('/')
    variables = dict(owner=owner, repo=repo, number=job['data']['pr'], after=None)
    first, expected, required = None, None, None
    boundary = None
    seen, cursors, matched = set(), set(), set()
    selected = {name for criterion in job['request'].get('acceptance', []) for name in criterion.get('checks', [])}
    checks, named_checks, failed, blocked = [], {}, set(), []
    pending_names, rejected_names = set(), set()
    failed_details = []
    inventory_digest = hashlib.sha256()
    pending = False
    blocked_count = pages = 0
    while True:
        response = backend.api('/graphql', 'POST', {'query': HEALTH_QUERY, 'variables': dict(variables)}, job)
        if response.get('errors'):
            raise ValueError('GitHub merge policy is unavailable')
        repository = response['data']['repository']
        pr = repository['pullRequest']
        if (pr['baseRefName'] != job['request']['base'] or pr['headRefName'] != job['request']['branch']
                or (pr.get('headRepository') or {}).get('nameWithOwner', '').lower() != job['request']['repository'].lower()):
            raise ValueError('PR destination or source repository changed')
        current = tuple(pr.get(key) for key in PR_FIELDS) + (repository.get('viewerPermission'),)
        commit = pr['commits']['nodes'][0]['commit']
        if commit['oid'] != pr['headRefOid']:
            raise ValueError('CI evidence belongs to another head')
        rollup = commit.get('statusCheckRollup')
        rollup_state = (rollup or {}).get('state')
        if rollup_state is not None and rollup_state not in ('SUCCESS', 'FAILURE', 'ERROR', 'PENDING', 'EXPECTED'):
            raise ValueError('Unrecognized CI aggregate state')
        current += (rollup_state,)
        if pages and current != first:
            raise ValueError('PR changed during inspection')
        if not pages:
            first = current
            required = requirements(backend, job, pr, repository.get('viewerPermission'))
            branch_policy = RequiredCheckPolicy(required[0] if required is not None else None)
        pages += 1
        if rollup is None:
            if pages != 1:
                raise ValueError('CI rollup disappeared during pagination')
            break
        contexts = rollup['contexts']
        total, rows, page = contexts['totalCount'], contexts['nodes'], contexts['pageInfo']
        if (type(total) is not int or not 0 <= total <= MAX_CHECKS or expected not in (None, total)
                or not isinstance(rows, list) or len(rows) > 100 or type(page['hasNextPage']) is not bool):
            raise ValueError('Invalid or changing check inventory')
        if pages == 1:
            boundary = response
        expected = total
        for check in rows:
            key = check.get('id')
            if not isinstance(key, str) or not key or key in seen:
                raise ValueError('Missing or duplicate CI check identity')
            seen.add(key)
            kind = check.get('__typename')
            if kind not in {'CheckRun', 'StatusContext'}:
                raise ValueError('Unrecognized CI evidence type')
            name = check['name'] if kind == 'CheckRun' else check['context']
            app = ((check.get('checkSuite') or {}).get('app') or {}).get('databaseId')
            check_key(name, app)
            flag = check.get('isRequired')
            status = check.get('conclusion') if kind == 'CheckRun' else check.get('state')
            completed = (check.get('status') == 'COMPLETED' if kind == 'CheckRun'
                         else status in ('SUCCESS', 'FAILURE', 'ERROR'))
            # Hash every evaluated context in cursor order, including contexts
            # outside the retained preview. Never retain raw provider rows.
            record = (key, kind, name, app, flag, check.get('status'), status)
            inventory_digest.update(json.dumps(record, separators=(',', ':')).encode('utf-8') + b'\n')
            # A running check can still carry a previous attempt's conclusion.
            # Project its current lifecycle state, never that stale conclusion.
            display_status = (status if completed or kind == 'StatusContext' else check.get('status')) or check.get('status')
            branch_policy.observe(name, app, flag, completed, display_status)
            row = {'name': name, 'status': display_status, 'required': flag}
            if len(checks) < PREVIEW_ROWS:
                checks.append(row)
            elif name in selected and completed and status == 'SUCCESS':
                named_checks[name] = row
            if flag is True and completed and status == 'SUCCESS':
                matched.update(((name, None), (name, app)))
            if name in selected:
                if not completed:
                    pending_names.add(name)
                elif status in {'FAILURE', 'ERROR', 'CANCELLED', 'TIMED_OUT', 'STALE', 'STARTUP_FAILURE', 'ACTION_REQUIRED'}:
                    rejected_names.add(name)
                elif status != 'SUCCESS':
                    pending_names.add(name)
            if not completed:
                pending = True
            elif status in {'FAILURE', 'ERROR', 'CANCELLED', 'TIMED_OUT', 'STALE'}:
                failed.add(name)
                if check.get('detailsUrl') and len(failed_details) < PREVIEW_ROWS:
                    failed_details.append({'name': name, 'detailsUrl': check['detailsUrl']})
            elif status in {'STARTUP_FAILURE', 'ACTION_REQUIRED'} or (
                    flag is not False and status != 'SUCCESS'):
                blocked_count += 1
                if len(blocked) < PREVIEW_ROWS:
                    blocked.append(row)
            elif type(flag) is not bool or status not in {'SUCCESS', 'SKIPPED', 'NEUTRAL'}:
                pending = True
        if not page['hasNextPage']:
            if len(seen) != total:
                raise ValueError('Incomplete check inventory')
            break
        cursor = page.get('endCursor')
        if not rows or len(seen) >= total or not isinstance(cursor, str) or not cursor or cursor in cursors or pages >= 100:
            raise ValueError('Invalid or repeated check cursor')
        cursors.add(cursor)
        variables['after'] = cursor
    candidate_green = bool(seen) and required is not None and required[0] <= matched and not (
        blocked_count or failed or pending
    )
    # The enumerated contexts and the provider's explicit aggregate must not
    # contradict one another at the same revision. Keep the contradiction
    # non-authoritative even if all visible context rows appear successful.
    aggregate_conflict = candidate_green and rollup_state not in (None, 'SUCCESS')
    revalidated = pages > 1 or candidate_green
    if revalidated:
        variables['after'] = None
        refreshed = backend.api('/graphql', 'POST', {'query': HEALTH_QUERY, 'variables': variables}, job)
        if refreshed != boundary:
            raise ValueError('CI page boundary changed during inspection')
        if required is not None:
            current_required = requirements(backend, job, pr, repository.get('viewerPermission'))
            if current_required is None:
                required = None
                branch_policy = RequiredCheckPolicy(None)
            elif current_required != required:
                raise ValueError('Required check policy changed during inspection')
    required, queue_rule = required if required is not None else (None, None)
    policy = branch_policy.receipt()
    queue = queue_receipt(pr, queue_rule)
    missing = sorted((required or set()) - matched, key=lambda item: (item[0], item[1] or 0))
    # An accepted name may appear under multiple integrations or attempts.
    # Never promote a supplemental success over contradictory evidence.
    checks.extend(row for name, row in named_checks.items() if name not in rejected_names and name not in pending_names)
    completeness = {
        'schema': INVENTORY_SCHEMA,
        'status': 'COMPLETE' if expected is not None else 'ROLLUP_UNAVAILABLE',
        'repository': job['request']['repository'], 'pr': job['data']['pr'],
        'head_sha': pr['headRefOid'], 'base_sha': pr['baseRefOid'],
        'expected_count': expected, 'observed_count': len(seen), 'pages': pages if expected is not None else 0,
        'contexts_sha256': inventory_digest.hexdigest() if expected is not None else None,
    }
    return pr, {
        'checks': checks, 'required_check_policy': policy, 'merge_queue': queue, 'context_count': len(seen), 'graphql_pages': pages, 'first_page_revalidated': revalidated,
        'completeness': completeness,
        'projected_count': len(checks), 'policy_observed': required is not None,
        'rollup_state': rollup_state, 'aggregate_conflict': aggregate_conflict,
        'required_count': len(required) if required is not None else None,
        'unsatisfied_count': len(missing),
        'unsatisfied_requirements': [{'name': name, 'app_id': app} for name, app in missing[:PREVIEW_ROWS]],
        'checks_passed': bool(seen) and policy['state'] in {'SATISFIED', 'NO_REQUIRED_CHECKS'}
                         and not (missing or blocked_count or failed or pending or aggregate_conflict),
        'rejected_names': sorted(rejected_names), 'pending_names': sorted(pending_names - rejected_names),
        'blocked_count': blocked_count, 'blocked': blocked, 'failed_names': sorted(failed), 'failed_details': failed_details}
