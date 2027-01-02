"""Revision/attempt-bound artifact downloads and host-approved release checks."""
from contextlib import nullcontext
from datetime import datetime
from v14.github_origins import job_token, PUBLIC_GITHUB, accepts_storage_url

import hashlib
import io
import json
import re
import zipfile
from urllib.parse import quote, urlsplit

import requests


def contract(value, command_count):
    if value is None:
        return {'artifacts': [], 'installation_checks': [], 'smoke_checks': []}
    if not isinstance(value, dict) or set(value) != {'artifacts', 'installation_checks', 'smoke_checks'}:
        raise ValueError('Release checks need artifacts, installation_checks and smoke_checks')
    if not isinstance(value['artifacts'], list) or len(value['artifacts']) > 8:
        raise ValueError('Declare at most eight release artifacts')
    seen = set()
    for item in value['artifacts']:
        if (not isinstance(item, dict) or set(item) != {'workflow', 'name', 'maximum_bytes'}
                or not isinstance(item['workflow'], str) or not re.fullmatch(r'\.github/workflows/[A-Za-z0-9_.-]+\.ya?ml', item['workflow'])
                or not isinstance(item['name'], str) or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,99}', item['name'])
                or item['name'] in seen or type(item['maximum_bytes']) is not int or not 1 <= item['maximum_bytes'] <= 128 * 1024 * 1024):
            raise ValueError('Each release artifact needs a unique safe name, workflow path and bounded byte allowance')
        seen.add(item['name'])
    if sum(item['maximum_bytes'] for item in value['artifacts']) > 256 * 1024 * 1024:
        raise ValueError('Release artifacts exceed the combined 256 MiB allowance')
    for key in ('installation_checks', 'smoke_checks'):
        if (not isinstance(value[key], list) or len(value[key]) > 10
                or any(type(index) is not int or not 0 <= index < command_count for index in value[key])
                or len(set(value[key])) != len(value[key])):
            raise ValueError('Select distinct approved command indexes for release checks')
    return json.loads(json.dumps(value))


def download(backend, job, artifact_id, maximum):
    return download_github_artifact(job_token(backend, job), backend.github_governor, backend.root(job),
                                    artifact_id, maximum, backend.cancellation(job),
                                    observation=lambda role, path: backend.auxiliary_request(job, role, path),
                                    origins=getattr(backend, 'origins', PUBLIC_GITHUB),
                                    approved_storage=getattr(backend, 'storage_hosts', ()))


