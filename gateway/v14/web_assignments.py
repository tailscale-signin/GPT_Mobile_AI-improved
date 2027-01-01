"""Logical Ultra acquisition assignments on the existing crawler's shared debt.

These are network workers, not extra model instances. The lead retains one
evidence archive, deadline, authority callback and physical/cost ledger.
"""
from concurrent.futures import ThreadPoolExecutor, as_completed
from contextvars import copy_context
import hashlib
import re
import time

from v14.web_crawl_policy import CrawlControl, WebError, crawl_identity


def plan(query, control):
    job, filters = control.job, control.web_filters
    # Preserve reviewed terms exactly, and avoid a roster for a simple lookup.
    if (control.level != 'ultra' or 'queryOverride' in filters or job.get('maxWorkers', 1) < 2
            or job['maxPages'] < 3 or job['maxPhysicalRequests'] - job['physicalRequests'] < 8
            or len(query.split()) < 6
            or not re.search(r'(?i)\b(compare|comparison|trade.?offs?|evaluate|alternatives|evidence|advantages|limitations)\b|[;\n]', query)):
        return [('discovery', query)]
    roles = [('primary', query + ' primary sources original evidence'),
             ('independent', query + ' independent evaluation'),
             ('counterevidence', query + ' limitations correction contrary evidence')]
    facets = [part.strip() for part in re.split(r'[;\n]', query) if len(part.strip()) >= 12]
    if len(facets) > 1 and job['maxPages'] >= 8 and job.get('maxWorkers', 1) >= 4:
        roles.append(('topic', facets[-1]))
    return [(role, text[:4096]) for role, text in roles]


class AssignmentControl(CrawlControl):
    """A lease narrows its parent's allowance; it never receives fresh root debt."""
    def __init__(self, parent, row, seconds):
        self.parent, self.row = parent, row
        self.deadline = min(parent.deadline, time.monotonic() + seconds)
        self.max_sources = max(1, min(parent.max_sources, row['sourceAllowance']))

    def __getattr__(self, name):
        return getattr(self.parent, name)

    def __call__(self):
        return self.parent() or self.parent.pause.is_set() or time.monotonic() >= self.deadline

    def reserve(self):
        with self.parent.mutex:
            if self():
                raise WebError('CANCELLED')
            if self.row['physicalRequests'] >= self.row['requestAllowance']:
                raise WebError('PHYSICAL_BUDGET_EXHAUSTED')
            self.parent.reserve()
            self.row['physicalRequests'] += 1
            self.parent.checkpoint()


def discover(search, query, control):
    assignments = plan(query, control)
    if len(assignments) == 1:
        return search(query, control)
    job = control.job
    available = job['maxPhysicalRequests'] - job['physicalRequests']
    # Reserve transport room for acquired pages and their robots checks first.
    share = max(1, min(6, (available - min(job['maxPages'] * 2, available // 2)) // len(assignments)))
    seconds = min(30, max(.01, (control.deadline - time.monotonic()) / 3))
    rows = []
    for role, terms in assignments:
        ident = hashlib.sha256((job['jobId'] + '\0' + role + '\0' + terms).encode()).hexdigest()
        rows.append(dict(id=ident, role=role, state='queued', requestAllowance=share,
                         sourceAllowance=max(1, control.max_sources // len(assignments)),
                         physicalRequests=0, sourcesFound=0, sourcesRead=0, evidenceIds=[]))
    with control.mutex:
        job['assignments'] = rows
        control.checkpoint()

    def work(row, terms):
        child = AssignmentControl(control, row, seconds)
        with control.mutex:
            if child():
                row['state'] = 'cancelled'
                control.checkpoint()
                return []
            row['state'] = 'searching'
            control.checkpoint()
        started = time.monotonic()
        try:
            found = search(terms, child)
            with control.mutex:
                row['sourcesFound'] = len({crawl_identity(r.get('url')) for r in found
                                           if isinstance(r, dict) and crawl_identity(r.get('url'))})
                row['state'] = 'reading' if row['sourcesFound'] else 'unresolved'
            return [dict(r, assignmentIds=[row['id']]) for r in found if isinstance(r, dict)]
        except WebError as error:
            with control.mutex:
                if error.code == 'SEARCH_BINDING_CHANGED':
                    control.cancel.set()
                row['state'] = 'cancelled' if control() else 'unresolved'
                row['errorCode'] = error.code
            return []
        finally:
            with control.mutex:
                row['elapsedMillis'] = max(0, int((time.monotonic() - started) * 1000))
                control.checkpoint()

    found = {}
    with ThreadPoolExecutor(max_workers=min(4, job.get('maxWorkers', 4)), thread_name_prefix='gateway-web-assignment') as pool:
        futures = [pool.submit(copy_context().run, work, row, terms) for row, (_, terms) in zip(rows, assignments)]
        for future in as_completed(futures):
            for candidate in future.result():
                identity = crawl_identity(candidate.get('url'))
                if not identity:
                    continue
                if identity not in found and len(found) < 500:
                    found[identity] = candidate
                elif identity in found:
                    saved = found[identity]
                    for field in ('assignmentIds', 'foundBy'):
                        saved[field] = list(dict.fromkeys(saved.get(field, []) + candidate.get(field, [])))[:8]
                    saved.setdefault('providerRanks', {}).update(candidate.get('providerRanks') or {})
    # Completion order must not starve a slower primary assignment of its page share.
    first, rest, represented = [], [], set()
    for row in rows:
        match = next((url for url, item in found.items() if row['id'] in item.get('assignmentIds', []) and url not in represented), None)
        if match:
            represented.add(match)
            first.append(found[match])
    rest = [item for url, item in found.items() if url not in represented]
    return first + rest


def finish(job, cancelled=False):
    for row in job.get('assignments', []):
        if row['state'] in {'queued', 'searching'}:
            row['state'] = 'cancelled' if cancelled else 'unresolved'
            row.setdefault('errorCode', 'OUTCOME_UNKNOWN')
        elif row['state'] == 'reading':
            row['state'] = 'evidence_acquired' if row['sourcesRead'] else 'cancelled' if cancelled else 'unresolved'
