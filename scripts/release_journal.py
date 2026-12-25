"""Write-once publication checkpoints for the approved Android Actions worker."""
import hashlib
import json
import os
from pathlib import Path
import secrets
import sys
import tempfile

from release_evidence import immutable_sha, certificate_sha, file_digest

STAGES = ('PREPARED', 'CREATE_INTENT', 'UPLOAD_VERIFIED', 'PUBLISH_INTENT', 'PUBLISHED_VERIFIED')


def store_once(path, record):
    # A completed link is visible atomically. Another worker using the same
    # journal can never overwrite or claim an already dispatched transition.
    payload = json.dumps(record, indent=2, sort_keys=True).encode() + b'\n'
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as stream:
        tmp = Path(stream.name)
        try:
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
            os.link(tmp, path)
        finally:
            tmp.unlink(missing_ok=True)
    if os.name == 'posix':
        fd = os.open(path.parent, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def advance(root, stage, repository, source, tag, attempt):
    index = STAGES.index(stage)
    reports = root / 'build/reports'
    reports.mkdir(parents=True, exist_ok=True)
    path = root / 'release-artifacts/provenance.json'
    manifest = json.loads(path.read_text())
    if manifest.get('commit') != immutable_sha(source) or not tag or manifest.get('tag') != tag:
        raise ValueError('Release preparation does not match the selected source or tag')
    signed = certificate_sha(manifest['signingCertificateSha256'])
    if stage == 'PREPARED':
        attempt = secrets.token_hex(16)
    if not attempt:
        raise ValueError('Missing release attempt')
    binding = {'repository': repository, 'sourceSha': source, 'tag': tag,
               'provenanceSha256': file_digest(path), 'attempt': attempt}
    previous = None
    observed = None
    upload_hash = None
    for step, name in enumerate(STAGES):
        target = reports / f'release-transition-{step + 1}-{name}.json'
        if step < index:
            row = json.loads(target.read_text())
            if row['stage'] != name or row['binding'] != binding or row['previous'] != previous:
                raise ValueError('Release history has a different source, attempt or predecessor')
            previous = file_digest(target)
            if name == 'UPLOAD_VERIFIED':
                observed = row['observation']
                upload_hash = row['receiptSha256']
        elif target.exists():
            raise ValueError('Release intent already recorded. Reconcile before continuing.')
    record = {'stage': stage, 'binding': binding, 'previous': previous}
    if stage in ('UPLOAD_VERIFIED', 'PUBLISH_INTENT', 'PUBLISHED_VERIFIED'):
        final = stage == 'PUBLISHED_VERIFIED'
        receipt = reports / ('release-publication.json' if final else 'release-upload.json')
        payload = receipt.read_bytes()
        receipt_hash = hashlib.sha256(payload).hexdigest()
        if stage == 'PUBLISH_INTENT' and upload_hash != receipt_hash:
            raise ValueError('Draft verification receipt changed before publication')
        result = json.loads(payload)
        identities = result.get('assetIds')
        if (result.get('publicationAttempt') != attempt or result.get('sourceSha') != source
                or result.get('tag') != tag or result.get('assetSourceVerified') is not True
                or result.get('draft') is not (not final)
                or result.get('status') != ('PUBLISHED_VERIFIED' if final else 'UPLOAD_VERIFIED')
                or type(result.get('releaseId')) is not int or result['releaseId'] <= 0
                or result.get('assets') != manifest['assets'] or result.get('signingCertificateSha256') != signed
                or not isinstance(identities, dict)
                or set(identities) != {item['name'] for item in manifest['assets']} | {'SHA256SUMS.txt', 'provenance.json'}
                or any(type(value) is not int or value <= 0 for value in identities.values())
                or len(set(identities.values())) != len(identities)):
            raise ValueError('Publication readback does not match the prepared and attested build')
        current = {'releaseId': result['releaseId'], 'assetIds': identities,
                   'releaseNotesSha256': result.get('releaseNotesSha256')}
        if stage != 'UPLOAD_VERIFIED' and observed != current:
            raise ValueError('Release or asset identity changed between verification and publication')
        record.update(observation=current, receiptSha256=receipt_hash)
    store_once(reports / f'release-transition-{index + 1}-{stage}.json', record)
    if stage == 'PREPARED':
        return attempt
    if stage == 'PUBLISH_INTENT':
        return str(record['observation']['releaseId'])


if __name__ == '__main__':
    output = advance(Path.cwd(), sys.argv[1], os.environ['GITHUB_REPOSITORY'], os.environ['GITHUB_SHA'],
                     os.environ['TAG'], os.environ.get('PUBLICATION_ATTEMPT'))
    if output:
        print(output)