def download_github_artifact(token, governor, root, artifact_id, maximum, cancel, *, observation=None, origins=PUBLIC_GITHUB, approved_storage=()):
    from v14.github_credential_use import managed_github_credential_dispatch, require_managed_github_credential_use
    require_managed_github_credential_use()
    if type(artifact_id) is not int or artifact_id <= 0:
        raise ValueError('Artifact identity is invalid')
    if cancel.is_set():
        raise InterruptedError('Artifact verification cancelled')
    headers = {'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}
    path = root + '/actions/artifacts/' + str(artifact_id) + '/zip'
    url = origins.api_url(path)
    pacing = origins.pacing_identity(token)
    def observe(role):
        return observation(role, path) if observation is not None else nullcontext({'status': None})
    with governor.lease(pacing, cancelled=cancel.is_set):
        with observe('ARTIFACT_REDIRECT') as receipt, managed_github_credential_dispatch(), \
                requests.get(url, headers=headers, timeout=(10, 30), allow_redirects=False, stream=True) as response:
            receipt['status'] = response.status_code
            governor.observe(pacing, response.status_code, response.headers)
            response.raise_for_status()
            if response.status_code != 302:
                raise ValueError('GitHub did not provide an artifact download')
            location = response.headers.get('Location', '')
    if not accepts_storage_url(location, origins, approved_storage):
        raise ValueError('Untrusted artifact storage destination')
    # Never forward GitHub credentials to signed object storage.
    raw = bytearray()
    if cancel.is_set():
        raise InterruptedError('Artifact verification cancelled')
    with observe('ARTIFACT_DOWNLOAD') as receipt, managed_github_credential_dispatch(), \
            requests.get(location, timeout=(10, 30), allow_redirects=False, stream=True) as response:
        receipt['status'] = response.status_code
        response.raise_for_status()
        if response.status_code != 200:
            raise ValueError('Artifact storage returned an unexpected response')
        for block in response.iter_content(65536):
            if cancel.is_set():
                raise InterruptedError('Artifact verification cancelled')
            if len(raw) + len(block) > maximum:
                raise ValueError('Artifact exceeded its approved byte allowance')
            raw.extend(block)
    return bytes(raw)


def verify(backend, job, runs):
    from v14.engineering_source import prepare_source
    from v14.engineering_validation import load_policy, validate
    requested = job['data'].get('admission', {}).get('post_merge_contract')
    result = {'status': 'PASSED', 'artifact_verification': 'NOT_REQUESTED',
              'installation_verification': 'NOT_REQUESTED', 'smoke_verification': 'NOT_REQUESTED',
              'device_tested': False, 'artifacts': [], 'checks': []}
    if not requested or not any(requested.values()):
        return result
    policy, _, _, commands, _ = load_policy(job['request']['repository'])
    policy_sha = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    if policy_sha != job['data']['admission'].get('policy_sha256') or requested != contract(policy.get('post_merge'), len(commands)):
        return dict(result, status='BLOCKED', reason='MERGE_RELEASE_POLICY_CHANGED')
    payloads = {}
    for expected in requested['artifacts']:
        run = runs.get(expected['workflow'])
        if not run:
            return dict(result, status='BLOCKED', reason='MERGE_ARTIFACT_WORKFLOW_UNAVAILABLE')
        artifacts = backend.paged(backend.root(job) + '/actions/runs/' + str(run['id']) + '/artifacts', 'artifacts', job)
        selected = []
        for item in artifacts:
            if item.get('name') != expected['name'] or item.get('expired') is not False:
                continue
            try:
                created = datetime.fromisoformat(item['created_at'].replace('Z', '+00:00'))
                started = datetime.fromisoformat(run['run_started_at'].replace('Z', '+00:00'))
            except (KeyError, TypeError, ValueError):
                continue
            if created.tzinfo is not None and started.tzinfo is not None and created >= started:
                selected.append(item)
        if len(selected) != 1:
            return dict(result, status='BLOCKED', reason='MERGE_ARTIFACT_MISSING_OR_AMBIGUOUS')
        item = selected[0]
        digest = item.get('digest')
        if not isinstance(digest, str) or not re.fullmatch('sha256:[a-f0-9]{64}', digest):
            return dict(result, status='BLOCKED', reason='MERGE_ARTIFACT_DIGEST_UNAVAILABLE')
        raw = download(backend, job, item['id'], expected['maximum_bytes'])
        if len(raw) != item.get('size_in_bytes') or hashlib.sha256(raw).hexdigest() != digest[7:]:
            return dict(result, status='FAILED', reason='MERGE_ARTIFACT_INTEGRITY_FAILED')
        payloads[expected['name'] + '.zip'] = raw
        result['artifacts'].append({'id': item['id'], 'name': item['name'], 'run_id': run['id'],
            'run_attempt': run.get('run_attempt', 1), 'source_sha': job['data']['merge_sha'], 'digest': digest, 'bytes': len(raw)})
    if requested['artifacts']:
        result['artifact_verification'] = 'PASSED'
    source = dict(job, data=dict(job['data'], head_sha=job['data']['merge_sha']))
    if requested['installation_checks'] or requested['smoke_checks']:
        parent = backend.api(backend.root(job) + '/git/commits/' + source['data']['head_sha'], job=job)
        prepare_source(source, job_token(backend, job), parent['tree']['sha'], backend.cancellation(job))
    for kind in ('installation', 'smoke'):
        for index in requested[kind + '_checks']:
            check = validate(source, [], cancel=backend.cancellation(job), command_index=index, artifacts=payloads)
            result['checks'].append({'kind': kind, 'command_index': index, 'validation': check})
            if check['status'] != 'PASSED':
                return dict(result, status=check['status'], reason='MERGE_' + kind.upper() + '_CHECK_FAILED')
        if requested[kind + '_checks']:
            result[kind + '_verification'] = 'PASSED'
    from v14.engineering_acceptance import artifact_receipts
    try:
        result['requirement_evidence'] = artifact_receipts(backend, job, policy, payloads, runs)
    except (KeyError, TypeError, ValueError, OSError, zipfile.BadZipFile):
        return dict(result, status='BLOCKED', reason='TYPED_ACCEPTANCE_PRODUCER_EVIDENCE_INVALID')
    result['device_tested'] = any(row['source'] == 'MANAGED_DEVICE_TRACE' for row in result['requirement_evidence'])
    return result


# This is a readback of a retained workflow receipt and current remote objects,
# not a second independent cryptographic attestation or a publication action.
RELEASE_WORKFLOW = '.github/workflows/release-build.yml'
PUBLICATION_LIMIT = 4 * 1024 * 1024


def publication_matches(receipt, release, run, source, repository, tag_sha):
    if (receipt.get('schemaVersion') != 1 or receipt.get('status') != 'PUBLISHED_VERIFIED'
            or receipt.get('tagState') != 'VERIFIED' or receipt.get('assetSourceVerified') is not True
            or receipt.get('sourceSha') != source or tag_sha != source
            or type(receipt.get('releaseId')) is not int or receipt['releaseId'] <= 0
            or release.get('id') != receipt['releaseId'] or release.get('tag_name') != receipt.get('tag')
            or release.get('draft') is not False or not release.get('published_at')
            or run.get('head_sha') != source or run.get('status') != 'completed'
            or run.get('conclusion') != 'success' or str(receipt.get('workflowRun')) != str(run['id'])
            or str(receipt.get('workflowAttempt')) != str(run.get('run_attempt', 1))):
        return False
    assets, proofs, remote = receipt.get('assets'), receipt.get('assetAttestations'), release.get('assets')
    if not all(isinstance(rows, list) and 0 < len(rows) <= 100 and all(isinstance(row, dict) for row in rows)
               for rows in (assets, proofs, remote)):
        return False
    def index(rows):
        if any(not isinstance(row.get('name'), str) or not row['name'] for row in rows):
            return {}
        values = {row['name']: row for row in rows}
        return values if len(values) == len(rows) else {}
    expected, attested, uploaded = index(assets), index(proofs), index(remote)
    if not expected or not uploaded or set(expected) != set(attested):
        return False
    binaries = {name for name in uploaded if name.endswith(('.apk', '.aab'))}
    if (set(expected) != binaries or not any(name.endswith('.apk') for name in binaries)
            or not any(name.endswith('.aab') for name in binaries)):
        return False
    for name, asset in expected.items():
        proof, current = attested[name], uploaded[name]
        digest, size = asset.get('sha256'), asset.get('bytes')
        if (not isinstance(digest, str) or not re.fullmatch('[a-f0-9]{64}', digest)
                or type(size) is not int or size <= 0 or current.get('size') != size
                or current.get('digest') != 'sha256:' + digest or current.get('state') != 'uploaded'
                or proof.get('sha256') != digest or proof.get('bytes') != size
                or proof.get('sourceSha') != source or proof.get('signerWorkflow') != repository + '/' + RELEASE_WORKFLOW
                or proof.get('verification') != 'SIGNATURE_CERTIFICATE_SOURCE_AND_SIGNER_VERIFIED'):
            return False
    return True


def publication_readback(backend, job, runs):
    source = job['data']['merge_sha']
    run = runs.get(RELEASE_WORKFLOW)
    unknown = {'state': 'NOT_VERIFIED', 'source_sha': source, 'completion_authority': False}
    if not run:
        return dict(unknown, reason='RELEASE_WORKFLOW_NOT_OBSERVED')
    try:
        root = backend.root(job)
        rows = backend.paged(root + '/actions/runs/' + str(run['id']) + '/artifacts', 'artifacts', job)
        started = datetime.fromisoformat(run['run_started_at'].replace('Z', '+00:00'))
        matches = [row for row in rows if row.get('name') == 'release-evidence-' + source
                   and row.get('expired') is False and datetime.fromisoformat(row['created_at'].replace('Z', '+00:00')) >= started]
        if len(matches) != 1:
            return dict(unknown, reason='PUBLICATION_RECEIPT_MISSING_OR_AMBIGUOUS')
        item = matches[0]
        digest = item.get('digest')
        if not isinstance(digest, str) or not re.fullmatch('sha256:[a-f0-9]{64}', digest):
            return dict(unknown, reason='PUBLICATION_RECEIPT_DIGEST_UNAVAILABLE')
        if type(item.get('size_in_bytes')) is not int or not 0 < item['size_in_bytes'] <= PUBLICATION_LIMIT:
            return dict(unknown, reason='PUBLICATION_RECEIPT_SIZE_INVALID')
        raw = download(backend, job, item['id'], PUBLICATION_LIMIT)
        if len(raw) != item['size_in_bytes'] or hashlib.sha256(raw).hexdigest() != digest[7:]:
            return dict(unknown, reason='PUBLICATION_RECEIPT_INTEGRITY_FAILED')
        with zipfile.ZipFile(io.BytesIO(raw)) as archive:
            entries = archive.infolist()
            if len(entries) > 64 or sum(entry.file_size for entry in entries) > PUBLICATION_LIMIT:
                return dict(unknown, reason='PUBLICATION_RECEIPT_ARCHIVE_LIMIT')
            selected = [entry for entry in entries if entry.filename == 'release-publication.json' and not entry.is_dir()]
            if len(selected) != 1 or selected[0].file_size > 256 * 1024:
                return dict(unknown, reason='PUBLICATION_RECEIPT_MISSING_OR_AMBIGUOUS')
            receipt = json.loads(archive.read(selected[0]))
        if not isinstance(receipt, dict) or type(receipt.get('releaseId')) is not int or receipt['releaseId'] <= 0:
            return dict(unknown, reason='PUBLICATION_RECEIPT_INVALID')
        tag = receipt.get('tag')
        if not isinstance(tag, str) or not re.fullmatch('[A-Za-z0-9][A-Za-z0-9_.-]{0,127}', tag):
            return dict(unknown, reason='PUBLICATION_TAG_INVALID')
        release = backend.api(root + '/releases/' + str(receipt['releaseId']), job=job)
        tag_ref = backend.api(root + '/git/ref/tags/' + quote(tag, safe=''), job=job)
        commit = backend.api(root + '/commits/' + quote('refs/tags/' + tag, safe=''), job=job)
        if (tag_ref.get('ref') != 'refs/tags/' + tag or tag_ref.get('object', {}).get('type') not in {'tag', 'commit'}
                or not publication_matches(receipt, release, run, source, job['request']['repository'], commit.get('sha'))):
            return dict(unknown, reason='PUBLICATION_READBACK_MISMATCH')
        # Re-read the release and tag after resolving the commit to detect changes
        # during the observation. Preserve only structural evidence, not raw bodies.
        if (backend.api(root + '/releases/' + str(receipt['releaseId']), job=job) != release
                or backend.api(root + '/git/ref/tags/' + quote(tag, safe=''), job=job) != tag_ref):
            return dict(unknown, reason='PUBLICATION_CHANGED_DURING_READBACK')
        return dict(unknown, state='READBACK_MATCHED', release_id=receipt['releaseId'], tag=tag,
                    workflow_run=run['id'], workflow_attempt=run.get('run_attempt', 1),
                    receipt_artifact_id=item['id'], receipt_digest=digest, asset_count=len(receipt['assets']),
                    repository=job['request']['repository'])
    except InterruptedError:
        raise
    except (KeyError, TypeError, ValueError, AttributeError, OSError, RuntimeError, requests.RequestException, zipfile.BadZipFile):
        return dict(unknown, reason='PUBLICATION_READBACK_UNAVAILABLE')
