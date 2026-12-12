"""Host-approved typed producers. These observations never grant mutation authority.

The optional policy acceptance_producers list binds requirement_id/type/name/phase
to an original journal action or a post_merge artifact. Artifact producers pin the
workflow SHA256 and report path; device producers also pin the job and physical
runner group, and release producers pin the tag. They observe existing trusted
execution/publication rather than launching hardware or publishing a release.

The verified ZIP contains gateway.typed-acceptance.v1 JSON with repository,
source_sha, run_id and run_attempt. Device records identify the actual execution,
device/platform, job_id and artifact_path/artifact_sha256. Publication assets
identify name/path/digest/size. Hashes are recomputed from the named build bytes
inside that same verified ZIP, never accepted from a manifest assertion alone.
"""
import base64
import hashlib
import io
import json
import re
import zipfile
from urllib.parse import quote

from v14.execution_binding import fingerprint

def producers(policy):
    values = policy.get('acceptance_producers', [])
    if not isinstance(values, list) or len(values) > 256:
        raise ValueError('Typed acceptance producers must be a bounded host-approved list')
    artifacts = {item['name']: item for item in (policy.get('post_merge') or {}).get('artifacts', [])}
    seen = set()
    for item in values:
        common = {'requirement_id', 'type', 'name', 'phase'}
        kind = item.get('type') if isinstance(item, dict) else None
        extra = (set() if kind == 'REMOTE_ACTION' else
                 {'artifact', 'report_path', 'workflow_sha256', 'job_name', 'runner_group'} if kind == 'DEVICE_QUALIFICATION' else
                 {'artifact', 'report_path', 'workflow_sha256', 'tag'} if kind == 'RELEASE_PUBLICATION' else None)
        if extra is None or set(item) != common | extra or any(not isinstance(value, str) or not 1 <= len(value) <= 400 or any(ord(c) < 32 for c in value) for value in item.values()):
            raise ValueError('Typed acceptance producer fields must identify an exact trusted source')
        identity = (item['requirement_id'], item['name'])
        if identity in seen:
            raise ValueError('Typed acceptance producers must be unique')
        seen.add(identity)
        if kind == 'REMOTE_ACTION':
            phase = 'POST_MERGE' if item['name'] == 'merge_pull_request' else 'PRE_MERGE'
            if item['name'] not in {'publish_commit', 'publish_pull_request', 'merge_pull_request'} or item['phase'] != phase:
                raise ValueError('Remote evidence must name a supported original journal operation and phase')
        else:
            if (item['phase'] != 'POST_MERGE' or item['artifact'] not in artifacts
                    or not re.fullmatch('[a-f0-9]{64}', item['workflow_sha256'])
                    or item['report_path'].startswith('/') or '\\' in item['report_path']
                    or any(part in {'', '.', '..'} for part in item['report_path'].split('/'))):
                raise ValueError('Qualification needs a pinned producer workflow and approved merge artifact')
    return json.loads(json.dumps(values))


def recovered_intent(service, job, operation):
    """Reopen the original request and host observation; flags alone are not proof."""
    if (not isinstance(operation, dict) or not isinstance(operation.get('operation_id'), str)
            or operation.get('job_id') != job['id']
            or operation.get('binding_id') != job['request'].get('execution_binding_id')
            or operation.get('dispatched') is not True
            or operation.get('state') not in {'DISPATCHED', 'UNKNOWN_OUTCOME'}):
        return None
    proofs = job['data'].get('mutation_reconciliations', [])
    if not isinstance(proofs, list):
        return None
    matches = [row for row in proofs if isinstance(row, dict) and row.get('operation_id') == operation['operation_id']]
    if len(matches) != 1:
        return None
    proof = matches[0]
    reference = operation.get('request_ref')
    result_ref = proof.get('remote_result_ref')
    if (proof.get('schema') != 'gateway.mutation-reconciliation.v2'
            or proof.get('job_id') != job['id'] or type(operation.get('revision')) is not int
            or proof.get('operation_revision') != operation['revision']
            or proof.get('binding_sha256') != fingerprint(operation['binding_id'])
            or not isinstance(reference, dict) or proof.get('request_ref_sha256') != fingerprint(reference)
            or not isinstance(result_ref, dict)
            or proof.get('original_state') not in {'DISPATCHED', 'UNKNOWN_OUTCOME'}
            or proof.get('original_dispatch_observed') is not True
            or proof.get('remote_state_verified') is not True or proof.get('replay_performed') is not False):
        return None
    try:
        intent = service.artifacts.json_value(job, reference)
        recovered = service.artifacts.json_value(job, result_ref)
    except (ValueError, KeyError, TypeError, OSError):
        # A missing or corrupt artifact is missing evidence, not a pass.
        return None
    if (not isinstance(intent, dict) or intent.get('method') != operation.get('method')
            or intent.get('path') != operation.get('path') or not isinstance(intent.get('body'), dict)
            or not isinstance(recovered, dict) or fingerprint(recovered) != proof.get('remote_result_sha256')):
        return None
    return proof, intent['body'], recovered


