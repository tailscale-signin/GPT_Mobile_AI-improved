"""Versioned journal preflight and consistent local SQLite snapshots."""
import sqlite3
import time
import uuid
from pathlib import Path

SCHEMA_VERSION = 1
JOURNAL_TABLES = {
    'gateway_jobs': {
        'key': ('job_id',),
        'columns': {'job_id': 'TEXT', 'public_json': 'TEXT', 'result_json': 'TEXT',
                    'status': 'TEXT', 'created_at': 'NUMBER', 'updated_at': 'NUMBER', 'finished_at': 'NUMBER'},
        'legacy_optional': ('created_at', 'finished_at'),
        'payload': 'public_json',
        'create': 'CREATE TABLE gateway_jobs (job_id TEXT PRIMARY KEY, public_json TEXT NOT NULL, '
                  'result_json TEXT, status TEXT, created_at REAL, updated_at REAL, finished_at REAL)',
    },
    'gateway_events': {
        'key': ('job_id', 'sequence'),
        'columns': {'job_id': 'TEXT', 'sequence': 'INTEGER', 'event_json': 'TEXT', 'created_at': 'NUMBER'},
        'legacy_optional': ('created_at',),
        'payload': 'event_json',
        'create': 'CREATE TABLE gateway_events (job_id TEXT NOT NULL, sequence INTEGER NOT NULL, '
                  'event_json TEXT NOT NULL, created_at REAL NOT NULL, PRIMARY KEY(job_id, sequence))',
    },
}


def affinity(declaration):
    value = declaration.upper()
    if 'INT' in value:
        return 'INTEGER'
    if any(part in value for part in ('CHAR', 'CLOB', 'TEXT')):
        return 'TEXT'
    if not value or 'BLOB' in value:
        return 'BLOB'
    if any(part in value for part in ('REAL', 'FLOA', 'DOUB')):
        return 'REAL'
    return 'NUMERIC'


def journal_columns(conn, table, *, legacy=False):
    """Validate the known read/write contract without discarding additive fields.

    Column names alone cannot establish compatibility: a missing identity key
    admits duplicate jobs, and an extra required field prevents every write.
    Only the two fixed core tables are inspected; inputs never become SQL names.
    """
    specification = JOURNAL_TABLES[table]
    kind = conn.execute('SELECT type FROM sqlite_master WHERE name=?', (table,)).fetchone()
    if kind is None:
        return {}
    if kind[0] != 'table':
        raise ValueError(f'Unsupported {table} schema: expected a table')
    rows = list(conn.execute(f'PRAGMA table_xinfo({table})'))
    columns = {row[1]: row for row in rows}
    required = set(specification['columns']) - (set(specification['legacy_optional']) if legacy else set())
    if missing := required - columns.keys():
        raise ValueError(f"Unsupported {table} schema: missing {', '.join(sorted(missing))}")
    primary = tuple(row[1] for row in sorted(rows, key=lambda row: row[5]) if row[5])
    if primary != specification['key']:
        raise ValueError(f'Unsupported {table} schema: identity key differs')
    for name, row in columns.items():
        if name in specification['columns']:
            expected = specification['columns'][name]
            actual = affinity(row[2])
            if row[6] or (actual not in {'REAL', 'INTEGER', 'NUMERIC'} if expected == 'NUMBER' else actual != expected):
                raise ValueError(f'Unsupported {table} schema: incompatible {name}')
        elif row[3] and (row[4] is None or row[4].upper().strip(' ()') == 'NULL') and not row[6]:
            raise ValueError(f'Unsupported {table} schema: extra required column')
    return columns


def schema_version(conn):
    exists = conn.execute("SELECT type FROM sqlite_master WHERE name='gateway_schema'").fetchone()
    if not exists:
        return 0
    columns = list(conn.execute('PRAGMA table_info(gateway_schema)')) if exists[0] == 'table' else []
    if ({row[1] for row in columns} != {'id', 'version'}
            or tuple(row[1] for row in sorted(columns, key=lambda row: row[5]) if row[5]) != ('id',)
            or any(affinity(row[2]) != 'INTEGER' for row in columns)):
        raise ValueError('Unsupported gateway journal version metadata')
    rows = conn.execute('SELECT id,version FROM gateway_schema LIMIT 2').fetchall()
    if (len(rows) != 1 or rows[0][0] != 1 or type(rows[0][1]) is not int
            or rows[0][1] != SCHEMA_VERSION):
        raise ValueError("Unsupported gateway journal version; use its matching release")
    return rows[0][1]


def backup_database(source, destination, timeout=30):
    """Publish a verified snapshot, refusing to overwrite any existing file."""
    destination = Path(destination)
    destination.parent.mkdir(parents=True, exist_ok=True)
    # Exclusive creation is also safe against accidentally targeting the live DB.
    with destination.open('xb'):
        pass
    deadline = time.monotonic() + timeout
    def progress(status, remaining, total):
        if time.monotonic() >= deadline:
            raise TimeoutError("Journal backup exceeded its deadline")
    try:
        target = sqlite3.connect(destination)
        try:
            source.backup(target, pages=256, progress=progress, sleep=0.05)
            if target.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
                raise ValueError('Journal backup integrity check failed')
        finally:
            target.close()
        return destination
    except BaseException:
        destination.unlink(missing_ok=True)
        raise


def preflight(conn, database_path):
    if conn.execute('PRAGMA quick_check').fetchone()[0] != 'ok':
        raise ValueError('Journal integrity check failed; restore a verified snapshot')
    version = schema_version(conn)
    existing = conn.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='gateway_jobs'").fetchone()
    if not version and existing:
        database_path = Path(database_path)
        destination = database_path.parent / 'backups' / (database_path.name + '.pre-v14.1-' + uuid.uuid4().hex + '.sqlite3')
        return backup_database(conn, destination)
    return None


def record_schema(conn):
    conn.execute('CREATE TABLE IF NOT EXISTS gateway_schema (id INTEGER PRIMARY KEY CHECK(id=1), version INTEGER NOT NULL)')
    conn.execute('INSERT OR IGNORE INTO gateway_schema(id,version) VALUES(1,?)', (SCHEMA_VERSION,))


def read_connection(runtime):
    """Independent WAL snapshot; a reader never takes the writer's Python lock."""
    path = getattr(runtime, 'GATEWAY_JOB_DB_PATH', None)
    db = sqlite3.connect(Path(path).absolute().as_uri() + '?mode=ro', uri=True,
                         timeout=max(1.0, getattr(runtime, 'DURABLE_JOB_SQLITE_BUSY_TIMEOUT_MS', 1000) / 1000)) if path else runtime._durable_connect()
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA query_only=ON')
    return db
