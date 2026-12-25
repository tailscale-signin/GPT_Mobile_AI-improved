#!/usr/bin/env python3
"""Generate randomized matched trials or check completed trials against run journals.

Each trial starts in a fresh conversation. Reuse probes follow the corresponding
cold lookup in that same conversation. The manifest must be filled from actual
device/network observations, provider receipts and human answer review.
"""
import argparse
import json
import math
import random
import re
from collections import Counter, defaultdict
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
                   promptDigest=None, answerDetail=None, healthy=None, fresh=None, correct=None,
                   falseVerification=None, unnecessarySearches=None,
                   invalidDispatches=None, appliedEffort=None, contextLimit=None)
        if row['workload'] == 'lookup':
            row['reuseRunId'] = None
            row['warmCorrect'] = None
    return dict(seed=seed, repeats=repeats, appSourceCommit=None, trials=rows)


def whole(x):
    return type(x) is int and x >= 0


def exact_count(value, expected):
    return whole(value) and value == expected


def same_event(a, b):
    # Python equality conflates booleans, integers and integral floats.
    # Compare canonical JSON, retaining the receipt's actual field types.
    return (json.dumps(a, sort_keys=True, separators=(',', ':')) ==
            json.dumps(b, sort_keys=True, separators=(',', ':')))


def timing_statistics(samples, planned):
    """Keep failed durations separate from successful-answer latency.

    The Wilson interval is descriptive for trial-level completion, not an
    independent-prompt or paired-effect confidence interval.
    """
    completed = sorted(duration for success, duration in samples if success)
    failed = sorted(duration for success, duration in samples if not success)
    interval = None
    if planned:
        rate = len(completed) / planned
        z = 1.959963984540054
        scale = 1 + z * z / planned
        center = (rate + z * z / (2 * planned)) / scale
        radius = z * math.sqrt(rate * (1 - rate) / planned + z * z / (4 * planned * planned)) / scale
        interval = [max(0.0, center - radius), min(1.0, center + radius)]
    return dict(planned=planned, completed=len(completed), measuredFailures=len(failed),
                unobserved=planned - len(samples),
                successRate=len(completed) / planned if planned else None,
                completionRateWilson95=interval,
                p50Ms=median(completed) if completed else None,
                p95Ms=completed[math.ceil(.95 * len(completed)) - 1] if completed else None,
                failureP50Ms=median(failed) if failed else None,
                failureP95Ms=failed[math.ceil(.95 * len(failed)) - 1] if failed else None)


