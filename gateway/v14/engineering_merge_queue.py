"""Approval-bound GitHub queue submission and read-only progress observation."""
import re

from v14.engineering_check_inventory import queue_receipt


ENQUEUE = """mutation GatewayEnqueue($id:ID!,$head:GitObjectID!) {
 enqueuePullRequest(input:{pullRequestId:$id,expectedHeadOid:$head}) {
  mergeQueueEntry { id state mergeQueue { id } pullRequest { id headRefOid } }
 }
}"""


def route(evidence):
    queue = (evidence.get('check_inventory') or {}).get('merge_queue') or {}
    return (queue.get('status') == 'REQUIRED' and queue.get('policy_required') is True
            and queue.get('direct_merge_permitted') is False and bool(queue.get('queue_id'))
            and queue.get('method') in ('squash', 'merge')
            and queue.get('head_sha') == evidence.get('head_sha')
            and queue.get('base_sha') == evidence.get('base_sha'))


def submit(backend, job, evidence):
    from v14.engineering import EngineeringSupervisor, approval_evidence
    data, approval = job['data'], job.get('approval') or {}
    queue = evidence['check_inventory']['merge_queue']
    if (not route(evidence) or not EngineeringSupervisor.readiness(evidence)
            or job['state'] != 'MERGE' or data.get('queue_submission')
            or approval.get('evidence_digest') != approval_evidence(evidence)
            or approval.get('principal') != job['principal'] or approval.get('repository') != job['request']['repository']
            or approval.get('pr') != data['pr'] or evidence['pr'] != data['pr']
            or approval.get('head_sha') != data['head_sha'] or evidence['head_sha'] != data['head_sha']
            or approval.get('base_sha') != evidence['base_sha']
            or data.get('merge_method', queue['method']) != queue['method']):
        raise ValueError('Queue submission needs current approval of the exact PR, policy and merge method')
    backend.identity(job)
    path = backend.root(job) + '/pulls/' + str(data['pr'])
    pr = backend.api(path, job=job)
    if (not backend.merge_pr_identity(job, pr) or pr.get('node_id') != evidence['node_id']
            or pr['base'].get('sha') != evidence['base_sha'] or pr.get('draft') is not False
            or pr.get('state') != 'open' or pr.get('merged') is not False):
        raise ValueError('Pull request changed before queue submission')
    body = {'query': ENQUEUE, 'variables': {'id': evidence['node_id'], 'head': data['head_sha']}}
    result = backend.api('/graphql', 'POST', body, job, operation_context=queue)
    entry = ((result.get('data') or {}).get('enqueuePullRequest') or {}).get('mergeQueueEntry')
    observed = queue_receipt({'id': evidence['node_id'], 'headRefOid': data['head_sha'],
                              'baseRefOid': evidence['base_sha'], 'isInMergeQueue': True,
                              'mergeQueue': {'id': queue['queue_id']}, 'mergeQueueEntry': entry}, True)
    if result.get('errors') or observed['status'] != 'ENQUEUED':
        raise ValueError('Queue entry is unconfirmed. Inspect the original PR before any further action.')
    return {'queue_submission': dict(observed, node_id=evidence['node_id'], pr=data['pr'], method=queue['method'])}


def observe(backend, job):
    """Never replace an entry, resubmit a dropped request, or infer a merge from admission."""
    data = job['data']
    submission = data['queue_submission']
    backend.identity(job)
    path = backend.root(job) + '/pulls/' + str(data['pr'])
    pr = backend.api(path, job=job)
    if (not backend.merge_pr_identity(job, pr) or pr.get('node_id') != submission['node_id']
            or submission['pr'] != data['pr'] or submission['head_sha'] != data['head_sha']):
        raise ValueError('Queued pull request changed. Review the original entry.')
    if pr.get('state') == 'open' and pr.get('merged') is False:
        current = backend.inspect(job)
        queue = current['check_inventory']['merge_queue']
        if (current.get('node_id') == submission['node_id'] and queue.get('status') == 'ENQUEUED'
                and all(queue.get(key) == submission[key] for key in ('queue_id', 'entry_id', 'head_sha', 'method'))
                and current.get('state') == 'OPEN' and current.get('draft') is False):
            return {'queue_state': queue['entry_state']}
        raise ValueError('Queue entry disappeared or changed. Automatic resubmission is disabled.')
    sha = pr.get('merge_commit_sha')
    if pr.get('state') != 'closed' or pr.get('merged') is not True or not re.fullmatch('[a-f0-9]{40}', str(sha)):
        raise ValueError('The queued pull request has no confirmed merge')
    destination = backend.ref(job, job['request']['base'])
    if destination != sha:
        if not re.fullmatch('[a-f0-9]{40}', str(destination)):
            raise ValueError('Queue destination is unavailable')
        comparison = backend.api(backend.root(job) + '/compare/' + sha + '...' + destination, job=job)
        if comparison.get('status') != 'ahead' or (comparison.get('merge_base_commit') or {}).get('sha') != sha:
            raise ValueError('Queue result is not on the approved destination')
    latest = backend.api(path, job=job)
    if (not backend.merge_pr_identity(job, latest) or latest.get('node_id') != submission['node_id']
            or latest.get('state') != 'closed' or latest.get('merged') is not True
            or latest.get('merge_commit_sha') != sha or backend.ref(job, job['request']['base']) != destination):
        raise ValueError('Queue result changed during confirmation')
    return {'merge_sha': sha, 'queue_state': 'MERGED',
            'merge_method_receipt': {'method': submission['method'], 'merge_sha': sha, 'confirmed': True,
                                     'proof_scope': 'QUEUED_PR_AND_DESTINATION', 'actor_attribution_verified': False}}
