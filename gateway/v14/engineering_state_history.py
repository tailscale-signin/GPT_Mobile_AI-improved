"""Deterministic, authority-free reconstruction of retained engineering state."""
import json


VERSION = 1
MAX_TRANSITIONS_PER_JOB = 20000
MAX_RETAINED_BYTES_PER_JOB = 256 * 1024 * 1024


def _columns(db, table):
    return {row[1]: row for row in db.execute(f'PRAGMA table_info({table})')}


def schema(db):
    """Install the transition journal without rewriting an existing task.

    Existing tasks receive an explicit incomplete baseline. Tasks admitted after
    this schema is installed begin at sequence zero and retain every material
    row change. The active lease value is deliberately never copied: historical
    observation cannot restore execution authority.
    """
    marker = db.execute(
        "SELECT value FROM gateway_installation WHERE key='engineering_state_history_schema'"
    ).fetchone()
    if marker and marker[0] != str(VERSION):
        raise ValueError('Unsupported engineering state history schema')
    db.execute(
        'CREATE TABLE IF NOT EXISTS engineering_state_history ('
        'job_id TEXT NOT NULL, sequence INTEGER NOT NULL, revision INTEGER NOT NULL, '
        'state TEXT NOT NULL, next_at REAL NOT NULL, lease_active INTEGER NOT NULL, '
        'data TEXT NOT NULL, created_at REAL NOT NULL, complete_history INTEGER NOT NULL, '
        'PRIMARY KEY(job_id,sequence))'
    )
    had_usage = db.execute(
        "SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_state_history_usage'"
    ).fetchone()
    db.execute(
        'CREATE TABLE IF NOT EXISTS engineering_state_history_usage ('
        'job_id TEXT PRIMARY KEY, records INTEGER NOT NULL, bytes INTEGER NOT NULL)'
    )
    expected = {
        'job_id', 'sequence', 'revision', 'state', 'next_at', 'lease_active',
        'data', 'created_at', 'complete_history'
    }
    columns = _columns(db, 'engineering_state_history')
    primary = tuple(row[1] for row in sorted(columns.values(), key=lambda row: row[5]) if row[5])
    if set(columns) != expected or primary != ('job_id', 'sequence'):
        raise ValueError('Unsupported engineering state history table')
    usage = _columns(db, 'engineering_state_history_usage')
    usage_primary = tuple(row[1] for row in sorted(usage.values(), key=lambda row: row[5]) if row[5])
    if set(usage) != {'job_id', 'records', 'bytes'} or usage_primary != ('job_id',):
        raise ValueError('Unsupported engineering state history usage table')
    if marker is None:
        # A migration baseline reconstructs the current retained state, while
        # explicitly refusing to invent transitions that predate this schema.
        db.execute(
            'INSERT INTO engineering_state_history '
            '(job_id,sequence,revision,state,next_at,lease_active,data,created_at,complete_history) '
            'SELECT id,0,revision,state,next_at,lease IS NOT NULL,data,?,0 FROM engineering_jobs '
            'WHERE NOT EXISTS (SELECT 1 FROM engineering_state_history h WHERE h.job_id=engineering_jobs.id)',
            (0.0,)
        )
    db.execute(
        'CREATE TRIGGER IF NOT EXISTS engineering_state_history_insert '
        'AFTER INSERT ON engineering_jobs BEGIN '
        "SELECT CASE WHEN json_valid(NEW.data)!=1 THEN RAISE(ABORT,'invalid engineering task state') END; "
        f"SELECT CASE WHEN LENGTH(CAST(NEW.data AS BLOB))>{MAX_RETAINED_BYTES_PER_JOB} "
        "THEN RAISE(ABORT,'engineering state history capacity') END; "
        'INSERT INTO engineering_state_history '
        '(job_id,sequence,revision,state,next_at,lease_active,data,created_at,complete_history) '
        'VALUES(NEW.id,0,NEW.revision,NEW.state,NEW.next_at,NEW.lease IS NOT NULL,NEW.data,'
        "(julianday('now')-2440587.5)*86400.0,1); "
        'INSERT INTO engineering_state_history_usage VALUES('
        'NEW.id,1,LENGTH(CAST(NEW.data AS BLOB))); END'
    )
    update_trigger = (
        'CREATE TRIGGER engineering_state_history_update '
        'AFTER UPDATE ON engineering_jobs WHEN '
        'OLD.state IS NOT NEW.state OR OLD.revision IS NOT NEW.revision OR '
        'OLD.next_at IS NOT NEW.next_at OR (OLD.lease IS NULL)!=(NEW.lease IS NULL) OR OLD.data IS NOT NEW.data '
        'BEGIN '
        "SELECT CASE WHEN json_valid(NEW.data)!=1 THEN RAISE(ABORT,'invalid engineering task state') END; "
        "SELECT CASE WHEN NOT EXISTS (SELECT 1 FROM engineering_state_history_usage "
        "WHERE job_id=NEW.id AND records>0 AND bytes>=0 AND records=(SELECT sequence+1 "
        "FROM engineering_state_history WHERE job_id=NEW.id ORDER BY sequence DESC LIMIT 1)) "
        "THEN RAISE(ABORT,'invalid engineering state history accounting') END; "
        f'SELECT CASE WHEN (SELECT records FROM engineering_state_history_usage WHERE job_id=NEW.id)>={MAX_TRANSITIONS_PER_JOB} '
        f'OR (SELECT bytes FROM engineering_state_history_usage WHERE job_id=NEW.id)'
        f'+LENGTH(CAST(NEW.data AS BLOB))>{MAX_RETAINED_BYTES_PER_JOB} '
        "THEN RAISE(ABORT,'engineering state history capacity') END; "
        'INSERT INTO engineering_state_history '
        '(job_id,sequence,revision,state,next_at,lease_active,data,created_at,complete_history) '
        'VALUES(NEW.id,(SELECT records FROM engineering_state_history_usage WHERE job_id=NEW.id),'
        "NEW.revision,NEW.state,NEW.next_at,NEW.lease IS NOT NULL,NEW.data,(julianday('now')-2440587.5)*86400.0,"
        '(SELECT complete_history FROM engineering_state_history WHERE job_id=NEW.id AND sequence=0)); '
        'UPDATE engineering_state_history_usage SET records=records+1,'
        'bytes=bytes+LENGTH(CAST(NEW.data AS BLOB)) WHERE job_id=NEW.id; END'
    )
    # The v1 table layout is unchanged. Rebuild counters once in the same
    # writer transaction that installs the new trigger (also on older backups).
    installed = db.execute(
        "SELECT sql FROM sqlite_master WHERE type='trigger' AND name='engineering_state_history_update'"
    ).fetchone()
    if marker is None or not had_usage or not installed or installed[0] != update_trigger:
        db.execute(
            'INSERT INTO engineering_state_history_usage(job_id,records,bytes) '
            'SELECT job_id,COUNT(*),SUM(LENGTH(CAST(data AS BLOB))) FROM engineering_state_history GROUP BY job_id '
            'ON CONFLICT(job_id) DO UPDATE SET records=excluded.records,bytes=excluded.bytes'
        )
        db.execute('DROP TRIGGER IF EXISTS engineering_state_history_update')
        db.execute(update_trigger)
    if marker is None:
        db.execute("INSERT INTO gateway_installation VALUES('engineering_state_history_schema',?)", (str(VERSION),))


