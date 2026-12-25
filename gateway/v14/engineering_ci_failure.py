"""Revision- and attempt-scoped evidence for failed GitHub Actions checks."""
from datetime import datetime, timezone
import hashlib
import math
import re
import time
from urllib.parse import quote, urlsplit

import requests
from v14.batch import is_rate_limit_response
from v14.engineering_secret_scan import model_projection
from v14.github_api_governor import GitHubApiGovernor


FAILED = {'failure', 'timed_out', 'action_required', 'startup_failure', 'cancelled'}


def readable(value):
    """Log text without the Gateway's own sign-ins. The build's other output stays exact."""
    return model_projection(value, credential_mask='[redacted]')


def log_excerpt(value):
    return readable(value)[-12000:]


# Only diagnostic lines with an explicit source or infrastructure signal share
# a failure group. An arbitrary log line never determines repository policy.
SOURCE_ERROR = re.compile(r'(?<![^\s:])(?:[^\s:]+\.(?:kt|kts|java|py|tsx?|jsx?|c|cc|cpp|h|rs|go))(?::|\()[0-9]+.*?(?:error:|unresolved reference|assertionerror)', re.I)
RUNNER_ERROR = re.compile(r'no space left on device|lost communication with the server|the hosted runner .*lost|unable to resolve host|could not resolve host|connection reset by peer', re.I)


# A missing package is a dependency observation. The line alone cannot distinguish
# unavailable package indexes, a misspelled name or a repository configuration error.
PACKAGE_ERROR = re.compile(r'^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?(?:##\[error\])?'
                           r'(?P<signal>E: Unable to locate package [a-z0-9][a-z0-9.+-]*(?::[a-z0-9-]+)?)\s*$', re.I)


# The lockfile audit emits one package/version/advisory tuple per finding.
# Limit evidence to a complete public identifier line, never shell commands or surrounding data.
LOCK_AUDIT_ADVISORY = re.compile(
    r'^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?'
    r'(?P<signal>(?:npm|PyPI|Maven) (?:@[A-Za-z0-9_.-]{1,60}/)?[A-Za-z0-9][A-Za-z0-9_.:+-]{0,127} '
    r'[0-9][A-Za-z0-9_.+-]{0,62} — (?:GHSA-[a-z0-9]{4}-[a-z0-9]{4}-[a-z0-9]{4}|CVE-[0-9]{4}-[0-9]{4,12}|PYSEC-[0-9]{4}-[0-9]{1,12}))\s*$')


# unittest includes the complete case identity before optional subtest values.
# Keep the identity as an observation and omit the values and traceback.
UNITTEST_ERROR = re.compile(r'^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?(?:##\[error\])?'
                            r'(?P<signal>(?:FAIL|ERROR): (?P<method>test[A-Za-z0-9_]*) '
                            r'\((?:[A-Za-z_][A-Za-z0-9_]*\.)+(?P=method)\))(?=\s*(?:\(|$))')


def evidence_unavailable(error):
    response = error.response
    return response is not None and response.status_code in {403, 404, 410} and not is_rate_limit_response(
        response.status_code, {key.lower(): value for key, value in response.headers.items()})


# Retain only the observed test identity, never Gradle parameter values.
GRADLE_ERROR = re.compile(r'^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?(?:##\[error\])?'
                          r'(?P<case>[A-Za-z_$][\w.$]{0,240} > [A-Za-z_$][\w$]{0,120})'
                          r'(?:\[[^\r\n]{0,512}\])? FAILED\s*$')
ANSI_STYLE = re.compile(r'\x1b\[[0-9;]{0,40}m')
KOTLIN_ERROR = re.compile(r'^(?:\d{4}-\d{2}-\d{2}T[0-9:.]+Z\s+)?(?:##\[error\])?e: '
                          r'(?:file://)?(?P<position>[A-Za-z0-9_.+@/-]{1,512}\.kts?:[1-9]\d{0,8}:[1-9]\d{0,8})'
                          r':?\s+(?P<message>\S.*)$')


