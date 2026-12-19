"""Live positions from scheduling owners; never reconstruct a global FIFO from history."""
import hashlib
import json


def observation(position, scope, resource, revision, now, lane=None):
    return dict(position=position, scope=scope, resource_id=resource, lane=lane,
                revision=str(revision), observed_at=now)


def revision(resource, identifiers):
    return resource + ':' + hashlib.sha256(json.dumps(list(identifiers), separators=(',', ':')).encode()).hexdigest()[:24]


def engineering_due(db, now, *, exclude_branches=(), limit=2):
    """The supervisor and catalog share precisely the same eligibility predicate and ordering."""
    from v14.workspace_board import MAINTENANCE_ACTIONS
    placeholders = ','.join('?' for _ in MAINTENANCE_ACTIONS)
    query = "SELECT id FROM engineering_jobs WHERE lease IS NULL AND next_at<=? AND state NOT IN ('COMPLETED','CANCELLED','FAILED','CANCELLING') AND NOT EXISTS (SELECT 1 FROM engineering_pause_controls WHERE job_id=engineering_jobs.id AND status='PAUSED') AND (state NOT IN ('MERGE_READY','NEEDS_INPUT') OR EXISTS (SELECT 1 FROM engineering_pause_controls WHERE job_id=engineering_jobs.id AND status='REQUESTED') OR EXISTS (SELECT 1 FROM engineering_validation_resources WHERE job_id=engineering_jobs.id AND state!='RETIRED') OR EXISTS (SELECT 1 FROM engineering_workspace_commands WHERE job_id=engineering_jobs.id AND status IN ('QUEUED','RUNNING') AND action IN (" + placeholders + ")))"
    parameters = [now, *sorted(MAINTENANCE_ACTIONS)]
    for repository, branch in sorted(exclude_branches):
        query += " AND NOT (LOWER(json_extract(data, '$.request.repository'))=? AND json_extract(data, '$.request.branch')=?)"
        parameters.extend((repository.lower(), branch))
    query += ' ORDER BY next_at,id'
    if limit is not None:
        query += ' LIMIT ?'
        parameters.append(limit)
    return [row[0] for row in db.execute(query, parameters)]


def catalog_observations(runtime, engineering, now):
    """Take physical-owner snapshots outside the journal read lock to avoid lock inversion."""
    result = {}
    service = getattr(runtime, 'gateway_service', None)
    if callable(getattr(service, 'queue_observations', None)):
        result.update({('generation', key): value for key, value in service.queue_observations(now).items()})
    if callable(getattr(engineering, 'queue_observations', None)):
        result.update({('engineering', key): value for key, value in engineering.queue_observations(now).items()})
    scheduler = getattr(runtime, 'selected_model_scheduler', None)
    if callable(getattr(scheduler, 'queue_observations', None)):
        result.update(scheduler.queue_observations(now))
    return result
