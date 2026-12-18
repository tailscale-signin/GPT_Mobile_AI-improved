"""Small supervisor-only startup observation, independent of model and dashboard probes."""
import sqlite3
from pathlib import Path

from v14.journal import SCHEMA_VERSION, schema_version


def journal_status(runtime):
    if not runtime.GATEWAY_DURABLE_JOBS:
        return 'disabled'
    if not getattr(runtime, 'durable_job_initialized', False):
        return 'unavailable'
    lock = runtime.durable_job_lock
    # A busy journal can be checked on the next supervisor poll. Never wait
    # behind an unrelated writer on the startup control path.
    if not lock.acquire(blocking=False):
        return 'busy'
    try:
        # The ordinary runtime connection sets journal_mode=WAL and may wait
        # for a writer. Startup observation must never change database mode or
        # create a missing journal. Retry a contended journal on the next poll.
        uri = Path(runtime.GATEWAY_JOB_DB_PATH).resolve().as_uri() + '?mode=ro'
        conn = sqlite3.connect(uri, uri=True, timeout=0)
        try:
            conn.execute('PRAGMA busy_timeout=0')
            valid = schema_version(conn) == SCHEMA_VERSION
            conn.execute('SELECT job_id FROM gateway_jobs LIMIT 1').fetchone()
            return 'ready' if valid and getattr(runtime, 'durable_write_healthy', True) else 'write_failed'
        finally:
            conn.close()
    except sqlite3.OperationalError as error:
        if getattr(error, 'sqlite_errorcode', None) in (sqlite3.SQLITE_BUSY, sqlite3.SQLITE_LOCKED):
            return 'busy'
        return 'unavailable'
    except (OSError, sqlite3.Error, ValueError):
        return 'unavailable'
    finally:
        lock.release()


def startup_health(runtime, state):
    from v14.debug_projection import provenance
    journal = journal_status(runtime)
    with state.lock:
        draining = state.draining
        instance = state.instance_id
    return {'protocol': 1, 'version': runtime.GATEWAY_VERSION, 'instanceId': instance,
            'build': provenance(getattr(getattr(runtime, 'gateway_debug', None), 'provenance', {})),
            'runtimeHealthy': journal in {'ready', 'disabled'},
            'service': {'draining': draining}, 'checks': {'journal': journal, 'backend': 'unchecked'}}
