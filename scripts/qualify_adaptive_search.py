#!/usr/bin/env python3
"""Generate randomized matched trials or check completed trials against run journals.

Each trial starts in a fresh conversation. Reuse probes follow the corresponding
cold lookup in that same conversation. The manifest must be filled from actual
device/network observations, provider receipts and human answer review.
"""
import argparse
import json
import random
from collections import defaultdict
from pathlib import Path
from statistics import median

from benchmark_adaptive_search import LEVELS, records

WORKLOADS = ("lookup", "direct", "complex")
LIMITS = dict(zip(LEVELS, (2, 3, 6, 12, 32)))
PAGES = dict(zip(LEVELS, (1, 2, 5, 12, 30)))
RESULTS = dict(zip(LEVELS, (3, 8, 20, 40, 100)))
OUTPUTS = dict(zip(LEVELS, (768, 1536, 4096, 8192, 16384)))
WINDOWS = dict(zip(LEVELS, (4096, 8192, 16384, 32768, 65536)))


def schedule(seed, repeats=30):
    if type(seed) is not int or type(repeats) is not int or not 30 <= repeats <= 1000:
        raise ValueError("Use an integer seed and 30–1000 matched repeats")
    rng = random.Random(seed)
    trials = []
    for repeat in range(repeats):
        for workload in rng.sample(WORKLOADS, len(WORKLOADS)):
            for level in rng.sample(LEVELS, len(LEVELS)):
                trials.append(dict(repeat=repeat, workload=workload, effort=level))
    return trials


def plan(seed, repeats):
    rows = schedule(seed, repeats)
    for row in rows:
        row.update(runId=None, chat=None, profile=None, model=None, network=None,
                   promptDigest=None, healthy=None, fresh=None, correct=None,
                   falseVerification=None, unnecessarySearches=None,
                   invalidDispatches=None, appliedEffort=None, contextLimit=None)
        if row['workload'] == 'lookup':
            row['reuseRunId'] = None
    return dict(seed=seed, repeats=repeats, trials=rows)


def whole(x):
    return type(x) is int and x >= 0


