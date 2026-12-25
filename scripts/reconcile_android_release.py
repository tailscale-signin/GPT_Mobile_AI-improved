"""Restore a lost draft or publication receipt from an approved Android release attempt.

Only read GitHub. Never create, edit, publish, delete or retag a release.
Use the downloaded signing and evidence artifacts from the same trusted run.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tempfile

import verify_published_release as verifier
from release_evidence import certificate_sha, immutable_sha, file_digest
from release_journal import STAGES, advance, store_once


def checkpoint(reports, index):
    return reports / f'release-transition-{index + 1}-{STAGES[index]}.json'


def pending(root, repository, source, tag, attempt, intent_sha256, release_id, signer):
    reports = root / 'build/reports'
    path = root / 'release-artifacts/provenance.json'
    raw = path.read_bytes()
    manifest = json.loads(raw)
    if (not re.fullmatch(r'[0-9a-f]{32}', attempt) or type(release_id) is not int or release_id <= 0
            or not re.fullmatch(r'[0-9a-f]{64}', intent_sha256)
            or immutable_sha(source) != manifest.get('commit') or tag != manifest.get('tag')
            or certificate_sha(signer) != certificate_sha(manifest['signingCertificateSha256'])):
        raise ValueError('Recovery requires the approved release identity and signing certificate')
    binding = dict(repository=repository, sourceSha=source, tag=tag, attempt=attempt,
                   provenanceSha256=hashlib.sha256(raw).hexdigest())
    previous, upload = None, None
    for index, stage in enumerate(STAGES):
        target = checkpoint(reports, index)
        if not target.exists():
            if any(checkpoint(reports, later).exists() for later in range(index + 1, len(STAGES))):
                raise ValueError('Release history is incomplete')
            break
        raw = target.read_bytes()
        record = json.loads(raw)
        if (record.get('stage') != stage or record.get('binding') != binding
                or record.get('previous') != previous):
            raise ValueError('Release history is not bound to this attempt')
        previous = hashlib.sha256(raw).hexdigest()
        if stage in ('UPLOAD_VERIFIED', 'PUBLISH_INTENT'):
            observation = record['observation']
            if (type(observation.get('releaseId')) is not int or observation['releaseId'] != release_id
                    or file_digest(reports / 'release-upload.json') != record['receiptSha256']
                    or stage == 'PUBLISH_INTENT' and observation != upload):
                raise ValueError('The verified upload and publication intent must agree')
            upload = observation
    else:
        raise ValueError('Publication already verified')
    if previous != intent_sha256 or STAGES[index] not in ('UPLOAD_VERIFIED', 'PUBLISHED_VERIFIED'):
        raise ValueError('Only an exact, outstanding create or publish intent can be reconciled')
    return STAGES[index], upload


def recover(root, repository, source, tag, attempt, intent_sha256, release_id, signer, expected_notes=None):
    """Record the next verified observation only. No authorization is inferred from the read."""
    args = root, repository, source, tag, attempt, intent_sha256, release_id, signer
    stage, observed = pending(*args)
    published = stage == 'PUBLISHED_VERIFIED'
    if published and observed.get('releaseNotesSha256') and not expected_notes:
        raise ValueError('Supply the originally verified release notes')
    with tempfile.TemporaryDirectory(prefix='android-release-readback-') as folder:
        output = Path(folder) / 'verified.json'
        command = ['--repository', repository, '--release-id', str(release_id),
                   '--artifacts', str(root / 'release-artifacts'), '--output', str(output),
                   '--signer-workflow', repository + '/.github/workflows/release-build.yml']
        if published:
            command.append('--published')
        if expected_notes:
            command.extend(['--expected-notes', str(expected_notes)])
        verifier.main(command, publication_attempt=attempt)
        result = json.loads(output.read_bytes())
    if (result['status'] != stage or result['releaseId'] != release_id or result['draft'] is not (not published)
            or result['sourceSha'] != source or result['tag'] != tag or result['publicationAttempt'] != attempt
            or result['assetSourceVerified'] is not True or result['signingCertificateSha256'] != certificate_sha(signer)
            or published and any(result.get(key) != value for key, value in observed.items())):
        raise ValueError('The remote release does not match the approved operation')
    # Downloads may take minutes. Do not accept a different predecessor or
    # overwrite a receipt from another observer in the meantime.
    if pending(*args) != (stage, observed):
        raise ValueError('Release history changed during reconciliation')
    receipt = root / 'build/reports' / ('release-publication.json' if published else 'release-upload.json')
    try:
        store_once(receipt, result)
    except FileExistsError:
        if json.loads(receipt.read_bytes()) != result:
            raise ValueError('An existing receipt differs from the verified readback') from None
    advance(root, stage, repository, source, tag, attempt)
    return stage


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', required=True, type=Path)
    for name in ('repository', 'source', 'tag', 'attempt', 'intent-sha256', 'signer'):
        parser.add_argument('--' + name, required=True)
    parser.add_argument('--release-id', type=int, required=True)
    parser.add_argument('--expected-notes', type=Path)
    options = parser.parse_args()
    print('Recovered checkpoint', recover(**vars(options)))