def recovered_publication(service, job, operation):
    """Classify a recovered physical mutation using the frozen request and result.

    Historical recovery can prove the recovery scenario even if a later verified
    publication advances the working head. Current acceptance separately requires
    the receipt's target revision to match the current head.
    """
    retained = recovered_intent(service, job, operation)
    if retained is None:
        return None
    proof, body, recovered = retained
    root = '/repos/' + job['request']['repository']
    branch, base = job['request']['branch'], job['request']['base']
    head = proof.get('verified_head_sha')
    source = proof.get('source_head_sha')
    if any(not isinstance(value, str) or not re.fullmatch('[a-f0-9]{40}', value) for value in (head, source)):
        return None
    method, path, phase = operation.get('method'), operation.get('path'), proof.get('phase')
    pr = proof.get('verified_pr')
    if phase == 'COMMIT':
        verified = (head != source and recovered.get('head_sha') == head
                    and ((method == 'POST' and path == root + '/git/refs'
                          and body == {'ref': 'refs/heads/' + branch, 'sha': head})
                         or (method == 'PATCH' and path == root + '/git/refs/heads/' + quote(branch, safe='')
                             and body == {'sha': head, 'force': False})))
        return {'action': 'publish_commit', 'target_sha': head, 'proof': proof} if verified else None
    if head != source or type(pr) is not int or pr <= 0 or pr != job['data'].get('pr'):
        return None
    if phase == 'OPEN_PR':
        verified = (method == 'POST' and path == root + '/pulls' and recovered.get('pr') == pr
                    and body.get('head') == branch and body.get('base') == base and body.get('draft') is True)
        return {'action': 'publish_pull_request', 'target_sha': head, 'proof': proof} if verified else None
    if phase == 'PROMOTE':
        node = (job['data'].get('readiness') or {}).get('node_id')
        query = body.get('query')
        verified = (method == 'POST' and path == '/graphql' and recovered.get('promoted') is True
                    and isinstance(node, str) and bool(node) and body.get('variables') == {'id': node}
                    and isinstance(query, str) and 'markPullRequestReadyForReview' in query)
        return {'action': 'promote_pull_request', 'target_sha': head, 'proof': proof} if verified else None
    if phase == 'MERGE':
        merged = proof.get('verified_merge_sha')
        verified = (isinstance(merged, str) and bool(re.fullmatch('[a-f0-9]{40}', merged))
                    and merged == recovered.get('merge_sha') == job['data'].get('merge_sha')
                    and method == 'PUT' and path == root + '/pulls/' + str(pr) + '/merge'
                    and body == {'sha': head, 'merge_method': job['data'].get('merge_method', 'squash')})
        return {'action': 'merge_pull_request', 'target_sha': merged, 'proof': proof} if verified else None
    return None


