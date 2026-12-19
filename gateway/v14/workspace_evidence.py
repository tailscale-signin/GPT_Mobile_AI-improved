"""Bounded queries over the existing private, append-only workspace evidence.

The index contains encrypted structural projections, not another source of
completion authority. Its lookup keys are scoped hashes; source text and paths
are not copied into plaintext database indexes. Current checks still decide
whether an indexed observation can support a task dependency.
"""
import hashlib
import hmac
import json
import re

from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import canonical, fingerprint

FILTERS = {'action', 'path', 'check_id', 'requirement_id', 'receipt_sha256'}
CHECK_ACTIONS = {'check', 'run_test', 'test_update', 'compile_module', 'lint_changed_files', 'check_patch', 'next_edit_validate'}
FIELDS = ('action', 'head_sha', 'receipt_sha256', 'path', 'blob_sha', 'start_line', 'end_line',
          'next_line', 'total_lines', 'content_sha256', 'check_id', 'patch_identity', 'policy_sha256',
          'status', 'scope', 'complete_validation')
BACKFILL_PAGE = 64


def scope(job):
    head = job.get('data', {}).get('head_sha')
    if (not job.get('principal') or not job.get('id') or not job.get('request', {}).get('repository')
            or not re.fullmatch('[a-f0-9]{40}', str(head))):
        raise ValueError('Evidence queries require the current owner, job, repository and exact source revision')
    return fingerprint([job['principal'], job['id'], job['request']['repository'], head])


def schema(db):
    db.execute('CREATE TABLE IF NOT EXISTS engineering_workspace_evidence ('
               'job_id TEXT NOT NULL,binding TEXT NOT NULL,receipt_sha256 TEXT NOT NULL,'
               'sequence INTEGER NOT NULL,ledger_receipt_id TEXT NOT NULL,is_check INTEGER NOT NULL,'
               'metadata TEXT NOT NULL,PRIMARY KEY(job_id,binding,receipt_sha256))')
    db.execute('CREATE INDEX IF NOT EXISTS workspace_evidence_page ON '
               'engineering_workspace_evidence(job_id,binding,sequence)')
    db.execute('CREATE TABLE IF NOT EXISTS engineering_workspace_evidence_keys ('
               'job_id TEXT NOT NULL,binding TEXT NOT NULL,receipt_sha256 TEXT NOT NULL,key_hash TEXT NOT NULL,'
               'PRIMARY KEY(job_id,binding,receipt_sha256,key_hash))')
    db.execute('CREATE INDEX IF NOT EXISTS workspace_evidence_lookup ON '
               'engineering_workspace_evidence_keys(job_id,binding,key_hash,receipt_sha256)')
    db.execute('CREATE TABLE IF NOT EXISTS engineering_workspace_evidence_scan ('
               'job_id TEXT PRIMARY KEY,through_sequence INTEGER NOT NULL,omitted INTEGER NOT NULL)')