def diagnostic_signal(item):
    for line in item.get('excerpt', '').splitlines():
        line = ANSI_STYLE.sub('', line)
        gradle = GRADLE_ERROR.match(line)
        if gradle:
            return {'category': 'test', 'evidence_line': gradle['case'] + ' FAILED'}
        kotlin = KOTLIN_ERROR.match(line)
        if kotlin:
            line = kotlin['position'] + ': error: ' + kotlin['message']
        test_case = UNITTEST_ERROR.match(line)
        if test_case:
            evidence = test_case.group('signal')
            # The same test can fail for different reasons. Its identity alone
            # is not sufficient to group failures across runs.
            if len(evidence) <= 400:
                return {'category': 'test', 'evidence_line': evidence}
            continue
        for category, pattern in (('source', SOURCE_ERROR), ('infrastructure', RUNNER_ERROR), ('dependency', PACKAGE_ERROR), ('dependency', LOCK_AUDIT_ADVISORY)):
            match = pattern.search(line)
            if match:
                start = match.start('signal') if category == 'dependency' else match.start()
                evidence = line[start:][:400]
                signature = match.group() if category == 'infrastructure' else evidence
                digest = hashlib.sha256((category + '\n' + signature.casefold()).encode()).hexdigest()
                return {'category': category, 'fingerprint': digest, 'evidence_line': evidence}
    return {'category': 'unclassified'}


class LogBudgetExceeded(ValueError):
    pass


def read_log(chunks):
    """Keep the first actionable diagnostic and the build tail within one evidence allowance."""
    maximum = 12000
    line = bytearray()
    tail = bytearray()
    consumed = 0
    first = None

    def observed():
        # Avoid scanning arbitrarily long single-line compiler or tool output.
        text = readable(line.decode('utf-8', 'replace'))
        return diagnostic_signal({'excerpt': text}).get('evidence_line')

    for chunk in chunks:
        consumed += len(chunk)
        if consumed > 32 * 1024 * 1024:
            raise LogBudgetExceeded('CI log exceeds the bounded download budget')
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
    if not first or diagnostic_signal({'excerpt': excerpt}).get('evidence_line') == first:
        return excerpt
    prefix = first + '\n[intervening CI output omitted]\n'
    return prefix + excerpt[-(maximum-len(prefix)):]


def equivalent_failures(items):
    groups = {}
    for row in items:
        signal = row.get('diagnosis') or {}
        key = signal.get('fingerprint')
        if key and signal.get('category') in {'source', 'infrastructure', 'dependency'}:
            group = groups.setdefault(key, {'fingerprint': key, 'category': signal['category'], 'jobs': []})
            group['jobs'].append({name: row.get(name) for name in ('head_sha', 'run_id', 'attempt', 'job_id', 'step_number')})
    return [group for group in groups.values() if len({job['run_id'] for job in group['jobs']}) > 1]


def linked_jobs(repository, checks, *, host='github.com'):
    linked = {}
    for check in checks:
        url = check.get('detailsUrl')
        if not isinstance(url, str):
            continue
        target = urlsplit(url)
        if target.scheme != 'https' or target.netloc != host:
            continue
        match = re.fullmatch('/' + re.escape(repository) + r'/actions/runs/([1-9][0-9]*)/job/([1-9][0-9]*)/?', target.path, re.I)
        if match:
            linked.setdefault(int(match[1]), set()).add(int(match[2]))
    return linked


def collect(backend, job, checks):
    root = backend.root(job)
    request, head = job['request'], job['data']['head_sha']
    from v14.github_origins import GitHubOrigins
    linked = linked_jobs(request['repository'], checks, host=GitHubOrigins.from_endpoint(request.get('github_host')).host)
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
        entries = backend.paged(path, 'jobs', job)
        candidates.extend(attempt_failures(entries, run, head, linked.get(run['id'])))
    return diagnose_jobs(candidates, lambda job_id: backend.api(f'{root}/actions/jobs/{job_id}/logs', job=job, text=True))


