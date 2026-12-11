"""Revision- and attempt-scoped evidence for failed GitHub Actions checks."""
import hashlib
import re
from urllib.parse import urlsplit

import requests
from v14.batch import is_rate_limit_response


FAILED = {'failure', 'timed_out', 'action_required', 'startup_failure', 'cancelled'}
CREDENTIAL = re.compile(r'(?:gh[pousr]_[A-Za-z0-9_]+|github_pat_[A-Za-z0-9_]+|Bearer\s+\S+)', re.I)


def log_excerpt(value):
    return CREDENTIAL.sub('[redacted]', value)[-12000:]


# Only diagnostic lines with an explicit source or infrastructure signal share
# a failure group. An arbitrary log line never determines repository policy.
SOURCE_ERROR = re.compile(r'(?<![^\s:])(?:[^\s:]+\.(?:kt|kts|java|py|tsx?|jsx?|c|cc|cpp|h|rs|go))(?::|\()[0-9]+.*?(?:error:|unresolved reference|assertionerror)', re.I)
RUNNER_ERROR = re.compile(r'no space left on device|lost communication with the server|the hosted runner .*lost|unable to resolve host|could not resolve host|connection reset by peer', re.I)


def evidence_unavailable(error):
    response = error.response
    return response is not None and response.status_code in {403, 404, 410} and not is_rate_limit_response(
        response.status_code, {key.lower(): value for key, value in response.headers.items()})


def diagnostic_signal(item):
    for line in item.get('excerpt', '').splitlines():
        for category, pattern in (('source', SOURCE_ERROR), ('infrastructure', RUNNER_ERROR)):
            match = pattern.search(line)
            if match:
                evidence = line[match.start():][:400]
                signature = evidence if category == 'source' else match.group()
                digest = hashlib.sha256((category + '\n' + signature.casefold()).encode()).hexdigest()
                return {'category': category, 'fingerprint': digest, 'evidence_line': evidence}
    return {'category': 'unclassified'}


def read_log(chunks):
    """Keep the first actionable diagnostic and the build tail within one evidence allowance."""
    maximum = 12000
    line = bytearray()
    tail = bytearray()
    consumed = 0
    first = None

    def observed():
        # Avoid scanning arbitrarily long single-line compiler or tool output.
        text = CREDENTIAL.sub('[redacted]', line.decode('utf-8', 'replace'))
        return diagnostic_signal({'excerpt': text}).get('evidence_line')

    for chunk in chunks:
        consumed += len(chunk)
        if consumed > 32 * 1024 * 1024:
            raise ValueError('CI log exceeds the bounded download budget')
        tail.extend(chunk)
        del tail[:-4 * maximum]
        if first is None:
            for index, part in enumerate(chunk.split(b'\n')):
                if index:
                    first = observed()
                    line.clear()
                    if first:
                        break
                line.extend(part[:8192-len(line)])
    first = first or observed()
    excerpt = log_excerpt(tail.decode('utf-8', 'replace'))
    if not first or first in excerpt:
        return excerpt
    prefix = first + '\n[intervening CI output omitted]\n'
    return prefix + excerpt[-(maximum-len(prefix)):]


def equivalent_failures(items):
    groups = {}
    for row in items:
        signal = row.get('diagnosis') or {}
        key = signal.get('fingerprint')
        if key and signal.get('category') in {'source', 'infrastructure'}:
            group = groups.setdefault(key, {'fingerprint': key, 'category': signal['category'], 'jobs': []})
            group['jobs'].append({name: row.get(name) for name in ('head_sha', 'run_id', 'attempt', 'job_id', 'step_number')})
    return [group for group in groups.values() if len({job['run_id'] for job in group['jobs']}) > 1]


def linked_jobs(repository, checks):
    linked = {}
    for check in checks:
        url = check.get('detailsUrl')
        if not isinstance(url, str):
            continue
        target = urlsplit(url)
        if target.scheme != 'https' or target.netloc != 'github.com':
            continue
        match = re.fullmatch('/' + re.escape(repository) + r'/actions/runs/([1-9][0-9]*)/job/([1-9][0-9]*)/?', target.path, re.I)
        if match:
            linked.setdefault(int(match[1]), set()).add(int(match[2]))
    return linked


def collect(backend, job, checks):
    root = backend.root(job)
    request, head = job['request'], job['data']['head_sha']
    linked = linked_jobs(request['repository'], checks)
    if linked:
        runs = [backend.api(root + '/actions/runs/' + str(run_id), job=job) for run_id in sorted(linked)[:5]]
    else:
        runs = backend.paged(root + '/actions/runs?head_sha=' + head, 'workflow_runs', job)
    latest = {}
    for run in runs:
        if (run.get('head_sha') != head or run.get('head_branch') != request['branch']
                or type(run.get('id')) is not int or type(run.get('run_attempt')) is not int or run['run_attempt'] < 1
                or linked and run['id'] not in linked):
            continue
        # Independently dispatched workflows can have different inputs. Push
        # and pull-request reruns of one workflow can supersede an old failure.
        group = (run.get('workflow_id') or run['id'], run.get('event'))
        if linked or run.get('event') not in {'push', 'pull_request'}:
            group = (run['id'],)
        previous = latest.get(group)
        if previous is None or (run['id'], run['run_attempt']) > (previous['id'], previous['run_attempt']):
            latest[group] = run
    candidates = []
    for run in latest.values():
        if run.get('status') != 'completed' or run.get('conclusion') not in FAILED:
            continue
        path = f"{root}/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs"
        for entry in backend.paged(path, 'jobs', job):
            if (entry.get('run_id') != run['id'] or entry.get('head_sha') != head or entry.get('conclusion') not in FAILED
                    or entry.get('run_attempt', run['run_attempt']) != run['run_attempt'] or type(entry.get('id')) is not int
                    or linked and entry['id'] not in linked[run['id']]):
                continue
            steps = [step for step in entry.get('steps', []) if step.get('conclusion') in FAILED and type(step.get('number')) is int]
            first = min(steps, key=lambda step: step['number']) if steps else {}
            candidates.append({'head_sha': head, 'run_id': run['id'], 'attempt': run['run_attempt'],
                               'job_id': entry['id'], 'name': entry['name'], 'conclusion': entry['conclusion'],
                               'step_number': first.get('number'), 'step_name': first.get('name'),
                               'failure_time': first.get('completed_at') or entry.get('completed_at')})
    candidates.sort(key=lambda item: (item['conclusion'] == 'cancelled', item['failure_time'] or '~', item['job_id']))
    for item in candidates[:5]:
        try:
            item['excerpt'] = log_excerpt(backend.api(f"{root}/actions/jobs/{item['job_id']}/logs", job=job, text=True))
        except requests.HTTPError as error:
            if not evidence_unavailable(error):
                raise
            item['log_http_status'] = error.response.status_code
            item['log_available'] = False
        item['diagnosis'] = diagnostic_signal(item)
    return candidates[:5]