def paired_latency_statistics(blocks, level):
    """Compare matched successful trials within one cache stratum, clustered by prompt.

    Repeated trials of one prompt are not independent observations. The
    sign/order-statistic interval is conservative under independent prompts;
    it is conditional on both modes succeeding and is not a quality claim.
    """
    deltas = defaultdict(list)
    observed = successful = 0
    for block in blocks:
        a, b = block.get('INSTANT'), block.get(level)
        if a is None or b is None or a[0] != b[0]:
            continue
        if not isinstance(a[0], str) or not re.fullmatch(r'[0-9a-f]{64}', a[0]):
            continue
        observed += 1
        if a[1] and b[1]:
            successful += 1
            deltas[a[0]].append(b[2] - a[2])
    clusters = sorted(median(v) for v in deltas.values())
    n = len(clusters)
    interval = coverage = None
    tail = 0
    for k in range(n // 2):
        tail += math.comb(n, k)
        confidence = 1 - 2 * tail / (2 ** n)
        if confidence < .95:
            break
        interval = [clusters[k], clusters[n - k - 1]]
        coverage = confidence
    return dict(plannedPairs=len(blocks), observedPairs=observed,
                successfulPairs=successful, unsuccessfulPairs=observed-successful,
                unobservedPairs=len(blocks)-observed, promptClusters=n,
                medianDeltaMs=median(clusters) if clusters else None,
                medianDelta95IntervalMs=interval, intervalCoverage=coverage)


def ip39_prompt_violations(rows):
    """Require diverse, repeated, matched prompt blocks and fixed answer detail."""
    errors = set()
    blocks = defaultdict(list)
    detail = set()
    for row in rows:
        blocks[row['workload'], row['repeat']].append(row)
        value = row.get('answerDetail')
        if not isinstance(value, str) or not value.strip():
            errors.add('missing_answer_detail')
        else:
            detail.add(value)
    if len(detail) != 1:
        errors.add('unmatched_answer_detail')
    repetitions = defaultdict(set)
    for (workload, repeat), block in blocks.items():
        digests = [row.get('promptDigest') for row in block]
        if (len(block) != len(LEVELS) or {row['effort'] for row in block} != set(LEVELS)
                or not all(isinstance(d, str) and re.fullmatch(r'[0-9a-f]{64}', d) for d in digests)
                or len(set(digests)) != 1):
            errors.add('unmatched_or_unbound_prompt')
            continue
        repetitions[digests[0]].add((workload, repeat))
    if len(repetitions) < 30:
        errors.add('fewer_than_30_distinct_prompts')
    if any(len(v) < 2 or len({workload for workload, _ in v}) != 1 for v in repetitions.values()):
        errors.add('prompt_not_repeated_within_one_workload')
    return sorted(errors)


def ambiguous_run_ids(rows):
    """A journal run can substantiate only one declared cold or warm observation."""
    references = Counter(
        run for row in rows
        for run in (row.get('runId'), row.get('reuseRunId') if row['workload'] == 'lookup' else None)
        if isinstance(run, str) and run
    )
    return {run for run, count in references.items() if count > 1}


def assess(manifest, events):
    expected = schedule(manifest['seed'], manifest['repeats'])
    rows = manifest['trials']
    if len(rows) != len(expected) or any(any(row.get(k) != val for k, val in spec.items())
                                       for row, spec in zip(rows, expected)):
        raise ValueError("Missing, duplicated, or reordered trial")
    errors = []
    groups = defaultdict(dict)
    conflicting_runs = set()
    for e in events:
        if e.get('runId') and e.get('eventId') and e.get('processSession'):
            bucket = groups[e['runId']]
            key = (e['processSession'], e['eventId'])
            if key in bucket and not same_event(bucket[key], e):
                errors.append('conflicting_event')
                conflicting_runs.add(e['runId'])
            else:
                bucket[key] = e
    used = set()
    ambiguous = ambiguous_run_ids(rows)
    revision_errors = set()
    expected_revision = manifest.get('appSourceCommit')
    revision_bound = isinstance(expected_revision, str) and bool(re.fullmatch(r'[0-9a-f]{40}', expected_revision))
    if not revision_bound:
        revision_errors.add('missing_or_invalid_expected_app_source_commit')
    revision_observed = set()

    def read(run, level):
        if not isinstance(run, str) or not run or run in used or run not in groups:
            raise ValueError("Absent or reused journal identity")
        # Reject every claimant, including the first one encountered. Otherwise
        # duplicated manifest bindings can contribute a successful latency sample.
        if run in ambiguous:
            raise ValueError("Absent or reused journal identity: ambiguous manifest binding")
        used.add(run)
        # Conflicting copies cannot establish an authoritative duration or
        # successful outcome. Never choose one by journal ingestion order.
        if run in conflicting_runs:
            raise ValueError('Conflicting journal identity in trial')
        group = list(groups[run].values())
        # A campaign must not combine journal evidence from different app builds.
        # The journal supplies the source commit; the manifest declares the target.
        # This does not authenticate the APK or substitute for device provenance.
        for event in group:
            revision = event.get('appSourceCommit')
            if not isinstance(revision, str) or not re.fullmatch(r'[0-9a-f]{40}', revision):
                revision_errors.add('missing_or_invalid_observed_app_source_commit')
            else:
                revision_observed.add(revision)
                if revision_bound and revision != expected_revision:
                    revision_errors.add('app_source_commit_mismatch')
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
            limits = (('workingContextTarget', WINDOWS[level]), ('resultLimit', RESULTS[level]),
                      ('outputTarget', OUTPUTS[level]), ('engineLimit', LIMITS[level]),
                      ('pageLimit', PAGES[level]))
            if (policy.get('effort') != level or
                    any(not exact_count(policy.get(key), expected) for key, expected in limits)):
                errors.append('policy_mismatch')
        if (type(start['searchEffort'].get('allowed')) is not bool or
                type(actual.get('allowed')) is not bool or actual['allowed'] != start['searchEffort']['allowed']):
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
        cached_answer = actual.get('answeredFromCache', False)
        if type(cached_answer) is not bool:
            errors.append('invalid_cached_answer_receipt')
        origin = 'APPLICATION_REPORT' if cached_answer is True else 'MODEL_TEXT'
        draws = [e for e in group if e.get('kind') == 'FIRST_VISIBLE_TEXT' and e.get('measured') is True
                      and e.get('outputOrigin') == origin and e.get('fence') == end.get('fence')
                      and end.get('fence') is not None and whole(e.get('monotonicNanos'))
                      and begin <= e['monotonicNanos']]
        visible = bool(draws)
        successful = end.get('successful') is True and visible
        started_at, settled_at = start.get('capturedAtMillis'), end.get('capturedAtMillis')
        if not whole(started_at) or not whole(settled_at) or settled_at < started_at:
            raise ValueError('Missing or reversed trial observation interval')
        if successful:
            first_visible = min(draws, key=lambda e: e['monotonicNanos'])
            visible_at = first_visible.get('capturedAtMillis')
            if not whole(visible_at) or visible_at < started_at:
                raise ValueError('Missing or reversed visible observation time')
            finish = max(finish, first_visible['monotonicNanos'])
            settled_at = max(settled_at, visible_at)
        return actual, successful, (finish - begin) / 1e6, started_at, settled_at

    cells = defaultdict(list)
    warm_cells = defaultdict(list)
    paired_cold = defaultdict(dict)
    paired_warm = defaultdict(dict)
    warm_review_errors = set()
    warm_planned = defaultdict(int)
    chats, environments, prompts = set(), set(), defaultdict(set)
    last = -1
    for n, row in enumerate(rows):
        trial_errors_before = len(errors)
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
            actual, success, duration, stamp, settled = read(row.get('runId'), level)
            if stamp <= last:
                errors.append('unconfirmed_trial_order')
            # Even a failed or overlapping trial occupies its observed interval.
            last = max(last, settled)
            if not exact_count(actual.get('acceptedWorkingContext'), row.get('contextLimit')):
                errors.append('context_disagreement')
            if actual.get('answeredFromCache') is True:
                errors.append('unexpected_cached_cold_answer')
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
                publishers, required = evidence.get('publisherCount'), evidence.get('requiredPageReads')
                if (pages < 2 or not whole(publishers) or publishers < 2 or evidence.get('unresolvedReasons') != []
                        or not whole(required) or required < 2 or evidence.get('evidenceStatus') != 'EVIDENCE_READY_FOR_REVIEW'
                        or evidence.get('factualVerification') != 'NOT_ESTABLISHED_BY_ACQUISITION'):
                    errors.append('insufficient_pro_evidence')
            if type(row.get('correct')) is not bool:
                errors.append('ungraded_response')
            # A delivered, correct answer does not qualify a trial whose own
            # admission, ordering, policy or dispatch evidence failed validation.
            if row.get('correct') is not True or len(errors) != trial_errors_before:
                success = False
            cells[level, work].append((success, duration, pages, row['contextLimit'] if whole(row.get('contextLimit')) else 0))
            paired_cold[work, row['repeat']][level] = (row.get('promptDigest'), success, duration)
            if work == 'lookup' and success:
                warm_planned[level] += 1
                if type(row.get('warmCorrect')) is not bool:
                    warm_review_errors.add('ungraded_warm_response')
                elif row['warmCorrect'] is False:
                    warm_review_errors.add('incorrect_warm_response')
                warm_errors_before = len(errors)
                reused, delivered, warm_duration, when, warm_settled = read(row.get('reuseRunId'), level)
                if delivered and reused.get('answeredFromCache') is not True and (
                        reused.get('providerRequestEffort') != level
                        or not exact_count(reused.get('acceptedWorkingContext'), row.get('contextLimit'))
                        or not whole(reused.get('acceptedOutput')) or not reused['acceptedOutput']
                        or not whole(reused.get('generalToolLimit'))):
                    errors.append('warm_provider_receipt_missing_or_mismatched')
                warm_sources = (reused.get('evidence') or {}).get('sourceCount')
                # An engine-cache hit does not prove that page acquisition was avoided.
                # Keep the same permission and require a typed positive source count.
                warm_success = (delivered and len(errors) == warm_errors_before
                                and bool(reused['cacheHits']) and not reused['physicalDispatches']
                                and not reused['pageAttempts'] and not reused['engineAttempts']
                                and not reused['dispatchUnknown'] and reused['allowed'] == actual['allowed']
                                and when > last and whole(warm_sources) and warm_sources > 0)
                graded_warm_success = warm_success and row.get('warmCorrect') is True
                warm_cells[level].append((graded_warm_success, warm_duration))
                paired_warm[row['repeat']][level] = (row.get('promptDigest'), graded_warm_success, warm_duration)
                if not warm_success:
                    errors.append('failed_fresh_reuse')
                last = max(last, warm_settled)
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
    # The historical smoke/latency gate remains unchanged. IP-39 is an
    # additional gate, not a reinterpretation of a passing repeated-question run.
    diversity_errors = ip39_prompt_violations(rows)
    cold = {level: {work: timing_statistics([(ok, t) for ok, t, _, _ in cells[level, work]],
                                             manifest['repeats'])
                    for work in WORKLOADS} for level in LEVELS}
    warm = {level: timing_statistics(warm_cells[level], warm_planned[level]) for level in LEVELS}
    paired = {work: {level: paired_latency_statistics(
                    [paired_cold[work, repeat] for repeat in range(manifest['repeats'])], level)
                    for level in LEVELS if level != 'INSTANT'} for work in WORKLOADS}
    warm_paired = {}
    for level in LEVELS:
        if level == 'INSTANT':
            continue
        eligible = []
        for repeat in range(manifest['repeats']):
            cold_block = paired_cold['lookup', repeat]
            a, b = cold_block.get('INSTANT'), cold_block.get(level)
            if a is not None and b is not None and a[0] == b[0] and a[1] and b[1]:
                eligible.append(paired_warm[repeat])
        warm_paired[level] = dict(paired_latency_statistics(eligible, level),
                                  scheduledPairs=manifest['repeats'],
                                  ineligibleColdPairs=manifest['repeats'] - len(eligible))
    return dict(passed=not errors, levels=stats, violations=sorted(set(errors)),
                ip39=dict(passed=not errors and not diversity_errors and not warm_review_errors and not revision_errors,
                          violations=sorted(set(errors) | set(diversity_errors) | warm_review_errors | revision_errors),
                          sourceRevisionBinding=dict(expected=expected_revision if revision_bound else None,
                                                     observed=sorted(revision_observed),
                                                     passed=not revision_errors and bool(revision_observed),
                                                     apkProvenanceVerified=False),
                          cold=cold, warmLookup=warm,
                          pairedColdVsInstant=paired,
                          pairedWarmLookupVsInstant=warm_paired,
                          pairedLatencyMethod='median_of_prompt_median_deltas_ms_exact_sign_interval_both_successful',
                          warmEligibility='successful_cold_lookup_only',
                          warmReview='independent_human_answer_correctness_required',
                          confidenceInterval='descriptive_trial_completion_wilson_95'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group(required=True)
    modes.add_argument('--plan', type=int, metavar='SEED')
    modes.add_argument('--check', type=Path, metavar='MANIFEST')
    parser.add_argument('--repeats', type=int, default=30)
    parser.add_argument('--require-ip39', action='store_true',
                        help='Require diverse repeated prompt blocks, matched answer detail and source revision in --check')
    parser.add_argument('journals', nargs='*', type=Path)
    args = parser.parse_args()
    if args.require_ip39 and args.plan is not None:
        parser.error('--require-ip39 applies only to --check')
    if args.plan is not None:
        print(json.dumps(plan(args.plan, args.repeats), indent=2))
    else:
        report = assess(json.loads(args.check.read_text(encoding='utf-8')), records(args.journals))
        print(json.dumps(report, indent=2))
        passed = report['ip39']['passed'] if args.require_ip39 else report['passed']
        raise SystemExit(0 if passed else 1)