def index(db, job, payload, sequence, ledger_receipt_id):
    """Called in the same transaction as the immutable evidence append."""
    schema(db)
    receipt = payload.get('workspace_receipt') if isinstance(payload, dict) else None
    omitted = 0
    if isinstance(receipt, dict):
        ref = receipt.get('receipt_sha256')
        actual = hashlib.sha256(json.dumps({k: v for k, v in receipt.items() if k != 'receipt_sha256'},
                                          sort_keys=True).encode()).hexdigest()
        if (not isinstance(ref, str) or ref != actual or not job.get('principal') or
                not job.get('request', {}).get('repository') or
                not re.fullmatch('[a-f0-9]{40}', str(receipt.get('head_sha'))) or
                receipt.get('head_sha') != job.get('data', {}).get('head_sha')):
            omitted = 1
        else:
            binding = scope(job)
            metadata = {key: receipt[key] for key in FIELDS if key in receipt}
            metadata['ledger_receipt_id'] = ledger_receipt_id
            metadata['sequence'] = sequence
            if len(canonical(metadata).encode()) > 4096:
                omitted = 1
            else:
                aad = job['id'] + ':workspace-evidence:' + binding + ':' + ref
                envelope = EngineeringCipher.encrypt(db, aad, canonical(metadata))
                db.execute('INSERT OR IGNORE INTO engineering_workspace_evidence VALUES(?,?,?,?,?,?,?)',
                           (job['id'], binding, ref, sequence, ledger_receipt_id,
                            int(receipt.get('action') in CHECK_ACTIONS), envelope))
                keys = [(key, receipt[key]) for key in FILTERS - {'requirement_id'}
                        if isinstance(receipt.get(key), str)]
                check = job.get('data', {}).get('workspace_checks', {}).get(receipt.get('check_id'), {})
                cases = {row.get('name') for row in check.get('case_results', []) if isinstance(row, dict)}
                for requirement in job.get('request', {}).get('acceptance', []):
                    expected = {row.get('name') for row in requirement.get('evidence', [])
                                if isinstance(row, dict) and row.get('kind') == 'behavior_test'}
                    if expected and cases.intersection(expected):
                        keys.append(('requirement_id', requirement['id']))
                for key, value in keys:
                    db.execute('INSERT OR IGNORE INTO engineering_workspace_evidence_keys VALUES(?,?,?,?)',
                               (job['id'], binding, ref, fingerprint([binding, key, value])))
    elif isinstance(payload, dict) and isinstance(payload.get('result_ref'), dict):
        # Older oversized ledger entries retain an artifact reference. A bounded
        # index rebuild does not silently hydrate up to 32 MiB per old record.
        facts = payload.get('facts') or {}
        omitted = int(any(key.startswith('/workspace_receipt/') for key in facts))
    previous = db.execute('SELECT through_sequence,omitted FROM engineering_workspace_evidence_scan '
                          'WHERE job_id=?', (job['id'],)).fetchone()
    if sequence == (previous[0] + 1 if previous else 0):
        db.execute('INSERT INTO engineering_workspace_evidence_scan VALUES(?,?,?) '
                   'ON CONFLICT(job_id) DO UPDATE SET through_sequence=excluded.through_sequence,omitted=excluded.omitted',
                   (job['id'], sequence, (previous[1] if previous else 0) + omitted))


def _owner(db, job):
    row = db.execute('SELECT principal FROM engineering_jobs WHERE id=?', (job['id'],)).fetchone()
    if row is None or row[0] != job['principal']:
        raise PermissionError('Evidence is available only within its admitted job owner')


def _catch_up(db, job):
    """Recover old ledgers in finite pages; omissions never imply full coverage."""
    schema(db)
    from v14.evidence import EvidenceLedger
    EvidenceLedger.schema(db)
    previous = db.execute('SELECT through_sequence FROM engineering_workspace_evidence_scan WHERE job_id=?',
                          (job['id'],)).fetchone()
    after = previous[0] if previous else -1
    rows = db.execute('SELECT sequence,receipt_id,observed_at_ms,kind,payload,previous_hash,hash '
                      'FROM engineering_evidence WHERE job_id=? AND sequence>? ORDER BY sequence LIMIT ?',
                      (job['id'], after, BACKFILL_PAGE)).fetchall()
    for sequence, ref, observed, kind, encrypted, previous_hash, digest in rows:
        actual = hashlib.sha256(canonical([job['id'], sequence, observed, kind, encrypted, previous_hash]).encode()).hexdigest()
        if actual != digest:
            raise ValueError('Evidence integrity mismatch during index recovery')
        payload = json.loads(EngineeringCipher.decrypt(db, job['id'] + ':' + str(sequence), encrypted))
        # Index each historical receipt at its own source, never relabel it as
        # the current revision. The owner and repository remain job-scoped.
        receipt = payload.get('workspace_receipt') if isinstance(payload, dict) else None
        historical = dict(job, data=dict(job['data'], head_sha=receipt.get('head_sha'))) if isinstance(receipt, dict) else job
        index(db, historical, payload, sequence, ref)
    row = db.execute('SELECT through_sequence,omitted FROM engineering_workspace_evidence_scan WHERE job_id=?',
                     (job['id'],)).fetchone()
    return row if row else (-1, 0)