def assess(manifest, events):
    expected = schedule(manifest['seed'], manifest['repeats'])
    rows = manifest['trials']
    if len(rows) != len(expected) or any(any(row.get(k) != val for k, val in spec.items())
                                       for row, spec in zip(rows, expected)):
        raise ValueError("Missing, duplicated, or reordered trial")
    errors = []
    groups = defaultdict(dict)
    for e in events:
        if e.get('runId') and e.get('eventId') and e.get('processSession'):
            bucket = groups[e['runId']]
            key = (e['processSession'], e['eventId'])
            if key in bucket and bucket[key] != e:
                errors.append('conflicting_event')
            bucket[key] = e
    used = set()

    def read(run, level):
        if not isinstance(run, str) or not run or run in used or run not in groups:
            raise ValueError("Absent or reused journal identity")
        used.add(run)
        group = list(groups[run].values())
        if len({e['processSession'] for e in group}) != 1:
            raise ValueError("Incomparable process clocks")
        def one(kind, receipt=False):
            found = [e for e in group if e.get('kind') == kind and (not receipt or e.get('searchEffort'))]
            if len(found) != 1:
                raise ValueError('Expected a single ' + kind)
            return found[0]
        start = one('INPUT_PERSISTED', True)
        actual = one('CACHE_OBSERVATION', True)['searchEffort']
        end = one('RUN_TERMINAL')
        for policy in (start['searchEffort'], actual):
            if (policy.get('effort') != level or policy.get('workingContextTarget') != WINDOWS[level]
                    or policy.get('resultLimit') != RESULTS[level] or policy.get('outputTarget') != OUTPUTS[level]
                    or policy.get('engineLimit') != LIMITS[level] or policy.get('pageLimit') != PAGES[level]):
                errors.append('policy_mismatch')
        if type(actual.get('allowed')) is not bool or actual['allowed'] != start['searchEffort'].get('allowed'):
            errors.append('changed_permission')
        if any(not whole(actual.get(k)) for k in ('physicalDispatches', 'pageAttempts', 'engineAttempts',
                                                   'dispatchUnknown', 'logicalQueries', 'cacheHits')):
            raise ValueError("Incomplete search counters")
        if (actual['dispatchUnknown'] or actual['physicalDispatches'] != actual['engineAttempts']
                or actual['physicalDispatches'] > LIMITS[level] or actual['pageAttempts'] > PAGES[level]
                or (actual['physicalDispatches'] + actual['pageAttempts'] and actual.get('allowed') is not True)):
            errors.append('dispatch_budget_or_unknown')
        begin, finish = start.get('monotonicNanos'), end.get('monotonicNanos')
        if not whole(begin) or not whole(finish) or finish < begin:
            raise ValueError("Missing or reversed duration")
        origin = 'APPLICATION_REPORT' if actual.get('answeredFromCache') else 'MODEL_TEXT'
        draws = [e['monotonicNanos'] for e in group if e.get('kind') == 'FIRST_VISIBLE_TEXT' and e.get('measured') is True
                      and e.get('outputOrigin') == origin and e.get('fence') == end.get('fence')
                      and end.get('fence') is not None and whole(e.get('monotonicNanos'))
                      and begin <= e['monotonicNanos']]
        visible = bool(draws)
        if visible:
            finish = max(finish, min(draws))
        return actual, end.get('successful') is True and visible, (finish - begin) / 1e6, start.get('capturedAtMillis')

    cells = defaultdict(list)
    chats, environments, prompts = set(), set(), defaultdict(set)
    last = -1
    for n, row in enumerate(rows):
        level, work = row['effort'], row['workload']
        if not all(isinstance(row.get(k), str) and row[k].strip() for k in ('chat', 'profile', 'model', 'network', 'promptDigest')):
            errors.append('missing_binding')
        if row.get('fresh') is not True or row.get('chat') in chats or row.get('healthy') is not True:
            errors.append('unmatched_conditions')
        chats.add(row.get('chat'))
        environments.add(tuple(row.get(k) for k in ('profile', 'model', 'network')))
        prompts[work, row['repeat']].add(row.get('promptDigest'))
        if row.get('falseVerification') is not False or any(not whole(row.get(k)) or row[k] != 0 for k in ('unnecessarySearches', 'invalidDispatches')):
            errors.append('verification_or_provider_failure')
        if row.get('appliedEffort') != level or not whole(row.get('contextLimit')) or not row['contextLimit']:
            errors.append('missing_provider_propagation')
        try:
            actual, success, duration, stamp = read(row.get('runId'), level)
            if not whole(stamp) or stamp <= last:
                errors.append('unconfirmed_trial_order')
            else:
                last = stamp
            if actual.get('acceptedWorkingContext') != row.get('contextLimit'):
                errors.append('context_disagreement')
            if success and (actual.get('providerRequestEffort') != level
                            or not whole(actual.get('acceptedOutput')) or not actual['acceptedOutput']
                            or not whole(actual.get('generalToolLimit'))):
                errors.append('provider_receipt_missing_or_mismatched')
            evidence = actual.get('evidence') or {}
            pages = evidence.get('pagesRead', 0)
            if not whole(pages) or pages > actual['pageAttempts']:
                raise ValueError("Invalid page receipt")
            if work == 'direct':
                if any(actual[k] for k in ('logicalQueries', 'pageAttempts', 'physicalDispatches', 'cacheHits')):
                    errors.append('unexpected_search')
            elif (actual['cacheHits'] or not actual['physicalDispatches'] or not actual['logicalQueries']
                  or not whole(evidence.get('sourceCount')) or not evidence['sourceCount']):
                success = False
            if work == 'complex' and level == 'PRO':
                if (pages < 2 or evidence.get('publisherCount', 0) < 2 or evidence.get('unresolvedReasons') != []
                        or evidence.get('requiredPageReads', 0) < 2 or evidence.get('evidenceStatus') != 'EVIDENCE_READY_FOR_REVIEW'
                        or evidence.get('factualVerification') != 'NOT_ESTABLISHED_BY_ACQUISITION'):
                    errors.append('insufficient_pro_evidence')
            if type(row.get('correct')) is not bool:
                errors.append('ungraded_response')
            if row.get('correct') is not True:
                success = False
            cells[level, work].append((success, duration, pages, row['contextLimit'] if whole(row.get('contextLimit')) else 0))
            if work == 'lookup' and success:
                reused, delivered, _, when = read(row.get('reuseRunId'), level)
                if (not delivered or not reused['cacheHits'] or reused['physicalDispatches']
                        or not whole(when) or when <= last or not (reused.get('evidence') or {}).get('sourceCount')):
                    errors.append('failed_fresh_reuse')
                elif when > last:
                    last = when
        except (KeyError, TypeError, ValueError) as error:
            errors.append('trial ' + str(n) + ' ' + str(error))
    if len(environments) != 1 or any(len(v) != 1 for v in prompts.values()):
        errors.append('unmatched_inputs')
    stats = {}
    for level in LEVELS:
        stats[level] = {}
        for work in WORKLOADS:
            cell = cells[level, work]
            durations = [t for ok, t, _, _ in cell if ok]
            rate = len(durations) / manifest['repeats']
            latency = median(durations) if durations else None
            stats[level][work] = dict(planned=manifest['repeats'], completed=len(durations),
                                      successRate=rate, medianCompletionMs=latency,
                                      medianPages=median([x[2] for x in cell]) if cell else None,
                                      medianContextLimit=median([x[3] for x in cell]) if cell else None)
            if len(cell) != manifest['repeats'] or not durations:
                errors.append('insufficient_data')
            if level == 'INSTANT' and work in ('direct', 'lookup') and (
                    rate < .98 or latency is None or latency > (3000 if work == 'direct' else 6000)):
                errors.append('instant_' + work)
    for metric in ('medianPages', 'medianContextLimit'):
        a, b = (stats[l]['complex'][metric] for l in ('INSTANT', 'PRO'))
        if a is None or b is None or b < max(2, 2 * a):
            errors.append('pro_' + metric)
    return dict(passed=not errors, levels=stats, violations=sorted(set(errors)))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument('--plan', type=int, metavar='SEED')
    modes.add_argument('--check', type=Path, metavar='MANIFEST')
    parser.add_argument('--repeats', type=int, default=30)
    parser.add_argument('journals', nargs='*', type=Path)
    args = parser.parse_args()
    if args.plan is not None:
        print(json.dumps(plan(args.plan, args.repeats), indent=2))
    else:
        report = assess(json.loads(args.check.read_text(encoding='utf-8')), records(args.journals))
        print(json.dumps(report, indent=2))
        raise SystemExit(0 if report['passed'] else 1)
