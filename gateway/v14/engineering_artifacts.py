"""Private content-addressed result storage with bounded authenticated pages.

Payloads and pins commit in the durable journal transaction before a reference is
returned. Debug rotation never owns this data. There is no automatic eviction of
active, uncertain-operation or final-report evidence.
"""
import base64
import hashlib
import json
import re
import uuid
from itertools import chain
from cryptography.exceptions import InvalidTag

from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import ExecutionBindingError, canonical, fingerprint

CHUNK = 64 * 1024
MAX_ARTIFACT = 32 * 1024 * 1024
MAX_JOB_ARTIFACT_BYTES = 256 * 1024 * 1024


def fixed_chunks(chunks):
    """Normalize producer writes; a stream read is not necessarily a page."""
    pending = bytearray()
    for block in chunks:
        if not isinstance(block, bytes) or len(block) > CHUNK:
            raise ValueError('Artifact writer requires bounded byte chunks')
        pending.extend(block)
        while len(pending) >= CHUNK:
            yield bytes(pending[:CHUNK])
            del pending[:CHUNK]
    if pending:
        yield bytes(pending)


class EngineeringArtifacts:
    def __init__(self, store):
        self.store = store

    @staticmethod
    def schema(db):
        db.execute('CREATE TABLE IF NOT EXISTS engineering_artifacts (id TEXT PRIMARY KEY,job_id TEXT NOT NULL,principal TEXT NOT NULL,digest TEXT NOT NULL,size INTEGER NOT NULL,manifest TEXT NOT NULL,UNIQUE(job_id,digest))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_artifact_chunks (artifact_id TEXT NOT NULL,sequence INTEGER NOT NULL,aad TEXT NOT NULL,digest TEXT NOT NULL,size INTEGER NOT NULL,payload TEXT NOT NULL,PRIMARY KEY(artifact_id,sequence))')
        db.execute('CREATE TABLE IF NOT EXISTS engineering_artifact_pins (artifact_id TEXT NOT NULL,job_id TEXT NOT NULL,purpose TEXT NOT NULL,PRIMARY KEY(artifact_id,job_id,purpose))')

        db.execute('CREATE INDEX IF NOT EXISTS engineering_pins_by_purpose ON engineering_artifact_pins(job_id,purpose)')

    def put_json(self, job, value, purpose, *, transaction=None):
        def chunks():
            pending = bytearray()
            for text in json.JSONEncoder(sort_keys=True, separators=(',', ':'), ensure_ascii=False, allow_nan=False).iterencode(value):
                raw = text.encode('utf-8')
                for start in range(0, len(raw), CHUNK):
                    pending.extend(raw[start:start + CHUNK])
                    while len(pending) >= CHUNK:
                        yield bytes(pending[:CHUNK])
                        del pending[:CHUNK]
            if pending:
                yield bytes(pending)
        return self.put(job, chunks(), purpose=purpose, media_type='application/json', transaction=transaction)

    def put(self, job, chunks, *, purpose, media_type='application/octet-stream', transaction=None):
        if not isinstance(purpose, str) or not 1 <= len(purpose) <= 100:
            raise ValueError('Invalid artifact purpose')
        temporary = 'upload_' + uuid.uuid4().hex
        def save(db):
            self.schema(db)
            principal = db.execute('SELECT principal FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()
            if principal is None or principal[0] != job['principal']:
                raise PermissionError('Artifact owner mismatch')
            used = db.execute('SELECT COALESCE(SUM(size),0) FROM engineering_artifacts WHERE job_id=?', (job['id'],)).fetchone()[0]
            total = sequence = 0
            digest = hashlib.sha256()
            for block in fixed_chunks(chunks):
                total += len(block)
                if total > MAX_ARTIFACT:
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_CAPACITY', 'Retained evidence reached its private storage quota. Existing pinned artifacts were preserved.', 507)
                digest.update(block)
                aad = job['id'] + ':' + temporary + ':' + str(sequence)
                encrypted = EngineeringCipher.encrypt(db, aad, base64.b64encode(block).decode('ascii'))
                db.execute('INSERT INTO engineering_artifact_chunks VALUES(?,?,?,?,?,?)',
                           (temporary, sequence, aad, hashlib.sha256(block).hexdigest(), len(block), encrypted))
                sequence += 1
            checksum = digest.hexdigest()
            existing = db.execute('SELECT id,manifest FROM engineering_artifacts WHERE job_id=? AND digest=?', (job['id'], checksum)).fetchone()
            if existing:
                db.execute('DELETE FROM engineering_artifact_chunks WHERE artifact_id=?', (temporary,))
                reference = json.loads(existing[1])
            else:
                # Re-pinning identical evidence uses no additional retained bytes.
                # Check the job quota only after resolving its content identity;
                # the per-artifact bound still limits temporary transaction work.
                if used + total > MAX_JOB_ARTIFACT_BYTES:
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_CAPACITY', 'Retained evidence reached its private storage quota. Existing pinned artifacts were preserved.', 507)
                identity = 'artifact_' + fingerprint([job['principal'], job['id'], checksum])[:40]
                reference = {'schema_version': 1, 'result_ref': identity, 'sha256': checksum, 'byte_length': total,
                    'media_type': media_type, 'owner_scope': fingerprint([job['principal'], job['id']]),
                    'job_id': job['id'], 'repository': job['request']['repository'],
                    'source_sha': job['data'].get('head_sha'), 'coverage': 'COMPLETE', 'availability': 'AVAILABLE',
                    'chunk_size': CHUNK}
                db.execute('INSERT INTO engineering_artifacts VALUES(?,?,?,?,?,?)', (identity, job['id'], job['principal'], checksum, total, canonical(reference)))
                db.execute('UPDATE engineering_artifact_chunks SET artifact_id=? WHERE artifact_id=?', (identity, temporary))
            db.execute('INSERT OR IGNORE INTO engineering_artifact_pins VALUES(?,?,?)', (reference['result_ref'], job['id'], purpose))
            return reference
        return save(transaction) if transaction is not None else self.store.tx(save)

    def page(self, job, artifact_id, offset=0, length=CHUNK, *, expected_sha256=None):
        if type(offset) is not int or offset < 0 or type(length) is not int or not 1 <= length <= CHUNK:
            raise ValueError('Invalid artifact range')
        if expected_sha256 is not None and (not isinstance(expected_sha256, str) or not re.fullmatch('[a-f0-9]{64}', expected_sha256)):
            raise ValueError('Invalid expected artifact digest')
        def read(db):
            row = db.execute('SELECT manifest,digest,size FROM engineering_artifacts WHERE id=? AND job_id=? AND principal=?', (artifact_id, job['id'], job['principal'])).fetchone()
            if row is None:
                raise ExecutionBindingError('EXECUTION_ARTIFACT_UNAVAILABLE', 'The requested artifact is unavailable in this job scope.', 404)
            reference = json.loads(row[0])
            if (reference.get('sha256') != row[1] or reference.get('byte_length') != row[2]
                    or reference.get('result_ref') != artifact_id or reference.get('job_id') != job['id']):
                raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained artifact manifest failed its integrity check.')
            if expected_sha256 is not None and expected_sha256 != reference['sha256']:
                raise ExecutionBindingError('EXECUTION_ARTIFACT_CHANGED', 'Resume requires the original artifact digest.', 412)
            if offset > reference['byte_length']:
                raise ValueError('Artifact range exceeds retained length')
            fixed = reference.get('chunk_size') == CHUNK
            first = offset // CHUNK if fixed else 0
            last = (min(offset + length, reference['byte_length']) - 1) // CHUNK if fixed else MAX_ARTIFACT
            cursor = db.execute('SELECT sequence,aad,digest,size,payload FROM engineering_artifact_chunks WHERE artifact_id=? AND sequence BETWEEN ? AND ? ORDER BY sequence', (artifact_id, first, last))
            leading = cursor.fetchone()
            chunks = chain([leading], cursor) if leading is not None else None
            if chunks is None:
                from v14.engineering_cold_history import artifact_chunks
                try:
                    chunks = artifact_chunks(db, artifact_id, job['id'], job['principal'], first, last)
                except (OSError, ValueError, InvalidTag) as error:
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_UNAVAILABLE', 'Verified cold evidence is unavailable; restore its original archive before continuing.') from error
            raw, position, expected_sequence = bytearray(), first * CHUNK if fixed else 0, first
            for sequence, aad, checksum, size, envelope in chunks:
                if (sequence != expected_sequence or type(size) is not int or not 0 <= size <= CHUNK
                        or fixed and size != min(CHUNK, reference['byte_length'] - position)):
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained artifact failed its integrity check.')
                start, end = max(0, offset - position), min(size, offset + length - position)
                if start < end:
                    try:
                        value = base64.b64decode(EngineeringCipher.decrypt(db, aad, envelope), validate=True)
                    except (ValueError, InvalidTag) as error:
                        raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained artifact failed authentication.') from error
                    if len(value) != size or hashlib.sha256(value).hexdigest() != checksum:
                        raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained artifact failed its integrity check.')
                    raw.extend(value[start:end])
                position += size
                expected_sequence += 1
            value = bytes(raw)
            expected = min(length, reference['byte_length'] - offset)
            if len(value) != expected or not fixed and position != reference['byte_length']:
                raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained artifact has missing chunks.')
            return {'reference': reference, 'offset': offset, 'byte_length': len(value),
                    'content_base64': base64.b64encode(value).decode(), 'page_sha256': hashlib.sha256(value).hexdigest(),
                    'next_offset': offset + len(value), 'has_more': offset + len(value) < reference['byte_length']}
        return self.store.read(read)

    def pinned_json(self, job, purpose):
        """Resolve a unique private checkpoint by job, principal and bounded purpose."""
        def read(db):
            rows = db.execute('SELECT a.manifest FROM engineering_artifact_pins p JOIN engineering_artifacts a '
                              'ON a.id=p.artifact_id AND a.job_id=p.job_id WHERE p.job_id=? AND p.purpose=? '
                              'AND a.principal=? LIMIT 2', (job['id'], purpose, job['principal'])).fetchall()
            if len(rows) > 1:
                raise ValueError('Conflicting evidence for the same immutable checkpoint')
            return json.loads(rows[0][0]) if rows else None
        ref = self.store.read(read)
        return self.json_value(job, ref) if ref is not None else None

    def json_value(self, job, reference):
        return json.loads(self.read_bytes(job, reference))

    def read_bytes(self, job, reference):
        if reference.get('byte_length', MAX_ARTIFACT + 1) > MAX_ARTIFACT:
            raise ExecutionBindingError('EXECUTION_ARTIFACT_OVERSIZE', 'The retained result exceeds the bounded stage reader.')
        raw, offset = bytearray(), 0
        while True:
            page = self.page(job, reference['result_ref'], offset)
            if page['reference'] != reference:
                raise ExecutionBindingError('EXECUTION_ARTIFACT_CHANGED', 'The retained result reference changed.')
            raw.extend(base64.b64decode(page['content_base64'], validate=True))
            offset = page['next_offset']
            if not page['has_more']:
                break
        if hashlib.sha256(raw).hexdigest() != reference['sha256']:
            raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The reconstructed result failed its digest check.')
        return bytes(raw)

    def checkpoint(self, job, value, purpose):
        result = dict(value)
        for key in ('files', 'tree', 'ci', 'model_input', 'raw_result'):
            if key in result:
                result[key] = self._checkpoint_value(job, result[key], purpose + ':' + key)
        # Keep paths/blob guards available to unhydrated report/graph readers.
        # Bound both single replacements and their combined phase payload.
        if isinstance(result.get('changes'), list):
            changes = [dict(change, content=self._checkpoint_value(job, change['content'], purpose + ':change-content'))
                       if isinstance(change, dict) and 'content' in change else change
                       for change in result['changes']]
            if self._exceeds_inline_bound(changes):
                changes = [dict(change, content=self.put_json(job, change['content'], purpose + ':change-content'))
                           if isinstance(change, dict) and isinstance(change.get('content'), str) else change
                           for change in changes]
                if self._exceeds_inline_bound(changes):
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_OVERSIZE', 'Source change metadata exceeds the bounded phase payload.')
            result['changes'] = changes
        return result

    def _checkpoint_value(self, job, item, purpose):
        if item is not None and not (isinstance(item, dict) and 'result_ref' in item) and self._exceeds_inline_bound(item):
            return self.put_json(job, item, purpose)
        return item

    @staticmethod
    def _exceeds_inline_bound(item):
        # Stop counting at the view bound instead of materializing JSON.
        size = 0
        for part in json.JSONEncoder(ensure_ascii=False).iterencode(item):
            size += len(part.encode())
            if size > 128 * 1024:
                return True
        return False

    def restore_stage(self, job):
        for key in ('files', 'tree', 'ci', 'model_input', 'raw_result'):
            item = job['data'].get(key)
            if isinstance(item, dict) and 'result_ref' in item:
                job['data'][key] = self.json_value(job, item)
        for change in job['data'].get('changes', []):
            item = change.get('content')
            if isinstance(item, dict) and 'result_ref' in item:
                content = self.json_value(job, item)
                if not isinstance(content, str):
                    raise ExecutionBindingError('EXECUTION_ARTIFACT_CORRUPT', 'The retained source change is not UTF-8 text.')
                change['content'] = content
