"""Compare measured Retrieval Intelligence receipts without inventing missing usage.

This offline command validates and summarizes receipts. It neither runs models nor
establishes answer quality or the authenticity of an imported measurement.
"""
from __future__ import annotations

import argparse
import datetime as dt
import json
import statistics
from collections import defaultdict
from pathlib import Path


ROUTES = ('baseline', 'cloud_multiagent', 'gateway_multiagent', 'device_multiagent')
IDENTITIES = ('sourceIdentity', 'modelIdentity', 'runtimeIdentity')
COUNTERS = ('acquiredPages', 'uniqueSources', 'workerCalls', 'wallMillis')
OPTIONAL_COUNTERS = ('inputTokens', 'outputTokens', 'cloudCostMicros')
CACHE_COUNTERS = ('observedWorkerCacheHits', 'observedAcquisitionCacheHits')
GROUP_FIELDS = ('scenarioId', 'taskHash', 'policyHash', 'sourceIdentity', 'authorityIdentity',
                'costScope', 'usageScope', 'workerCallBasis', 'pageCountBasis')
REQUIRED = frozenset(('schemaVersion', 'trialId', 'scenarioId', 'taskHash', 'policyHash', 'route',
                      'startedAtUtc', 'completedAtUtc', 'verification', 'cancelled', 'budgetStop',
                      *IDENTITIES, *COUNTERS, *OPTIONAL_COUNTERS))
MAX_RECEIPTS = 10_000
MAX_FILE_BYTES = 64 * 1024 * 1024
MAX_LINE_BYTES = 256 * 1024


def _text(value, name, *, nullable=False):
    if value is None and nullable:
        return
    if not isinstance(value, str) or not value.strip() or len(value) > 2048:
        raise ValueError(f'{name} must be a nonempty string' + (' or null' if nullable else ''))


def _utc(value, name):
    _text(value, name)
    try:
        stamp = dt.datetime.fromisoformat(value.replace('Z', '+00:00'))
    except ValueError as error:
        raise ValueError(f'{name} must be a UTC RFC3339 timestamp') from error
    if 'T' not in value or stamp.tzinfo is None or stamp.utcoffset() != dt.timedelta():
        raise ValueError(f'{name} must be a UTC RFC3339 timestamp')
    return stamp


def validate_receipt(value):
    if not isinstance(value, dict) or REQUIRED - value.keys():
        raise ValueError('Receipt is missing required fields')
    if type(value['schemaVersion']) is not int or value['schemaVersion'] != 1:
        raise ValueError('Unsupported schemaVersion')
    for name in ('trialId', 'scenarioId', 'taskHash', 'policyHash'):
        _text(value[name], name)
    for name in IDENTITIES:
        _text(value[name], name, nullable=True)
    if 'authorityIdentity' in value:
        _text(value['authorityIdentity'], 'authorityIdentity', nullable=True)
    if 'configurationHash' in value:
        _text(value['configurationHash'], 'configurationHash')
    if value['route'] not in ROUTES:
        raise ValueError('Unknown route')
    for name in (*COUNTERS, *OPTIONAL_COUNTERS, *CACHE_COUNTERS):
        if name in CACHE_COUNTERS and name not in value:
            continue
        count = value[name]
        if name in OPTIONAL_COUNTERS and count is None:
            continue
        if type(count) is not int or not 0 <= count <= 2**63 - 1:
            raise ValueError(f'{name} must be a nonnegative integer' + (' or null' if name in OPTIONAL_COUNTERS else ''))
    start, end = _utc(value['startedAtUtc'], 'startedAtUtc'), _utc(value['completedAtUtc'], 'completedAtUtc')
    if end < start:
        raise ValueError('Receipt completion precedes its start')
    if value['verification'] not in ('passed', 'failed', 'disabled', 'unavailable'):
        raise ValueError('Unknown verification outcome')
    if 'cachePhase' in value and value['cachePhase'] not in ('UNKNOWN', 'OBSERVED_REUSE'):
        raise ValueError('Unknown app cache observation phase')
    if type(value['cancelled']) is not bool:
        raise ValueError('cancelled must be a boolean')
    if 'failed' in value and type(value['failed']) is not bool:
        raise ValueError('failed must be a boolean')
    for name in ('costScope', 'usageScope', 'workerCallBasis', 'pageCountBasis'):
        if name in value:
            _text(value[name], name)
    _text(value['budgetStop'], 'budgetStop', nullable=True)
    return dict(value)


