"""Bounded retained agent decisions; navigation data is never approval authority."""
import json
import re
from v14.agent_runs import SAFE_STATES

SCHEMA = 'gateway.engineering-agent-decisions.v1'
UNCERTAIN = {'STATE_UNVERIFIED', 'OUTCOME_UNKNOWN', 'DISCONNECTED', 'RUNTIME_LOST', 'REMOTE_CONTINUES'}


def projection(store, job):
    def read(db):
        result = {'schema': SCHEMA, 'job_id': job['id'], 'checkpoint_revision': job['revision'],
                  'head_sha': job['data'].get('head_sha'), 'coverage': 'COMPLETE', 'source': 'RETAINED_OBSERVATION',
                  'total_runs': 0, 'inspected_runs': 0, 'unavailable_runs': 0, 'decisions': []}
        row = db.execute('SELECT data,state,revision FROM engineering_jobs WHERE id=? AND principal=?',
                         (job['id'], job['principal'])).fetchone()
        # Compact rows intentionally omit inline data. Use the same authenticated
        # read-through owner as normal job reads, not the tombstone's empty head.
        current = store.decode(row, db)
        if current is None or (current['revision'], current['data'].get('head_sha')) != (job['revision'], job['data'].get('head_sha')):
            return dict(result, coverage='STALE')
        if not db.execute("SELECT 1 FROM sqlite_master WHERE type='table' AND name='engineering_agent_runs'").fetchone():
            return result
        result['total_runs'] = db.execute('SELECT COUNT(*) FROM engineering_agent_runs WHERE job_id=? AND principal=?',
                                          (job['id'], job['principal'])).fetchone()[0]
        for row in db.execute('SELECT payload FROM engineering_agent_runs WHERE job_id=? AND principal=? ORDER BY rowid LIMIT 32',
                              (job['id'], job['principal'])):
            result['inspected_runs'] += 1
            try:
                run = json.loads(row[0])
            except (json.JSONDecodeError, TypeError):
                run = None
            if (not isinstance(run, dict) or run.get('job_id') != job['id'] or run.get('principal') != job['principal']
                    or not re.fullmatch(r'ar_[a-f0-9]{40}', str(run.get('run_id')))):
                result['unavailable_runs'] += 1
                continue
            state = run.get('state')
            state = state if isinstance(state, str) and state in SAFE_STATES else 'STATE_UNVERIFIED'
            uncertain = state in UNCERTAIN or run.get('operation_state') in ('DISPATCHED', 'OUTCOME_UNKNOWN')
            waiting = state == 'WAITING_FOR_INPUT'
            if not uncertain and not waiting:
                continue
            source = run.get('source_sha')
            bound = isinstance(source, str) and re.fullmatch('[a-f0-9]{40}', source) and source == job['data'].get('head_sha')
            kind = ('SOURCE_REVIEW' if not bound else 'OUTCOME_OBSERVATION' if uncertain else
                    'PLAN_REVIEW' if isinstance(run.get('capabilities'), list) and 'approve_plan' in run['capabilities'] else 'INPUT')
            result['decisions'].append({'run_id': run['run_id'], 'kind': kind, 'state': state,
                                        'source_sha': source if isinstance(source, str) and re.fullmatch('[a-f0-9]{40}', source) else None})
        if result['total_runs'] > result['inspected_runs'] or result['unavailable_runs']:
            result['coverage'] = 'PARTIAL'
        return result
    return store.read(read)