def journal_receipts(service, job):
    """Read original authorized physical operations; a 2xx handler alone proves nothing."""
    wanted = [item for item in job['data'].get('admission', {}).get('typed_acceptance_producers', []) if item['type'] == 'REMOTE_ACTION']
    if not wanted:
        return []
    root = '/repos/' + job['request']['repository']
    branch = job['request']['branch']
    head, merged, pr = (job['data'].get(key) for key in ('head_sha', 'merge_sha', 'pr'))
    rows, cursor = [], 0
    for _ in range(20):
        page = service.operations.page(job, cursor)
        for operation in page['operations']:
            if (operation.get('job_id') != job['id'] or operation.get('binding_id') != job['request'].get('execution_binding_id')
                    or operation.get('dispatched') is not True):
                continue
            if operation.get('state') in {'DISPATCHED', 'UNKNOWN_OUTCOME'}:
                recovered = recovered_publication(service, job, operation)
                if recovered is None or recovered['proof'].get('verified_head_sha') != head:
                    continue
                for producer in wanted:
                    name = producer['name']
                    if name == recovered['action']:
                        rows.append(dict(requirement_id=producer['requirement_id'], kind='api_receipt', name=name,
                            scope='remote_action', status='PASSED', source='GITHUB_OPERATION_JOURNAL', trusted=True,
                            target_sha=recovered['target_sha'], operation_id=operation['operation_id'], authorized=True,
                            outcome='CONFIRMED', dispatch_observed=True, remote_state_verified=True, reconciled=True))
                continue
            if operation.get('state') != 'COMPLETED' or not 200 <= operation.get('http_status', 0) < 300 or not operation.get('response_ref'):
                continue
            intent = service.artifacts.json_value(job, operation['request_ref'])
            result = service.artifacts.json_value(job, operation['response_ref'])
            if (not isinstance(result, dict) or not isinstance(intent, dict) or not isinstance(intent.get('body'), dict)
                    or intent.get('method') != operation.get('method') or intent.get('path') != operation.get('path')):
                continue
            path, method, body = operation['path'], operation['method'], intent['body']
            for producer in wanted:
                name = producer['name']
                target = merged if name == 'merge_pull_request' else head
                verified = (
                    name == 'publish_commit' and ((method == 'PATCH' and path == root + '/git/refs/heads/' + quote(branch, safe=''))
                                                 or (method == 'POST' and path == root + '/git/refs' and body.get('ref') == 'refs/heads/' + branch))
                    and body.get('sha') == head and body.get('force') is not True and result.get('object', {}).get('sha') == head
                    and result.get('ref') == 'refs/heads/' + branch
                    or name == 'publish_pull_request' and method == 'POST' and path == root + '/pulls'
                    and body.get('head') == branch and body.get('base') == job['request']['base'] and body.get('draft') is True
                    and type(pr) is int and pr > 0 and result.get('number') == pr and result.get('head', {}).get('sha') == head
                    and result.get('head', {}).get('ref') == branch and result.get('base', {}).get('ref') == job['request']['base']
                    or name == 'merge_pull_request' and method == 'PUT' and path == root + '/pulls/' + str(pr) + '/merge'
                    and type(pr) is int and pr > 0
                    and body == {'sha': head, 'merge_method': job['data'].get('merge_method', 'squash')}
                    and result.get('merged') is True and result.get('sha') == merged)
                if verified and re.fullmatch('[a-f0-9]{40}', str(target)):
                    rows.append(dict(requirement_id=producer['requirement_id'], kind='api_receipt', name=name,
                        scope='remote_action', status='PASSED', source='GITHUB_OPERATION_JOURNAL', trusted=True,
                        target_sha=target, operation_id=operation['operation_id'], authorized=True, outcome='CONFIRMED',
                        dispatch_observed=True, remote_state_verified=True))
        if not page['has_more']:
            break
        if page['next_cursor'] <= cursor:
            raise ValueError('Operation evidence cursor did not advance')
        cursor = page['next_cursor']
    return rows


def member_identity(payload, path, maximum):
    """Hash actual bounded build bytes from a verified ZIP without extracting paths."""
    if (not isinstance(path, str) or not 1 <= len(path) <= 400 or path.startswith('/') or '\\' in path
            or any(part in {'', '.', '..'} for part in path.split('/'))):
        raise ValueError('Build artifact member must be an exact safe relative path')
    with zipfile.ZipFile(io.BytesIO(payload)) as archive:
        entries = [entry for entry in archive.infolist() if entry.filename == path]
        if len(entries) != 1 or entries[0].is_dir() or entries[0].flag_bits & 1 or not 0 <= entries[0].file_size <= maximum:
            raise ValueError('Build artifact member is missing, ambiguous or oversized')
        digest, count = hashlib.sha256(), 0
        with archive.open(entries[0]) as stream:
            while block := stream.read(65536):
                count += len(block)
                if count > maximum:
                    raise ValueError('Expanded build artifact exceeds its approved allowance')
                digest.update(block)
        if count != entries[0].file_size:
            raise ValueError('Build artifact byte count changed')
        return 'sha256:' + digest.hexdigest(), count


