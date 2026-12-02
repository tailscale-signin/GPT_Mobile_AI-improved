"""Grade source retrieval against frozen controller labels, independently of answer wording."""
import json
import math
import random
import re
from collections import defaultdict
from pathlib import Path

ASSETS = Path(__file__).parent / 'campaign_assets' / 'scenarios'
STAGES = ('candidate', 'prepared', 'dispatched', 'cited')
CONTROLS = ('product', 'build', 'model', 'capabilities_digest', 'memory_mode', 'index_state', 'budget_bytes')


QUALITY_METRICS = ('target_row_precision', 'anchor_recall', 'unique_rows', 'duplicate_rows',
                   'non_target_paths', 'target_blob_mismatches', 'revision_checked_rows',
                   'revision_mismatches', 'revision_mismatch_rate')
GIT_SHA = re.compile(r'[a-fA-F0-9]{40}')


def stage_observation(received, stage, label, revision):
    """Measure frozen target retrieval, not the usefulness of unrelated context.

    A candidate list has a top-five observation window. Prepared, dispatched
    and cited stages require exact range identities. Missing per-row revision
    assertions remain unknown; contradictory assertions never count as hits.
    """
    if received is None:
        return None, dict.fromkeys(QUALITY_METRICS)
    if not isinstance(received, list) or len(received) > 100:
        raise ValueError('A stage must contain bounded original range identities')
    unique, anchors, target_hits = set(), set(), 0
    duplicates = non_target = wrong_blob = checked = mismatches = 0
    target_lines = {item['line'] for item in label['lines']}
    for row in received[:5] if stage == 'candidate' else received:
        if not isinstance(row, dict):
            raise ValueError('Invalid source-QA source identity')
        path, blob = row.get('path'), row.get('blob_sha')
        if (not isinstance(path, str) or not path.strip() or len(path) > 4096
                or not isinstance(blob, str) or not GIT_SHA.fullmatch(blob)):
            raise ValueError('A source-QA row needs a path and exact Git blob SHA')
        asserted_revision = row.get('source_sha')
        if asserted_revision is not None and (not isinstance(asserted_revision, str)
                                               or not GIT_SHA.fullmatch(asserted_revision)):
            raise ValueError('Invalid source-QA row revision')
        asserted_revision = asserted_revision.lower() if asserted_revision is not None else None
        blob = blob.lower()
        lo, hi = None, None
        if stage != 'candidate':
            lo, hi = row.get('start_line'), row.get('end_line')
            if type(lo) is not int or type(hi) is not int or not 1 <= lo <= hi:
                raise ValueError('Invalid exact range')
        identity = (path, blob, lo, hi, asserted_revision)
        if identity in unique:
            duplicates += 1
            continue
        unique.add(identity)
        revision_matches = asserted_revision is None or asserted_revision == revision.lower()
        if asserted_revision is not None:
            checked += 1
            mismatches += int(not revision_matches)
        if path != label['path']:
            non_target += 1
            continue
        if blob != label['blob_sha'].lower():
            wrong_blob += 1
            continue
        if not revision_matches:
            continue
        if stage == 'candidate':
            target_hits += 1
        else:
            matched = {line for line in target_lines if lo <= line <= hi}
            if matched:
                target_hits += 1
                anchors.update(matched)
    return int(target_hits > 0), {
        'target_row_precision': target_hits / len(unique) if unique else None,
        'anchor_recall': len(anchors) / len(target_lines) if stage != 'candidate' and target_lines else None,
        'unique_rows': len(unique), 'duplicate_rows': duplicates,
        'non_target_paths': non_target, 'target_blob_mismatches': wrong_blob,
        'revision_checked_rows': checked, 'revision_mismatches': mismatches,
        'revision_mismatch_rate': mismatches / checked if checked else None,
    }


