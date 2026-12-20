"""Bounded, encrypted observations of execution ownership; never replay authority."""
import hashlib
import json

from v14.engineering_crypto import EngineeringCipher
from v14.execution_binding import ExecutionBindingError

SCHEMA_VERSION = '1'
MAX_ROWS = 20000
MAX_BYTES = 32 * 1024 * 1024
MAX_RECORD_BYTES = 4096
PAGE_SIZE = 20
KINDS = {'ADMITTED', 'CLAIMED', 'RELEASED', 'RECOVERED', 'REVOKED', 'STOP_CONFIRMED'}


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), allow_nan=False)


def digest(value):
    return hashlib.sha256(value.encode('utf-8')).hexdigest() if value is not None else None


def present(db):
    row = db.execute("SELECT value FROM gateway_installation WHERE key='engineering_ownership_schema'").fetchone()
    if row and row[0] != SCHEMA_VERSION:
        raise ValueError('Unsupported engineering ownership history schema')
    return row is not None


def schema(db):
    if present(db):
        return
    db.execute('CREATE TABLE IF NOT EXISTS engineering_ownership_history ('
               'job_id TEXT NOT NULL, sequence INTEGER NOT NULL, observed_at_ms INTEGER NOT NULL, '
               'kind TEXT NOT NULL, payload TEXT NOT NULL, previous_hash TEXT NOT NULL, hash TEXT NOT NULL, '
               'cumulative_bytes INTEGER NOT NULL, PRIMARY KEY(job_id,sequence))')
    db.execute("CREATE TRIGGER IF NOT EXISTS engineering_ownership_no_update BEFORE UPDATE ON engineering_ownership_history "
               "BEGIN SELECT RAISE(ABORT,'Ownership history is append-only'); END")
    db.execute("CREATE TRIGGER IF NOT EXISTS engineering_ownership_no_delete BEFORE DELETE ON engineering_ownership_history "
               "BEGIN SELECT RAISE(ABORT,'Retain ownership history with its job'); END")
    db.execute("INSERT INTO gateway_installation VALUES('engineering_ownership_schema',?)", (SCHEMA_VERSION,))


def record(db, job_id, kind, *, before_lease=None, after_lease=None, now, process_id=None):
    """Append in the caller's lease transaction, without storing bearer leases.

    Admission begins complete history for new jobs. An upgraded job's first
    observed transition remains explicitly incomplete before that observation.
    Claims reserve enough space for revocation and its later stop confirmation.
    """
    if kind not in KINDS:
        raise ValueError('Unsupported ownership transition')
    schema(db)
    current = db.execute('SELECT principal,state,revision,lease FROM engineering_jobs WHERE id=?', (job_id,)).fetchone()
    if current is None or current[3] != after_lease:
        raise ValueError('Ownership observation differs from its committed transition')
    epoch = db.execute('SELECT epoch FROM engineering_owner_epochs WHERE job_id=?', (job_id,)).fetchone()
    owner_epoch = epoch[0] if epoch else 0
    previous = db.execute('SELECT sequence,observed_at_ms,kind,substr(payload,1,?),previous_hash,hash,cumulative_bytes '
                          'FROM engineering_ownership_history '
                          'WHERE job_id=? ORDER BY sequence DESC LIMIT 1', (MAX_RECORD_BYTES + 1, job_id)).fetchone()
    if previous:
        retained = _decode(db, job_id, previous)
        if db.execute('SELECT 1 FROM engineering_ownership_history WHERE job_id=? AND sequence=0', (job_id,)).fetchone() is None:
            raise ValueError('Ownership history origin is incomplete')
        if previous[0] > 0:
            anchor = db.execute('SELECT hash FROM engineering_ownership_history WHERE job_id=? AND sequence=?',
                                (job_id, previous[0] - 1)).fetchone()
            if anchor is None or anchor[0] != retained['previous_hash']:
                raise ValueError('Ownership history tail is incomplete')
    sequence, previous_hash, used = (previous[0] + 1, previous[5], previous[6]) if previous else (0, '', 0)
    if (type(owner_epoch) is not int or owner_epoch < 0 or type(current[2]) is not int or current[2] < 0
            or not isinstance(current[1], str) or len(current[1]) > 40):
        raise ValueError('Invalid retained ownership identity')
    payload = {'schema_version': 1, 'job_id': job_id, 'kind': kind,
               'principal_sha256': digest(current[0]), 'state': current[1], 'revision': current[2],
               'owner_epoch': owner_epoch, 'from_lease_sha256': digest(before_lease),
               'to_lease_sha256': digest(after_lease), 'process_sha256': digest(process_id),
               'grants_execution_authority': False}
    if previous is None:
        payload['history_origin'] = 'ADMISSION' if kind == 'ADMITTED' else 'FIRST_RETAINED_OBSERVATION'
        payload['earlier_history_retained'] = kind == 'ADMITTED'
    if kind == 'ADMITTED':
        marker = db.execute("SELECT json_extract(data,'$.intelligence_contract') FROM engineering_jobs WHERE id=?",
                            (job_id,)).fetchone()[0]
        if marker is not None:
            payload['intelligence_contract'] = json.loads(marker)
    raw = canonical(payload)
    encrypted = EngineeringCipher.encrypt(db, 'ownership:' + job_id + ':' + str(sequence), raw)
    size = len(encrypted.encode('utf-8'))
    reserve = 2 if kind == 'CLAIMED' else 0
    if size > MAX_RECORD_BYTES or sequence + 1 + reserve > MAX_ROWS or used + size + reserve * MAX_RECORD_BYTES > MAX_BYTES:
        raise ExecutionBindingError('EXECUTION_OWNERSHIP_HISTORY_CAPACITY',
                                    'Ownership history is full. Retained transitions were not discarded; continue with a new admitted task.')
    observed = int(now * 1000)
    used += size
    checksum = digest(canonical([job_id, sequence, observed, kind, encrypted, previous_hash, used]))
    db.execute('INSERT INTO engineering_ownership_history VALUES(?,?,?,?,?,?,?,?)',
               (job_id, sequence, observed, kind, encrypted, previous_hash, checksum, used))
    return {'sequence': sequence, 'sha256': checksum}