def artifact_receipts(backend, job, policy, payloads, runs):
    """Only digest-verified artifacts from a pinned host-approved workflow can attest qualification."""
    approved = job['data'].get('admission', {}).get('typed_acceptance_producers', [])
    values = [item for item in producers(policy) if item['type'] != 'REMOTE_ACTION' and item in approved]
    if not values:
        return []
    expected = {item['name']: item for item in policy['post_merge']['artifacts']}
    sha, root = job['data']['merge_sha'], backend.root(job)
    rows, verified_members, verified_bytes = [], {}, 0

    def build_identity(producer, artifact, path):
        nonlocal verified_bytes
        if not isinstance(path, str):
            raise ValueError('Build artifact member is missing')
        key = (producer['artifact'], path)
        if key not in verified_members:
            remaining = 256 * 1024 * 1024 - verified_bytes
            value = member_identity(payloads[producer['artifact'] + '.zip'], path, min(artifact['maximum_bytes'], remaining))
            verified_bytes += value[1]
            verified_members[key] = value
        return verified_members[key]

    for producer in values:
        artifact = expected[producer['artifact']]
        run = runs[artifact['workflow']]
        if (not isinstance(run, dict) or run.get('head_sha') != sha or run.get('event') != 'push' or run.get('head_branch') != job['request']['base']
                or not isinstance(run.get('path'), str) or run['path'].split('@', 1)[0] != artifact['workflow']
                or not isinstance(run.get('head_repository'), dict)
                or not isinstance(run['head_repository'].get('full_name'), str)
                or run.get('head_repository', {}).get('full_name', '').lower() != job['request']['repository'].lower()
                or run.get('status') != 'completed' or run.get('conclusion') != 'success'
                or type(run.get('id')) is not int or run['id'] <= 0
                or type(run.get('run_attempt', 1)) is not int or run.get('run_attempt', 1) <= 0):
            raise ValueError('Typed producer run is not the successful exact merge workflow attempt')
        workflow = backend.api(root + '/contents/' + quote(artifact['workflow'], safe='/') + '?ref=' + sha, job=job)
        if not isinstance(workflow, dict):
            raise ValueError('Typed producer workflow content was not observed')
        raw = base64.b64decode(workflow.get('content', ''), validate=False)
        if workflow.get('encoding') != 'base64' or len(raw) > 1024 * 1024 or hashlib.sha256(raw).hexdigest() != producer['workflow_sha256']:
            raise ValueError('Typed producer workflow changed from the host-approved digest')
        with zipfile.ZipFile(io.BytesIO(payloads[producer['artifact'] + '.zip'])) as archive:
            entries = [entry for entry in archive.infolist() if entry.filename == producer['report_path']]
            if len(entries) != 1 or entries[0].file_size > 128 * 1024 or entries[0].flag_bits & 1:
                raise ValueError('Typed evidence artifact is missing, ambiguous or oversized')
            report = json.loads(archive.read(entries[0]))
        if (not isinstance(report, dict) or report.get('schema') != 'gateway.typed-acceptance.v1'
                or report.get('repository') != job['request']['repository'] or report.get('source_sha') != sha
                or report.get('run_id') != run['id'] or report.get('run_attempt') != run.get('run_attempt', 1)):
            raise ValueError('Typed evidence report belongs to a different revision or workflow attempt')
        common = dict(requirement_id=producer['requirement_id'], name=producer['name'], status='PASSED', target_sha=sha,
                      producer_run_id=run['id'], producer_run_attempt=run.get('run_attempt', 1), trusted=True)
        if producer['type'] == 'DEVICE_QUALIFICATION':
            jobs = backend.paged(root + '/actions/runs/' + str(run['id']) + '/attempts/' + str(run.get('run_attempt', 1)) + '/jobs', 'jobs', job)
            if not isinstance(jobs, list) or len(jobs) > 1000:
                raise ValueError('Physical runner inventory is unavailable or oversized')
            matched = [item for item in jobs if isinstance(item, dict) and item.get('name') == producer['job_name'] and item.get('runner_group_name') == producer['runner_group']
                       and item.get('status') == 'completed' and item.get('conclusion') == 'success'
                       and type(item.get('runner_id')) is int and item['runner_id'] > 0]
            device = report.get('device', {})
            if (len(matched) != 1 or not isinstance(device, dict) or device.get('job_id') != matched[0]['id']
                    or device.get('executed') is not True or device.get('physical_device') is not True
                    or device.get('status') != 'PASSED' or not all(isinstance(device.get(key), str) and 1 <= len(device[key]) <= 200
                                                                 for key in ('device_id', 'platform', 'execution_id'))
                    or not re.fullmatch('[a-f0-9]{64}', str(device.get('artifact_sha256')))):
                raise ValueError('Physical device execution was not verified by the approved producer')
            digest, _ = build_identity(producer, artifact, device.get('artifact_path'))
            if digest != 'sha256:' + device['artifact_sha256']:
                raise ValueError('Physical trace artifact differs from the verified build bytes')
            rows.append(dict(common, kind='device_trace', scope='device', source='MANAGED_DEVICE_TRACE',
                             **{key: device[key] for key in ('device_id', 'platform', 'execution_id', 'artifact_sha256', 'executed', 'physical_device')}))
        else:
            release = backend.api(root + '/releases/tags/' + quote(producer['tag'], safe=''), job=job)
            ref = backend.api(root + '/git/ref/tags/' + quote(producer['tag'], safe=''), job=job)
            if not isinstance(ref, dict) or not isinstance(ref.get('object'), dict):
                raise ValueError('Published tag identity was not observed')
            tag = ref['object']
            for _ in range(4):
                if tag.get('type') != 'tag':
                    break
                if not re.fullmatch('[a-f0-9]{40}', str(tag.get('sha'))):
                    raise ValueError('Annotated publication tag has an invalid object identity')
                ref = backend.api(root + '/git/tags/' + str(tag.get('sha')), job=job)
                if not isinstance(ref, dict) or not isinstance(ref.get('object'), dict):
                    raise ValueError('Annotated publication tag could not be resolved')
                tag = ref['object']
            if (not isinstance(release, dict) or not isinstance(release.get('assets'), list) or not isinstance(report.get('assets'), list)
                    or len(release['assets']) > 1000 or len(report['assets']) > 32):
                raise ValueError('Publication assets must be a bounded verified inventory')
            assets = [item for item in release['assets'] if isinstance(item, dict) and item.get('name') == producer['name']]
            declared = [item for item in report['assets'] if isinstance(item, dict) and item.get('name') == producer['name']]
            if (release.get('draft') is not False or release.get('prerelease') is not False or not release.get('published_at') or release.get('tag_name') != producer['tag']
                    or type(release.get('id')) is not int or release['id'] <= 0 or tag.get('type') != 'commit' or tag.get('sha') != sha
                    or len(assets) != 1 or len(declared) != 1 or assets[0].get('state') != 'uploaded'
                    or type(assets[0].get('id')) is not int or assets[0]['id'] <= 0
                    or not re.fullmatch('sha256:[a-f0-9]{64}', str(assets[0].get('digest')))
                    or type(assets[0].get('size')) is not int or type(declared[0].get('size')) is not int
                    or assets[0]['digest'] != declared[0].get('digest') or assets[0].get('size') != declared[0].get('size')):
                raise ValueError('Published release asset does not match the verified merge artifact')
            actual_digest, actual_bytes = build_identity(producer, artifact, declared[0].get('path'))
            if actual_digest != assets[0]['digest'] or actual_bytes != assets[0]['size']:
                raise ValueError('Published release digest differs from the verified build bytes')
            rows.append(dict(common, kind='artifact', scope='release', source='GITHUB_RELEASE_OBSERVATION',
                published=True, draft=False, prerelease=False, release_id=release['id'], tag=producer['tag'], asset_id=assets[0]['id'],
                asset_verified=True, digest=assets[0]['digest']))
    return rows