def attempt_failures(entries, run, head, linked=None, *, require_identity=False):
    candidates = []
    for entry in entries:
        if (not isinstance(entry, dict) or entry.get('run_id') != run['id'] or entry.get('head_sha') != head
                or entry.get('run_attempt', run['run_attempt']) != run['run_attempt'] or type(entry.get('id')) is not int):
            if require_identity:
                raise AttemptMismatch('Job inventory does not match the selected attempt')
            continue
        if entry.get('id', 0) <= 0 or type(entry.get('run_id')) is not int or type(entry.get('run_attempt', run['run_attempt'])) is not int:
            if require_identity:
                raise AttemptMismatch('Job inventory has an invalid attempt or job identifier')
            continue
        if entry.get('conclusion') not in FAILED or (linked is not None and entry['id'] not in linked):
            continue
        steps = [step for step in entry.get('steps', []) if step.get('conclusion') in FAILED and type(step.get('number')) is int]
        first = min(steps, key=lambda step: (step['conclusion'] == 'cancelled', step['number'])) if steps else {}
        candidates.append({'head_sha': head, 'run_id': run['id'], 'attempt': run['run_attempt'],
                           'job_id': entry['id'], 'name': entry['name'], 'conclusion': entry['conclusion'],
                           'step_number': first.get('number'), 'step_name': first.get('name'),
                           'failure_time': first.get('completed_at') or entry.get('completed_at')})
    return candidates


def failure_order(row):
    # Compare instants, not the lexical order of provider offsets. A missing
    # completion time cannot establish precedence over a timed observation.
    try:
        observed = datetime.fromisoformat(row['failure_time'])
        if observed.tzinfo is None:
            raise ValueError
        observed = observed.astimezone(timezone.utc)
    except (KeyError, TypeError, ValueError, OverflowError):
        observed = datetime.max.replace(tzinfo=timezone.utc)
    return row.get('conclusion') == 'cancelled', observed, row['job_id']


def repair_focus(rows, head):
    """Select a lead only from the actual observed attempt. No free-form log instructions."""
    if not isinstance(head, str) or not re.fullmatch('[a-f0-9]{40}', head):
        return None
    actions = {'source': 'VERIFY_REPORTED_SOURCE', 'test': 'REPRODUCE_FAILING_TEST',
               'dependency': 'CHECK_DEPENDENCY_INPUTS', 'infrastructure': 'CHECK_RUNNER_HEALTH'}
    eligible = [row for row in rows if isinstance(row, dict) and row.get('head_sha') == head
                and row.get('conclusion') in FAILED - {'cancelled'}
                and all(type(row.get(field)) is int and row[field] > 0 for field in ('run_id', 'attempt', 'job_id'))]
    for row in sorted(eligible, key=failure_order):
        signal = diagnostic_signal(row)
        category = signal['category']
        if category not in actions or signal != row.get('diagnosis'):
            continue
        focus = {key: row.get(key) for key in ('head_sha', 'run_id', 'attempt', 'job_id', 'step_number')}
        focus.update(category=category, action=actions[category], scope='OBSERVED_FAILURE_LOGS',
                     authorizes_mutation=False, requires_ci_recheck=True)
        if category == 'source':
            match = RELATIVE_LOCATION.match(signal['evidence_line'])
            if match and not any(part in {'', '.', '..', '.git'} for part in match['path'].lower().split('/')):
                focus.update(path=match['path'], line=int(match['line']))
        return focus
    return None