def _decode(db, job_id, row):
    sequence, observed, kind, payload, previous, checksum, used = row
    size = len(payload.encode('utf-8'))
    if (type(sequence) is not int or not 0 <= sequence < MAX_ROWS or kind not in KINDS
            or type(used) is not int or not size <= used <= MAX_BYTES):
        raise ValueError('Ownership history record is outside its retained bound')
    if size > MAX_RECORD_BYTES:
        raise ValueError('Ownership history entry exceeds its retained bound')
    if digest(canonical([job_id, sequence, observed, kind, payload, previous, used])) != checksum:
        raise ValueError('Ownership history integrity mismatch')
    decoded = json.loads(EngineeringCipher.decrypt(db, 'ownership:' + job_id + ':' + str(sequence), payload))
    if (decoded.get('schema_version') != 1 or decoded.get('job_id') != job_id
            or decoded.get('kind') != kind or decoded.get('grants_execution_authority') is not False):
        raise ValueError('Ownership history identity mismatch')
    return {'sequence': sequence, 'observed_at_ms': observed, 'kind': kind,
            'previous_hash': previous, 'sha256': checksum, 'observation': decoded}


def page(db, job_id, after=-1):
    if type(after) is not int or not -1 <= after < MAX_ROWS:
        raise ValueError('Invalid ownership history cursor')
    result = {'transitions': [], 'has_more': False, 'next_cursor': after,
              'history_origin': 'NOT_RETAINED', 'earlier_history_retained': False,
              'grants_execution_authority': False}
    if not present(db):
        return result
    fields = ('sequence,observed_at_ms,kind,substr(payload,1,' + str(MAX_RECORD_BYTES + 1) + '),'
              'previous_hash,hash,cumulative_bytes')
    first = db.execute('SELECT ' + fields + ' FROM engineering_ownership_history WHERE job_id=? AND sequence=0', (job_id,)).fetchone()
    if first is None:
        if db.execute('SELECT 1 FROM engineering_ownership_history WHERE job_id=? LIMIT 1', (job_id,)).fetchone():
            raise ValueError('Ownership history origin is incomplete')
        return result
    origin = _decode(db, job_id, first)['observation']
    result.update(history_origin=origin['history_origin'], earlier_history_retained=origin['earlier_history_retained'])
    previous = ''
    if after >= 0:
        anchor = db.execute('SELECT ' + fields + ' FROM engineering_ownership_history WHERE job_id=? AND sequence=?', (job_id, after)).fetchone()
        if anchor is None:
            raise ValueError('Ownership history cursor is unavailable')
        previous = _decode(db, job_id, anchor)['sha256']
    rows = db.execute('SELECT ' + fields + ' FROM engineering_ownership_history WHERE job_id=? AND sequence>? '
                      'ORDER BY sequence LIMIT ?', (job_id, after, PAGE_SIZE + 1)).fetchall()
    for expected, row in enumerate(rows[:PAGE_SIZE], after + 1):
        record = _decode(db, job_id, row)
        if record['sequence'] != expected or record['previous_hash'] != previous:
            raise ValueError('Ownership history sequence or hash chain is incomplete')
        result['transitions'].append(record)
        previous = record['sha256']
    result.update(has_more=len(rows) > PAGE_SIZE,
                  next_cursor=result['transitions'][-1]['sequence'] if result['transitions'] else after)
    return result