def _decode(db, job, binding, row):
    ref, envelope = row
    aad = job['id'] + ':workspace-evidence:' + binding + ':' + ref
    result = json.loads(EngineeringCipher.decrypt(db, aad, envelope))
    if result.get('receipt_sha256') != ref or result.get('head_sha') != job['data']['head_sha']:
        raise ValueError('Evidence index identity mismatch')
    return result


def query(store, job, action):
    if job.get('_workspace_scoped_worker'):
        raise PermissionError('Scoped workers retrieve evidence only within their isolated context')
    binding = scope(job)
    filters = action.get('filters', {})
    limit = action.get('limit', 8)
    if (not isinstance(filters, dict) or set(filters) - FILTERS or
            any(not isinstance(value, str) or not 1 <= len(value) <= 1024 for value in filters.values()) or
            type(limit) is not int or not 1 <= limit <= 8):
        raise ValueError('Query exact action, path, check_id, requirement_id or receipt_sha256 filters; return 1–8 rows')
    query_binding = fingerprint([binding, filters, limit])
    cursor = action.get('cursor')
    if cursor is not None and (not isinstance(cursor, dict) or set(cursor) != {'binding', 'after', 'upper', 'signature'} or
            cursor.get('binding') != query_binding or any(type(cursor.get(k)) is not int or cursor[k] < -1 for k in ('after', 'upper')) or
            not isinstance(cursor.get('signature'), str) or not re.fullmatch('[a-f0-9]{64}', cursor['signature']) or
            cursor['after'] > cursor['upper']):
        raise ValueError('Evidence continuation belongs to a different owner, query or revision')

    def read(db):
        _owner(db, job)
        def sign(value):
            identity = {key: value[key] for key in ('binding', 'after', 'upper')}
            return hmac.new(EngineeringCipher.key(db, True),
                            ('workspace-evidence-cursor-v1:' + canonical(identity)).encode(), hashlib.sha256).hexdigest()
        if cursor is not None and not hmac.compare_digest(cursor['signature'], sign(cursor)):
            raise ValueError('Evidence continuation was not issued for this exact page position')
        through, omitted = _catch_up(db, job)
        newest = db.execute('SELECT COALESCE(MAX(sequence),-1) FROM engineering_evidence WHERE job_id=?', (job['id'],)).fetchone()[0]
        upper, after = (cursor['upper'], cursor['after']) if cursor is not None else (newest, -1)
        if upper > newest:
            raise ValueError('Evidence continuation exceeds the retained ledger')
        # Rebuilding an index after a backup restore must not rewind a cursor
        # whose earlier page the caller has already observed.
        available = max(after, min(upper, through))
        clauses = ['e.job_id=?', 'e.binding=?', 'e.sequence>?', 'e.sequence<=?']
        args = [job['id'], binding, after, available]
        for key, value in sorted(filters.items()):
            clauses.append('EXISTS (SELECT 1 FROM engineering_workspace_evidence_keys k WHERE k.job_id=e.job_id '
                           'AND k.binding=e.binding AND k.receipt_sha256=e.receipt_sha256 AND k.key_hash=?)')
            args.append(fingerprint([binding, key, value]))
        rows = db.execute('SELECT e.receipt_sha256,e.metadata FROM engineering_workspace_evidence e WHERE ' +
                          ' AND '.join(clauses) + ' ORDER BY e.sequence LIMIT ?', (*args, limit + 1)).fetchall()
        matches = [_decode(db, job, binding, row) for row in rows[:limit]]
        more_rows = len(rows) > limit
        next_after = matches[-1]['sequence'] if more_rows else available
        continuation = {'binding': query_binding, 'after': next_after, 'upper': upper} if more_rows or through < upper else None
        if continuation is not None:
            continuation['signature'] = sign(continuation)
        return {'head_sha': job['data']['head_sha'], 'matches': matches, 'next_cursor': continuation,
                'index_complete': through >= upper and omitted == 0, 'index_omissions': omitted,
                'indexed_through_sequence': through,
                'page_complete': continuation is None, 'source_text_included': False,
                'completion_authority': False, 'coverage': 'RETAINED_WORKSPACE_OBSERVATIONS',
                'next_action': 'Use exact source ranges or ledger_receipt_id to inspect full retained evidence'}
    return store.tx(read)


