#!/usr/bin/env python3
"""Summarize matched five-level chat trials from exported run-journal.jsonl files.

Use one device, profile, and workload per invocation. Durations measure persisted
input to the first observed answer draw in the same process. --check enforces
complete measurements, selected budgets and the five-second simple Instant target.
"""
import argparse
import json
import math
from collections import defaultdict
from pathlib import Path
from statistics import median

LEVELS = ('INSTANT', 'FAST', 'BALANCED', 'DEEP', 'PRO')


def summarize(events):
    runs = defaultdict(dict)
    conflicts = set()
    relevant = set()
    for event in events:
        if event.get('runId') and event.get('processSession') and event.get('eventId'):
            key = (event['runId'], event['processSession'])
            event_id = event['eventId']
            if event.get('kind') in ('INPUT_PERSISTED', 'CACHE_OBSERVATION') and event.get('searchEffort'):
                relevant.add(key)
            bucket = runs[key]
            if event_id in bucket:
                # Canonical JSON preserves type distinctions lost by Python equality.
                if json.dumps(bucket[event_id], sort_keys=True, separators=(',', ':')) != json.dumps(
                        event, sort_keys=True, separators=(',', ':')):
                    conflicts.add(key)
            else:
                bucket[event_id] = event
    samples = {level: [] for level in LEVELS}
    incomplete = 0
    for key, group in runs.items():
        if key in conflicts and key in relevant:
            incomplete += 1
            continue
        rows = list(group.values())
        starts = [r for r in rows if r['kind'] == 'INPUT_PERSISTED' and r.get('searchEffort')]
        ends = [r for r in rows if r['kind'] == 'CACHE_OBSERVATION' and r.get('searchEffort')]
        if not starts and not ends:
            continue
        terminal = [r for r in rows if r['kind'] == 'RUN_TERMINAL']
        if len(terminal) != 1 or terminal[0].get('successful') is not True:
            incomplete += 1
            continue
        cached = len(ends) == 1 and ends[0]['searchEffort'].get('answeredFromCache') is True
        origin = 'APPLICATION_REPORT' if cached else 'MODEL_TEXT'
        draws = [r for r in rows if r['kind'] == 'FIRST_VISIBLE_TEXT' and r.get('measured') is True
                 and r.get('outputOrigin') == origin and r.get('fence') == terminal[0].get('fence')
                 and terminal[0].get('fence') is not None]
        if len(starts) != 1 or len(ends) != 1 or not draws:
            incomplete += 1
            continue
        policy, actual = starts[0]['searchEffort'], ends[0]['searchEffort']
        number_fields = ('engineLimit', 'pageLimit', 'engineAttempts', 'pageAttempts', 'cacheHits', 'previousDispatchesAvoided')
        if any(type(receipt.get(k)) is not int or receipt[k] < 0 for receipt in (policy, actual) for k in number_fields) or any(
                type(receipt.get('allowed')) is not bool for receipt in (policy, actual)):
            incomplete += 1
            continue
        level = policy.get('effort')
        start = starts[0].get('monotonicNanos')
        measured = [r['monotonicNanos'] for r in draws if type(start) is int
                    and type(r.get('monotonicNanos')) is int and r['monotonicNanos'] >= start]
        if not measured or level not in samples or any(actual.get(k) != policy.get(k) for k in ('effort', 'engineLimit', 'pageLimit', 'allowed')):
            incomplete += 1
            continue
        elapsed = (min(measured) - start) / 1_000_000
        engine_limit = min(2, policy['engineLimit']) if level == 'INSTANT' else policy['engineLimit']
        page_limit = min(1, policy['pageLimit']) if level == 'INSTANT' else policy['pageLimit']
        within = (0 <= actual['engineAttempts'] <= (engine_limit if policy['allowed'] else 0)
                  and 0 <= actual['pageAttempts'] <= (page_limit if policy['allowed'] else 0))
        samples[level].append((elapsed, within, actual['cacheHits'], actual['previousDispatchesAvoided']))
    result = {}
    for level, trials in samples.items():
        times = sorted(t[0] for t in trials)
        result[level] = dict(trials=len(times), medianMs=median(times) if times else None,
                             p95Ms=times[math.ceil(.95 * len(times)) - 1] if times else None,
                             budgetViolations=sum(not t[1] for t in trials),
                             cacheHits=sum(t[2] for t in trials), previousDispatchesAvoided=sum(t[3] for t in trials))
    passed = (not incomplete and all(r['trials'] and not r['budgetViolations'] for r in result.values())
              and all(t[0] <= 5000 for t in samples['INSTANT']))
    return dict(levels=result, incompleteRuns=incomplete, passed=bool(passed))


def records(paths):
    for path in paths:
        with path.open(encoding='utf-8') as stream:
            for line in stream:
                if line.strip():
                    yield json.loads(line)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('journals', type=Path, nargs='+')
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    report = summarize(records(args.journals))
    print(json.dumps(report, indent=2))
    raise SystemExit(1 if args.check and not report['passed'] else 0)