def verified_repair_focus(job, files):
    """Cross-check failed check, original job and current verified READ bytes."""
    data = job['data']
    ci, receipt = data.get('ci') or {}, data.get('ci_repair_observation') or {}
    head = data.get('head_sha')
    if (not receipt or receipt.get('job_id') != job['id'] or receipt.get('failed_head') != head
            or ci.get('head_sha') != head or ci.get('checks_failed') is not True
            or type(data.get('pr')) is not int or data['pr'] <= 0 or receipt.get('pr') != data['pr']
            or ci.get('pr') != data['pr'] or not ci.get('failure_fingerprint')
            or receipt.get('failure_fingerprint') != ci['failure_fingerprint']):
        return None
    focus = repair_focus(ci.get('failure_logs') or [], head)
    if not focus or focus['category'] != 'source' or 'path' not in focus:
        return None
    # Logs may only name a file already selected and verified by normal READ.
    file = files.get(focus['path']) or {}
    content = file.get('content')
    if not isinstance(content, str) or file.get('read_head_sha') != head:
        return None
    raw = content.encode('utf-8')
    blob = hashlib.sha1(b'blob %d\0' % len(raw) + raw).hexdigest()
    if (blob != file.get('sha') or focus['line'] > raw.count(b'\n') + int(bool(raw) and not raw.endswith(b'\n'))):
        return None
    return dict(focus, action='INSPECT_VERIFIED_FAILURE_LOCATION', blob_sha=blob)


def diagnose_jobs(candidates, read_log_for_job):
    candidates.sort(key=failure_order)
    selected = candidates[:5]
    for item in selected:
        try:
            item['excerpt'] = log_excerpt(read_log_for_job(item['job_id']))
        except LogBudgetExceeded:
            item.update(log_available=False, log_status='SIZE_LIMIT_EXCEEDED')
        except requests.HTTPError as error:
            if not evidence_unavailable(error):
                raise
            item['log_http_status'] = error.response.status_code
            item['log_available'] = False
        item['diagnosis'] = diagnostic_signal(item)
    return selected


# The log's filename and column are observations. Only a matching GitHub blob
# and a line that exists in its bytes qualify the location as verified.
RELATIVE_LOCATION = re.compile(r'^(?P<path>[A-Za-z0-9_.+@/-]{1,512}):(?P<line>[1-9][0-9]{0,8})(?::(?P<column>[1-9][0-9]{0,8}))?:')


def source_file_facts(reader, root, head, path):
    from v14.repository_providers import decoded_file, MAX_BYTES
    try:
        item = reader.api(f'{root}/contents/{quote(path)}?ref={head}')
    except requests.HTTPError as error:
        response = error.response
        if response is not None:
            delay = GitHubApiGovernor.retry_delay(response.status_code, response.headers, time.time())
            if delay is not None:
                return {'reason': 'SOURCE_RATE_LIMITED', 'retry_after_seconds': math.ceil(delay)}
            if evidence_unavailable(error) or response.status_code == 401:
                return {'reason': 'SOURCE_UNAVAILABLE'}
            if 500 <= response.status_code < 600:
                return {'reason': 'SOURCE_SERVICE_UNAVAILABLE'}
        raise
    except (requests.ConnectionError, requests.Timeout, TimeoutError):
        return {'reason': 'SOURCE_SERVICE_UNAVAILABLE'}
    if (not isinstance(item, dict) or item.get('type') != 'file' or item.get('target') or item.get('submodule_git_url')
            or type(item.get('size')) is not int or item['size'] > MAX_BYTES):
        return {'reason': 'SOURCE_UNAVAILABLE'}
    try:
        raw = decoded_file(item, path, 'path', 'sha')
        raw.decode('utf-8')
    except ValueError:
        return {'reason': 'SOURCE_CONTENT_UNVERIFIED'}
    if b'\x00' in raw:
        return {'reason': 'SOURCE_CONTENT_UNVERIFIED'}
    return {'blob_sha': item['sha'], 'line_count': raw.count(b'\n') + int(bool(raw) and not raw.endswith(b'\n'))}


