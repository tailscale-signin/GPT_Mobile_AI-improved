"""Bind qualification observations to a capture, a task and the revisions actually observed."""
from datetime import datetime, timezone
from uuid import uuid4

from benchmarks.contracts import digest
from v14 import VERSION

SCHEMA = 'github.qualification-capture.v1'


def capture(scope):
    return {'schema': SCHEMA, 'id': str(uuid4()), 'captured_at': datetime.now(timezone.utc).isoformat(),
            'build': VERSION, 'scope': scope}


def observation(job, scenario, scan):
    data = job['data']
    ci = data.get('ci') or {}
    return {**capture('SINGLE_JOB'), 'job_id': job['id'], 'scenario': scenario,
            'job_revision': job.get('revision'), 'repository': job['request']['repository'],
            'source_sha': job['request'].get('source_sha'), 'base_sha': data.get('initial_base_sha'),
            'head_sha': data.get('head_sha'), 'pr': data.get('pr'), 'ci_head_sha': ci.get('head_sha'),
            'completeness': 'BOUNDED_SCAN_COMPLETE' if set(scan) == {'operations', 'attempts'} and
            all(value.get('complete') is True for value in scan.values()) else 'INCOMPLETE_OR_UNKNOWN'}


def binding(row):
    scope = row.get('capture')
    if not isinstance(scope, dict) or scope.get('schema') != SCHEMA or scope.get('scope') != 'SINGLE_JOB':
        return None
    if not all(scope.get(key) for key in ('id', 'captured_at', 'build', 'job_id', 'scenario', 'repository')):
        return None
    if any(scope.get(key) != row.get(key) for key in ('repository', 'scenario', 'job_id', 'source_sha', 'head_sha')):
        return None
    return {'job_id': row['job_id'], 'scenario': row['scenario'], 'capture_id': scope['id'],
            'observation_sha256': digest(row)}


def report_scope(rows, repository):
    observations = [binding(row) for row in rows]
    return {**capture('MULTIPLE_JOB_CAPTURES'), 'repository': repository, 'observations': observations,
            'completeness': 'BOUNDED_SCAN_COMPLETE' if rows and all(observations) and
            all(row['capture'].get('completeness') == 'BOUNDED_SCAN_COMPLETE' for row in rows) else 'INCOMPLETE_OR_UNKNOWN'}


def consistent(report):
    rows = report.get('cases', [])
    if 'capture' not in report and all('capture' not in row for row in rows):
        return True  # Historical qualification used route, case-contract and job bindings.
    scope = report.get('capture')
    if not isinstance(scope, dict) or scope.get('schema') != SCHEMA or scope.get('scope') != 'MULTIPLE_JOB_CAPTURES':
        return False
    observations = [binding(row) for row in rows]
    return bool(rows and all(observations) and scope.get('id') and scope.get('captured_at') and scope.get('build')
                and scope.get('repository') == report.get('test_repository')
                and scope.get('observations') == observations and scope.get('completeness') == 'BOUNDED_SCAN_COMPLETE'
                and len({item['capture_id'] for item in observations}) == len(rows)
                and all(row['capture'].get('completeness') == 'BOUNDED_SCAN_COMPLETE' for row in rows))


def label(report):
    scope = report.get('capture')
    if not isinstance(scope, dict):
        return {'scope': 'LEGACY_JOB_BINDINGS', 'capture_id': None}
    return {'scope': scope['scope'], 'capture_id': scope['id'], 'build': scope['build'],
            'revisions_by_scenario': {row['scenario']: {key: row['capture'].get(key)
                                      for key in ('source_sha', 'base_sha', 'head_sha')} for row in report['cases']}}