def extract_trace_receipts(value):
    pending = [(value, 0)]
    found, visited = {}, 0
    while pending:
        item, depth = pending.pop()
        visited += 1
        if visited > 200_000 or depth > 32:
            raise ValueError('Trace export exceeds bounded structure limits')
        if isinstance(item, dict):
            trial = item.get('retrievalTrial')
            if trial is not None:
                receipt = validate_receipt(trial)
                previous = found.get(receipt['trialId'])
                if previous is not None and previous != receipt:
                    raise ValueError('Conflicting observations for the same trialId')
                found[receipt['trialId']] = receipt
            # Room JSON exports retain ToolResultCheckpoint as a serialized
            # result. Decode only its typed execution field, never the source
            # payload or a generic tool/content string.
            if item.get('resultType', item.get('result_type')) == 'CHECKPOINT_V1' and isinstance(item.get('result'), str):
                try:
                    checkpoint = json.loads(item['result'])
                except ValueError:
                    checkpoint = None
                execution = checkpoint.get('execution') if isinstance(checkpoint, dict) else None
                if isinstance(execution, dict):
                    pending.append((execution, depth + 1))
            for key, child in item.items():
                if key == 'retrievalTrial':
                    continue
                if key in {'executionReceipt', 'executionReceiptJson', 'metadata'} and isinstance(child, str):
                    try:
                        child = json.loads(child)
                    except ValueError:
                        continue
                if isinstance(child, (dict, list)):
                    pending.append((child, depth + 1))
        elif isinstance(item, list):
            pending.extend((child, depth + 1) for child in item if isinstance(child, (dict, list)))
    if not found:
        raise ValueError('No executionReceipt.retrievalTrial or retrievalTrial progress events found')
    if len(found) > MAX_RECEIPTS:
        raise ValueError('Trace export exceeds 10000 measured trials')
    return sorted(found.values(), key=lambda row: (row['startedAtUtc'], row['trialId']))


def load_receipts(path, *, extract_traces=False):
    path = Path(path)
    if path.stat().st_size > MAX_FILE_BYTES:
        raise ValueError('Receipt file exceeds 64 MiB')
    if extract_traces:
        raw = path.read_text(encoding='utf-8')
        try:
            values = json.loads(raw)
        except ValueError:
            values = [json.loads(line) for line in raw.splitlines() if line.strip()]
        return extract_trace_receipts(values)
    rows = []
    with path.open('rb') as stream:
        while line := stream.readline(MAX_LINE_BYTES + 1):
            if len(line) > MAX_LINE_BYTES:
                raise ValueError('Receipt line exceeds 256 KiB')
            if not line.strip():
                continue
            if len(rows) >= MAX_RECEIPTS:
                raise ValueError('Receipt file exceeds 10000 records')
            try:
                rows.append(validate_receipt(json.loads(line)))
            except (ValueError, UnicodeDecodeError) as error:
                raise ValueError(f'Receipt {len(rows) + 1}: {error}') from error
    if not rows:
        raise ValueError('At least one measured receipt is required')
    return rows


def _metric(rows, field):
    values = [row[field] for row in rows if row.get(field) is not None]
    complete = len(values) == len(rows)
    return {'measuredReceipts': len(values), 'unknownReceipts': len(rows) - len(values),
            'sum': sum(values) if complete else None,
            'median': statistics.median(values) if complete else None}


def _route(rows):
    return {
        'receipts': len(rows),
        'trialIds': [row['trialId'] for row in rows],
        'modelIdentities': sorted({row['modelIdentity'] for row in rows if row['modelIdentity'] is not None}),
        'runtimeIdentities': sorted({row['runtimeIdentity'] for row in rows if row['runtimeIdentity'] is not None}),
        'configurationHashes': sorted({row['configurationHash'] for row in rows if row.get('configurationHash')}),
        'unknownModelIdentities': sum(row['modelIdentity'] is None for row in rows),
        'unknownRuntimeIdentities': sum(row['runtimeIdentity'] is None for row in rows),
        'metrics': {name: _metric(rows, name) for name in (*COUNTERS, *OPTIONAL_COUNTERS)},
        'observedCacheReuse': {name: _metric(rows, name) for name in CACHE_COUNTERS},
        'cachePhases': {phase: sum(row.get('cachePhase', 'UNKNOWN') == phase for row in rows)
                        for phase in ('UNKNOWN', 'OBSERVED_REUSE')},
        'verification': {outcome: sum(row['verification'] == outcome for row in rows)
                         for outcome in ('passed', 'failed', 'disabled', 'unavailable')},
        'cancelled': sum(row['cancelled'] for row in rows),
        'failed': sum(row.get('failed', False) for row in rows),
        'budgetStops': sum(row['budgetStop'] is not None for row in rows),
    }