def lookup_receipts(backend, job, references):
    """Resolve named observation identities without loading source or widening scope."""
    found = {row.get('receipt_sha256'): row for row in job['data'].get('workspace_receipts', [])
             if row.get('head_sha') == job['data']['head_sha'] and row.get('receipt_sha256') in references}
    store = getattr(getattr(backend, 'private_artifacts', None), 'store', None)
    if not references or store is None or not callable(getattr(store, 'tx', None)):
        return found
    if job.get('_workspace_scoped_worker'):
        return found
    binding = scope(job)
    def read(db):
        _owner(db, job)
        _catch_up(db, job)
        placeholders = ','.join('?' for _ in references)
        rows = db.execute('SELECT receipt_sha256,metadata FROM engineering_workspace_evidence WHERE job_id=? '
                          'AND binding=? AND receipt_sha256 IN (' + placeholders + ')',
                          (job['id'], binding, *references)).fetchall()
        return [_decode(db, job, binding, row) for row in rows]
    for row in store.tx(read):
        found.setdefault(row['receipt_sha256'], row)
    return found


def check_receipts(backend, job):
    """Retained check projections survive the small rolling model context."""
    store = getattr(getattr(backend, 'private_artifacts', None), 'store', None)
    if store is None or not callable(getattr(store, 'tx', None)) or job.get('_workspace_scoped_worker'):
        return []
    binding = scope(job)
    def read(db):
        _owner(db, job)
        _catch_up(db, job)
        # Preserve every exact proof referenced by an admitted task, then add
        # the latest observation for each current check. A long history of one
        # check cannot hide another check behind an oldest/newest row cutoff.
        references = sorted({ref for item in job['data'].get('workspace_task_plan', {}).get('items', [])[:80]
                             for ref in item.get('receipt_ids', [])[:16] if isinstance(ref, str)})
        found = {}
        for start in range(0, len(references), 256):
            selected = references[start:start + 256]
            placeholders = ','.join('?' for _ in selected)
            rows = db.execute('SELECT receipt_sha256,metadata FROM engineering_workspace_evidence '
                              'WHERE job_id=? AND binding=? AND is_check=1 AND receipt_sha256 IN (' + placeholders + ')',
                              (job['id'], binding, *selected)).fetchall()
            for row in rows:
                found[row[0]] = _decode(db, job, binding, row)
        # Imported, unverified candidates share this map without consuming the
        # execution allowance. Bound eligible current proofs, not map positions.
        current = [check_id for check_id, check in job['data'].get('workspace_checks', {}).items()
                   if check.get('source_sha') == job['data']['head_sha'] and check.get('status') == 'PASSED']
        for check_id in current[:24]:
            row = db.execute('SELECT e.receipt_sha256,e.metadata FROM engineering_workspace_evidence e '
                             'JOIN engineering_workspace_evidence_keys k ON k.job_id=e.job_id AND k.binding=e.binding '
                             'AND k.receipt_sha256=e.receipt_sha256 WHERE e.job_id=? AND e.binding=? AND e.is_check=1 '
                             'AND k.key_hash=? ORDER BY e.sequence DESC LIMIT 1',
                             (job['id'], binding, fingerprint([binding, 'check_id', check_id]))).fetchone()
            if row is not None:
                found[row[0]] = _decode(db, job, binding, row)
        return list(found.values())
    return store.tx(read)
