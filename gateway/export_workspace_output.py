"""Export one retained engineering build product from the authenticated Gateway."""
import argparse
import base64
import hashlib
import os
import json
import stat
from pathlib import Path
import re
from urllib.parse import quote

from desktop.conversation_client import Client
from v14.execution_binding import canonical, fingerprint
from v14.state_lock import StateDirectoryLock

PAGE_BYTES = 65536
MAX_RESUME_JOURNAL = 1024 * 1024


def _private_file(path, mode):
    flags = os.O_RDWR | os.O_CREAT | getattr(os, 'O_NOFOLLOW', 0)
    if path.is_symlink():
        raise ValueError('A download checkpoint cannot be a symbolic link')
    descriptor = os.open(path, flags, 0o600)
    if not stat.S_ISREG(os.fstat(descriptor).st_mode):
        os.close(descriptor)
        raise ValueError('A download checkpoint must be a regular file')
    return os.fdopen(descriptor, mode)


def _resume(sink, journal, identity, output):
    """Only fsynced, independently rehashed pages may survive a restart."""
    journal.seek(0)
    raw = journal.read(MAX_RESUME_JOURNAL + 1)
    if len(raw) > MAX_RESUME_JOURNAL:
        raise ValueError('The download checkpoint exceeds its bounded journal')
    if not raw:
        sink.seek(0)
        sink.truncate()
        journal.write((canonical({'schema_version': 1, 'identity': identity}) + '\n').encode())
        journal.flush()
        os.fsync(journal.fileno())
        return 0
    lines = raw.splitlines(keepends=True)
    if json.loads(lines[0]) != {'schema_version': 1, 'identity': identity}:
        raise ValueError('The partial download belongs to another output, account or Gateway; choose another destination')
    position, committed = 0, len(lines[0])
    sink.seek(0)
    for line in lines[1:]:
        if not line.endswith(b'\n'):
            break  # A process may stop between the data fsync and the receipt fsync.
        row = json.loads(line)
        if (set(row) != {'offset', 'length', 'sha256'} or row['offset'] != position
                or type(row['length']) is not int or not 0 < row['length'] <= PAGE_BYTES
                or position + row['length'] > output['bytes']):
            raise ValueError('Invalid download checkpoint range')
        block = sink.read(row['length'])
        if len(block) != row['length'] or hashlib.sha256(block).hexdigest() != row['sha256']:
            raise ValueError('The partial download failed verification; restart this export')
        position += len(block)
        committed += len(line)
    sink.truncate(position)
    sink.seek(position)
    journal.seek(committed)
    journal.truncate()
    return position


def _transfer(client, job_id, output, sink, journal, completed):
    combined, position = hashlib.sha256(), 0
    sink.seek(0)
    for part in output['parts']:
        artifact, offset, digest = part['result_ref'], 0, hashlib.sha256()
        if (not re.fullmatch('artifact_[a-f0-9]{40}', artifact) or part['job_id'] != job_id
                or not re.fullmatch('[a-f0-9]{64}', part['sha256'])):
            raise ValueError('Invalid artifact binding')
        while offset < part['byte_length']:
            expected = min(PAGE_BYTES, part['byte_length'] - offset)
            if position < completed:
                if position + expected > completed:
                    raise ValueError('A retained page crosses its original artifact boundary')
                raw = sink.read(expected)
            else:
                page = client.request('GET', '/gateway/engineering/jobs/'+quote(job_id,safe='')+'/artifacts/'+artifact,
                                      params={'offset': offset, 'length': PAGE_BYTES, 'expected_sha256': part['sha256']})
                raw = base64.b64decode(page['content_base64'], validate=True)
                if (page['reference'] != part or len(raw) != expected or page['offset'] != offset
                        or page['next_offset'] != offset + len(raw)
                        or hashlib.sha256(raw).hexdigest() != page['page_sha256']):
                    raise ValueError('Artifact page identity changed')
                sink.write(raw)
                sink.flush()
                os.fsync(sink.fileno())
                journal.write((canonical({'offset': position, 'length': len(raw),
                                          'sha256': hashlib.sha256(raw).hexdigest()}) + '\n').encode())
                journal.flush()
                os.fsync(journal.fileno())
            offset += len(raw)
            position += len(raw)
            digest.update(raw)
            combined.update(raw)
        if offset != part['byte_length'] or digest.hexdigest() != part['sha256']:
            raise ValueError('Artifact part failed verification')
    if position != output['bytes'] or combined.hexdigest() != output['sha256']:
        raise ValueError('The exported output failed its complete checksum')


def export(client, job_id, path, destination, *, revision=None, patch=None, command=None, restart=False):
    job = client.engineering_job(job_id)
    matches = [r for r in job.get('workspace_outputs', []) if r.get('path') == path and r.get('state') == 'RETAINED']
    matches = [row for row in matches if (revision is None or row.get('revision') == revision)
               and (patch is None or row.get('patch_identity') == patch) and (command is None or row.get('command_index') == command)]
    if len(matches) > 1:
        raise ValueError('More than one check produced this file. Select its revision, patch and command index.')
    if job.get('id') != job_id or not matches:
        raise ValueError('Choose an available output path from this job')
    output = matches[-1]
    if not 0 < output['bytes'] <= 192 * 1024 * 1024 or not 1 <= len(output['parts']) <= 12:
        raise ValueError('Invalid build artifact size')
    if (any(type(part.get('byte_length')) is not int or not 0 < part['byte_length'] <= 16 * 1024 * 1024 for part in output['parts'])
            or sum(part['byte_length'] for part in output['parts']) != output['bytes']):
        raise ValueError('Invalid artifact part lengths')
    destination = Path(destination).absolute()
    directory = destination.parent / ('.' + destination.name + '.gptmobile-download')
    if directory.is_symlink():
        raise ValueError('A download checkpoint directory cannot be a symbolic link')
    directory.mkdir(mode=0o700, exist_ok=True)
    identity = fingerprint({'job_id': job_id, 'output': output, 'gateway_id': job.get('gateway_id'),
                            'principal_id': job.get('principal_id'), 'destination': str(destination)})
    owner = StateDirectoryLock(directory / 'download')
    owner.acquire()
    try:
        temporary, receipt = directory / 'payload', directory / 'pages.jsonl'
        with _private_file(temporary, 'r+b') as sink, _private_file(receipt, 'r+b') as journal:
            if restart:
                sink.truncate(0)
                journal.truncate(0)
            completed = _resume(sink, journal, identity, output)
            _transfer(client, job_id, output, sink, journal, completed)
            sink.flush()
            os.fsync(sink.fileno())
        # A previous destination is untouched until every part and the complete
        # product agree with the freshly authorized immutable output manifest.
        os.replace(temporary, destination)
        receipt.unlink(missing_ok=True)
    finally:
        owner.release()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('root','job','path','output'):
        parser.add_argument('--'+name,required=True)
    parser.add_argument('--revision')
    parser.add_argument('--patch')
    parser.add_argument('--command', type=int)
    parser.add_argument('--restart', action='store_true', help='Discard the saved partial transfer and start this export again')
    arg=parser.parse_args()
    connection=Client(Path(arg.root))
    connection.expected_identity=connection.identity()
    export(connection,arg.job,arg.path,Path(arg.output), revision=arg.revision, patch=arg.patch, command=arg.command, restart=arg.restart)