def source_location(reader, root, head, diagnosis, files):
    from v14.code_graph.extract import permitted
    if diagnosis.get('category') != 'source':
        return None
    match = RELATIVE_LOCATION.match(diagnosis.get('evidence_line', ''))
    if not match:
        return None
    path = match['path']
    if not permitted(path) or any(part in {'', '.', '..'} or part.casefold() == '.git' for part in path.split('/')):
        return None
    line = int(match['line'])
    result = {'path': path, 'line': line, 'commit_sha': head, 'status': 'UNVERIFIED'}
    if match['column']:
        result['reported_column'] = int(match['column'])
    if path not in files:
        prior_wait = next((facts for facts in files.values() if facts.get('reason') == 'SOURCE_RATE_LIMITED'), None)
        files[path] = prior_wait or source_file_facts(reader, root, head, path)
    facts = files[path]
    if 'reason' in facts:
        return dict(result, **facts)
    if line > facts['line_count']:
        return dict(result, reason='SOURCE_LINE_UNVERIFIED')
    return dict(result, status='VERIFIED', blob_sha=facts['blob_sha'])


class InvalidAttemptSelection(ValueError):
    pass


class AttemptMismatch(ValueError):
    pass


def diagnose_attempt(reader, selection):
    if (set(selection) - {'verify_source'} != {'repository', 'head_sha', 'run_id', 'attempt'}
            or type(selection.get('verify_source', False)) is not bool):
        raise InvalidAttemptSelection('Select an exact repository, revision, run and attempt')
    repo, head, run_id, attempt = (selection[k] for k in ('repository', 'head_sha', 'run_id', 'attempt'))
    if (not isinstance(repo, str) or not re.fullmatch(r'[A-Za-z0-9-]{1,39}/[A-Za-z0-9_.-]{1,100}', repo)
            or repo.split('/')[1] in {'.', '..'} or not isinstance(head, str) or not re.fullmatch(r'[a-f0-9]{40}', head)
            or any(type(n) is not int or not 1 <= n < 2**63 for n in (run_id, attempt))):
        raise InvalidAttemptSelection('Invalid CI attempt selection')
    root = '/repos/' + repo
    path = f'{root}/actions/runs/{run_id}/attempts/{attempt}'
    run = reader.api(path)
    if (run.get('id') != run_id or run.get('run_attempt') != attempt or run.get('head_sha') != head
            or str((run.get('repository') or {}).get('full_name', '')).lower() != repo.lower()):
        raise AttemptMismatch('Run identity or revision differs from the request')
    report = dict(selection, schema_version=1, status=run.get('status'), conclusion=run.get('conclusion'),
                  failure_jobs=[], failed_job_count=None, job_inventory_observed=False)
    if run.get('status') != 'completed':
        return report
    # A successful workflow can contain tolerated failed jobs. Only the exact
    # attempt's job inventory establishes how many jobs actually failed.
    candidates = attempt_failures(reader.paged(path + '/jobs', 'jobs'), run, head, require_identity=True)
    selected = diagnose_jobs(candidates, lambda job_id: reader.api(f'{root}/actions/jobs/{job_id}/logs', text=True))
    report['first_actionable_failure'] = repair_focus(selected, head)
    report['log_inventory_complete'] = (len(candidates) == len(selected)
                                        and all(row.get('log_available', True) for row in selected))
    files = {}  # One revision per request; keep only file identities, line counts and failures.
    for row in selected:
        # Expose the bounded diagnostic and step identity, never a raw log tail.
        row.pop('excerpt', None)
        if selection.get('verify_source'):
            location = source_location(reader, root, head, row['diagnosis'], files)
            if location is not None:
                row['source_location'] = location
        for field in ('name', 'step_name'):
            if isinstance(row[field], str):
                row[field] = log_excerpt(row[field])[:256]
    report.update(job_inventory_observed=True, failure_jobs=selected, failed_job_count=len(candidates), omitted_failed_jobs=len(candidates) - len(selected))
    return report
