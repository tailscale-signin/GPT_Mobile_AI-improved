"""Route a signed notification to CI polling. Only a fresh inspection can advance a job."""
import re


# A worker may be between a GitHub read and its durable checkpoint. This one
# bit of scheduler state is outside the job payload and the worker's lease.
# An interrupted worker leaves it due for the normal restart recovery path.
DURING_INSPECTION = -1.0


def _number(pull):
    number = pull.get('number') if isinstance(pull, dict) else None
    if type(number) is not int or not 0 < number < 2**63:
        raise ValueError('Missing webhook pull request identity')
    return number


def _sha(value):
    if not isinstance(value, str) or not re.fullmatch('[a-f0-9]{40}', value):
        raise ValueError('Invalid webhook commit identity')
    return value


def _selection(payload):
    """Return exact scope constraints, or ignore events unrelated to completion."""
    selectors = [key for key in ('check_run', 'check_suite', 'workflow_run', 'pull_request') if key in payload]
    if len(selectors) > 1:
        raise ValueError('Ambiguous webhook subject')
    key = selectors[0] if selectors else None
    if key == 'pull_request':
        pull = payload[key]
        number = _number(pull)
        head = pull.get('head', {})
        if not isinstance(head, dict):
            raise ValueError('Invalid webhook pull request head')
        heads = [_sha(head['sha'])] if 'sha' in head else []
        if payload.get('action') == 'synchronize' and 'before' in payload:
            heads.append(_sha(payload['before']))
        return [number], heads, None
    if key:
        record = payload[key]
        if not isinstance(record, dict):
            raise ValueError('Invalid webhook check identity')
        head = _sha(record.get('head_sha'))
        if payload.get('action') != 'completed' or record.get('status', 'completed') != 'completed':
            return None
        pulls = record.get('pull_requests', [])
        if not isinstance(pulls, list) or len(pulls) > 100:
            raise ValueError('Invalid webhook pull request selection')
        return sorted({_number(pull) for pull in pulls}), [head], None
    if 'sha' in payload and payload.get('state') in ('success', 'failure', 'error'):
        return [], [_sha(payload['sha'])], None
    ref = payload.get('ref')
    if isinstance(ref, str) and ref.startswith('refs/heads/') and ref[11:]:
        return [], [_sha(payload.get('before')), _sha(payload.get('after'))], ref[11:]
    return None


def schedule(db, principal, payload, now):
    repository = payload.get('repository')
    name = repository.get('full_name') if isinstance(repository, dict) else None
    if not isinstance(name, str) or not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', name):
        raise ValueError('Missing webhook repository identity')
    selection = _selection(payload)
    if selection is None:
        return
    numbers, heads, branch = selection
    query = ("UPDATE engineering_jobs SET next_at=CASE WHEN lease IS NULL THEN ? ELSE ? END "
             "WHERE principal=? AND state='CI' AND (lease IS NOT NULL OR next_at>?) "
             "AND json_extract(data,'$.provider_wait') IS NULL "
             "AND LOWER(json_extract(data,'$.request.repository'))=? "
             "AND NOT EXISTS (SELECT 1 FROM engineering_pause_controls "
             "WHERE job_id=engineering_jobs.id AND status IN ('REQUESTED','PAUSED'))")
    params = [now, DURING_INSPECTION, principal, now, name.lower()]
    for field, values in [('pr', numbers), ('head_sha', heads)]:
        if values:
            query += f" AND json_extract(data,'$.data.{field}') IN (" + ','.join('?' for _ in values) + ')'
            params.extend(values)
    if branch:
        query += " AND json_extract(data,'$.request.branch')=?"
        params.append(branch)
    db.execute(query, params)


def during_inspection(db, job, lease):
    return db.execute('SELECT 1 FROM engineering_jobs WHERE id=? AND revision=? AND lease=? AND next_at=?',
                      (job['id'], job['revision'], lease, DURING_INSPECTION)).fetchone() is not None