def evaluate(capture):
    gold = json.loads((ASSETS / 'controller' / 'source-qa.json').read_text(encoding='utf-8'))
    public = json.loads((ASSETS / 'public' / 'source-qa.json').read_text(encoding='utf-8'))
    labels = {case['id']: case for case in gold['cases']}
    families = {case['id']: case['family'] for case in public['cases']}
    if (not isinstance(capture, dict) or capture.get('schema') != 'github.source-qa-capture.v1'
            or capture.get('repository') != gold['repository'] or capture.get('source_sha') != gold['source_sha']):
        raise ValueError('Select an original source-QA capture bound to the frozen repository revision')
    controls, records = capture.get('controls'), capture.get('trials')
    if (not isinstance(controls, dict) or controls.get('budget_bytes') != gold['budget_bytes']
            or any(not isinstance(controls.get(k), str) or not controls[k].strip() or len(controls[k]) > 256 for k in CONTROLS[:-1])
            or not re.fullmatch(r'[a-f0-9]{64}', controls['capabilities_digest'])
            or not isinstance(records, list) or len(records) > 1200):
        raise ValueError('Supply the frozen build, model, capability digest, memory, index and packet budget')
    rows, seen = [], set()
    groups = defaultdict(list)
    for trial in records:
        if not isinstance(trial, dict):
            raise ValueError('Invalid source-QA trial')
        ident, arm, attempt = trial.get('id'), trial.get('arm'), trial.get('attempt')
        if ident not in labels or arm not in ('baseline', 'candidate') or type(attempt) is not int or not 1 <= attempt <= 20:
            raise ValueError('Unknown source-QA task, arm or attempt')
        key = (ident, arm, attempt)
        if key in seen:
            raise ValueError('Duplicate source-QA observation')
        seen.add(key)
        label, measures = labels[ident], {}
        for stage in STAGES:
            hit, quality = stage_observation(trial.get(stage), stage, label, gold['source_sha'])
            measures[stage] = hit
            measures.update({f'{stage}.{key}': value for key, value in quality.items()})
        for metric in ('first_source_ms', 'index_ms', 'bytes', 'cost'):
            value = trial.get(metric)
            if value is not None and (type(value) not in (int, float) or not math.isfinite(value) or value < 0):
                raise ValueError('Supply a nonnegative measured value, or null')
            measures[metric] = value
        if measures['bytes'] is not None and measures['bytes'] > controls['budget_bytes']:
            raise ValueError('The supplied trial exceeds the frozen packet allowance')
        row = dict(id=ident, family=families[ident], arm=arm, attempt=attempt, **measures)
        rows.append(row)
        groups[(row['family'], arm, attempt)].append(row)
    summaries, paired = [], []
    for (family, arm, attempt), samples in sorted(groups.items()):
        metrics = {}
        for key in (*STAGES, 'first_source_ms', 'index_ms', 'bytes', 'cost'):
            values = [r[key] for r in samples if r[key] is not None]
            metrics[key] = {'observed': len(values), 'mean': sum(values) / len(values) if values else None}
        quality = {}
        for stage in STAGES:
            quality[stage] = {}
            for metric in QUALITY_METRICS:
                values = [r[f'{stage}.{metric}'] for r in samples if r[f'{stage}.{metric}'] is not None]
                quality[stage][metric] = {'observed': len(values), 'mean': sum(values) / len(values) if values else None}
        summaries.append(dict(family=family, arm=arm, attempt=attempt, planned=sum(f == family for f in families.values()),
                              metrics=metrics, retrieval_quality=quality))
    indexed = {(r['id'], r['arm'], r['attempt']): r for r in rows}
    for family, attempt in sorted({(r['family'], r['attempt']) for r in rows}):
        for stage in STAGES:
            deltas = []
            for ident in sorted(labels):
                left, right = (indexed.get((ident, arm, attempt), {}) for arm in ('baseline', 'candidate'))
                if families[ident] == family and left.get(stage) is not None and right.get(stage) is not None:
                    deltas.append(right[stage] - left[stage])
            interval = None
            if len(deltas) >= 2:
                rng = random.Random(f'{family}/{attempt}/{stage}')
                draws = sorted(sum(rng.choices(deltas, k=len(deltas))) / len(deltas) for _ in range(2000))
                interval = [draws[49], draws[1949]]
            paired.append(dict(family=family, attempt=attempt, stage=stage, pairs=len(deltas),
                               mean_difference=sum(deltas) / len(deltas) if deltas else None, bootstrap_95=interval))
    return dict(schema='github.source-qa-report.v1', source_sha=gold['source_sha'], controls=controls,
                scope='SUPPLIED_RETRIEVAL_TRACES', production_score_eligible=False, planned_tasks=len(labels),
                observed_trials=len(rows), metrics=summaries, paired=paired,
                retrieval_quality_policy='FROZEN_TARGET_LABELS_PER_STAGE_V1',
                retrieval_quality_scope='Target-row precision is not overall context relevance. Anchor recall uses frozen label lines. '
                                        'Revision mismatch rate is unknown without explicit row revisions. '
                                        'Missing stages remain unmeasured; candidate metrics cover the top five rows.')


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('capture', type=Path)
    args = parser.parse_args()
    from benchmarks.campaign import read_json
    print(json.dumps(evaluate(read_json(args.capture)), indent=2))