def compact_to_baseline(db, job_id):
    """Retain the compacted marker while its complete history stays in backup."""
    row = db.execute(
        'SELECT revision,state,next_at,lease_active,data,created_at FROM engineering_state_history '
        'WHERE job_id=? ORDER BY sequence DESC LIMIT 1', (job_id,)
    ).fetchone()
    if row is None:
        raise ValueError('Engineering state transition history is unavailable')
    db.execute('DELETE FROM engineering_state_history WHERE job_id=?', (job_id,))
    db.execute(
        'INSERT INTO engineering_state_history '
        '(job_id,sequence,revision,state,next_at,lease_active,data,created_at,complete_history) '
        'VALUES(?,0,?,?,?,?,?, ?,0)', (job_id, *row)
    )
    db.execute(
        'UPDATE engineering_state_history_usage SET records=1,bytes=? WHERE job_id=?',
        (len(row[4].encode()), job_id)
    )


def reconstruct(db, job_id, sequence=None):
    """Validate and reconstruct one retained transition without reviving a lease."""
    if sequence is not None and (type(sequence) is not int or sequence < 0):
        raise ValueError('Invalid engineering state transition sequence')
    limit = '' if sequence is None else ' AND sequence<=?'
    arguments = (job_id,) if sequence is None else (job_id, sequence)
    rows = list(db.execute(
        'SELECT sequence,revision,state,next_at,lease_active,data,complete_history '
        'FROM engineering_state_history WHERE job_id=?' + limit + ' ORDER BY sequence', arguments
    ))
    if not rows or sequence is not None and rows[-1][0] != sequence:
        return None
    if any(row[0] != index for index, row in enumerate(rows)):
        raise ValueError('Engineering state transition history is incomplete')
    decoded = []
    for row in rows:
        value = json.loads(row[5])
        if not isinstance(value, dict) or value.get('id') != job_id:
            raise ValueError('Engineering state transition payload is invalid')
        if value.get('cold_history_ref'):
            from v14.engineering_cold_history import job_payload
            value = job_payload(db, row[5])
        decoded.append(value)
    selected, task = rows[-1], decoded[-1]
    task.update(state=selected[2], revision=selected[1])
    task.pop('_execution_lease', None)
    task.pop('_owner_epoch', None)
    return {
        'task': task,
        'reconstruction': {
            'schema_version': VERSION,
            'job_id': job_id,
            'sequence': selected[0],
            'revision': selected[1],
            'transition_count': len(rows),
            'history_complete': bool(rows[0][6]),
            'migrated_baseline': not bool(rows[0][6]),
            'lease_active_observed': bool(selected[4]),
            'execution_authority_restored': False,
        },
    }