def compare_receipts(receipts):
    rows = [validate_receipt(row) for row in receipts]
    if not rows or len(rows) > MAX_RECEIPTS:
        raise ValueError('Expected between 1 and 10000 receipts')
    ids = [row['trialId'] for row in rows]
    if len(ids) != len(set(ids)):
        raise ValueError('Duplicate trialId would count the same invocation twice')
    grouped = defaultdict(lambda: defaultdict(list))
    for row in rows:
        key = tuple(row.get(name) for name in GROUP_FIELDS[:5]) + tuple(row.get(name, 'UNSPECIFIED') for name in GROUP_FIELDS[5:])
        grouped[key][row['route']].append(row)
    groups = []
    for key, routes in grouped.items():
        summaries = {route: _route(routes[route]) for route in ROUTES if route in routes}
        comparisons = []
        pairs = [('baseline', candidate) for candidate in ROUTES[1:]] + [('cloud_multiagent', candidate) for candidate in ROUTES[2:]]
        for baseline, candidate in pairs:
            if baseline not in routes or candidate not in routes:
                continue
            base, other = summaries[baseline], summaries[candidate]
            stopped = any(summary['cancelled'] or summary['failed'] or summary['budgetStops'] or summary['verification']['failed']
                          for summary in (base, other))
            eligible = key[3] is not None and key[4] is not None and not stopped
            baseline_time = base['metrics']['wallMillis']['median']
            candidate_time = other['metrics']['wallMillis']['median']
            baseline_cost = base['metrics']['cloudCostMicros']['median']
            candidate_cost = other['metrics']['cloudCostMicros']['median']
            comparisons.append({
                'baseline': baseline, 'candidate': candidate,
                'baselineReceipts': base['receipts'], 'candidateReceipts': other['receipts'],
                'observedMedianWallSpeedup': baseline_time / candidate_time if eligible and candidate_time else None,
                'observedMedianCloudCostReduction': (baseline_cost - candidate_cost) / baseline_cost
                if eligible and baseline_cost and candidate_cost is not None else None,
                'qualityEquivalent': None,
                'cacheEffectsMatched': None,
                'comparisonUnavailableReason': 'UNKNOWN_AUTHORITY_IDENTITY' if key[4] is None else
                'UNKNOWN_SOURCE_SNAPSHOT' if key[3] is None else
                'INCOMPLETE_OR_FAILED_RUNS' if stopped else None,
            })
        groups.append(dict(zip(GROUP_FIELDS, key),
                           routes=summaries, comparisons=comparisons))
    return {'schemaVersion': 1, 'measurementAuthority': 'SUPPLIED_RUNTIME_RECEIPTS',
            'receiptCount': len(rows), 'groups': groups,
            'limitations': [
                'Imported receipts are observations, not independently authenticated provider billing.',
                'Model and runtime identities may differ across routes and are displayed per route.',
                'Repeated invocations are unpaired samples; warmup, cache state, and order are not controlled here.',
                'Observed app cache hits do not prove a cold backend or matched cache effects; unobserved cache state remains unknown.',
                'Verification outcome does not establish independent semantic accuracy or equal answer quality.',
                'Unknown token or cost values remain null and are never replaced by estimates.',
                'Cost and usage cover only each reported scope; helper-only receipts exclude final-answer inference and acquisition-provider fees.',
            ]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('receipts', type=Path, help='JSONL containing actual schema-v1 runtime receipts')
    parser.add_argument('--output', type=Path, help='Write the complete JSON report to this path')
    parser.add_argument('--extract-traces', action='store_true', help='Extract actual retrievalTrial records from an app JSON/JSONL tool trace export')
    parser.add_argument('--export-receipts', type=Path, help='Write the validated or extracted records as reusable JSONL')
    args = parser.parse_args()
    try:
        rows = load_receipts(args.receipts, extract_traces=args.extract_traces)
        report = compare_receipts(rows)
    except (OSError, ValueError) as error:
        parser.error(str(error))
    encoded = json.dumps(report, indent=2, allow_nan=False) + '\n'
    if args.export_receipts:
        args.export_receipts.write_text(''.join(json.dumps(row, allow_nan=False) + '\n' for row in rows), encoding='utf-8')
    if args.output:
        args.output.write_text(encoded, encoding='utf-8')
    else:
        print(encoded, end='')


if __name__ == '__main__':
    main()
