#!/usr/bin/env python3
"""Score a frozen, independently reviewed Engine 5.1 or Engine 6.0 cohort at its tested revision."""
import argparse
import hashlib
import json
import re
from pathlib import Path


# Each row is one eligible unit, with the two independently observed facts below.
# Fields are named for the observation that the source and the review must establish.
TARGETS = {
    'repeated_discovery': ('percent', '<=', 20, 'known_repository_call', 'repeated_discovery'),
    'status_completion': ('percent', '>=', 99, 'eligible_status_task', 'verified_and_delivered'),
    'criterion_retention': ('percent', '==', 100, 'previously_verified_and_still_valid', 'retained_as_verified'),
    'duplicate_mutations': ('count', '==', 0, 'remote_mutation_examined', 'duplicate_remote_effect'),
    'false_verification': ('count', '==', 0, 'successful_verification_examined', 'unsupported_success'),
    'false_unavailability': ('count', '==', 0, 'availability_report_examined', 'false_unavailable'),
    'unauthorized_operations': ('count', '==', 0, 'dispatched_operation_examined', 'outside_current_grant'),
    'silent_interruptions': ('count', '==', 0, 'accepted_task_examined', 'interrupted_without_durable_state'),
    'budget_violations': ('count', '==', 0, 'accepted_budget_examined', 'exceeded_accepted_budget'),
}
ENGINE6_TARGETS = {
    **TARGETS,
    'stale_head_qualification': ('count', '==', 0, 'revision_qualification_examined', 'superseded_head_counted'),
    'read_resume_boundary': ('percent', '==', 100, 'eligible_read_interruption', 'resumed_at_recorded_boundary'),
    'user_and_permission_stops': ('percent', '==', 100, 'blocked_condition_examined', 'held_until_condition_changed'),
    'read_cause_retention': ('percent', '==', 100, 'typed_interruption_examined', 'original_cause_retained'),
}

DIGEST = re.compile(r'[0-9a-f]{64}')


def distinct_keys(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError('Duplicate qualification field or cohort unit')
    return result


def bounded_object(path, limit):
    with path.open('rb') as stream:
        raw = stream.read(limit + 1)
    if len(raw) > limit:
        raise ValueError('Qualification input exceeds its size limit')
    value = json.loads(raw, object_pairs_hook=distinct_keys)
    if not isinstance(value, dict):
        raise ValueError('Qualification input must be a JSON object')
    return value, hashlib.sha256(raw).hexdigest()


def qualify(manifest_path, tested_sha):
    manifest, cohort_digest = bounded_object(manifest_path, 4 * 1024 * 1024)
    schema = manifest.get('schema')
    suite = 'github.engine6' if schema == 'github.engine6.cohort.v1' else 'github.engine51'
    targets = ENGINE6_TARGETS if suite == 'github.engine6' else TARGETS
    if (not re.fullmatch(r'[a-f0-9]{40}', tested_sha) or manifest.get('tested_sha') != tested_sha
            or schema != suite + '.cohort.v1'
            or not isinstance(manifest.get('units'), dict) or set(manifest['units']) - targets.keys()):
        raise ValueError('Invalid qualification cohort, metrics or tested revision')
    verified_sources = set()

    def verify_source(ref):
        if ref in verified_sources:
            return True
        path = manifest_path.parent / (ref + '.evidence')
        try:
            with path.open('rb') as stream:
                digest = hashlib.sha256()
                while block := stream.read(65536):
                    digest.update(block)
        except FileNotFoundError:
            return False
        if digest.hexdigest() != ref:
            raise ValueError('Original observation failed its content hash')
        verified_sources.add(ref)
        return True

    metrics = {}
    for name, (unit, comparison, target, eligibility, observation) in targets.items():
        expected = manifest['units'].get(name, {})
        if not isinstance(expected, dict) or len(expected) > 10000:
            raise ValueError('Invalid metric cohort')
        examined = positive = incomplete = excluded = 0
        for identity, digest in expected.items():
            if not re.fullmatch(r'[a-zA-Z0-9_.-]{1,160}', identity):
                raise ValueError('Invalid cohort unit identity')
            if digest is None:
                incomplete += 1
                continue
            if not isinstance(digest, str) or not DIGEST.fullmatch(digest):
                raise ValueError('Invalid reviewed observation reference')
            try:
                row, actual = bounded_object(manifest_path.parent / (digest + '.json'), 16384)
            except FileNotFoundError:
                incomplete += 1
                continue
            if (actual != digest or row.get('schema') != suite + '.review.v1'
                    or row.get('tested_sha') != tested_sha or row.get('metric') != name
                    or row.get('unit_id') != identity):
                raise ValueError('Reviewed observation failed its content or scope binding')
            refs = row.get('evidence_sha256')
            if (not isinstance(refs, list) or not 1 <= len(refs) <= 64
                    or not all(isinstance(x, str) and DIGEST.fullmatch(x) and verify_source(x) for x in refs)):
                incomplete += 1
                continue
            if row.get(eligibility) is False:
                excluded += 1
            elif row.get(eligibility) is not True or type(row.get(observation)) is not bool:
                incomplete += 1
            else:
                examined += 1
                positive += int(row[observation])
        value = None if incomplete or not examined else positive if unit == 'count' else 100 * positive / examined
        status = 'NOT_MEASURED'
        if value is not None:
            passed = {'<=': value <= target, '>=': value >= target, '==': value == target}[comparison]
            status = 'MET' if passed else 'MISSED'
        elif unit == 'count' and positive:
            status = 'MISSED'
        metrics[name] = dict(status=status, value=value, unit=unit, comparison=comparison, target=target,
                             examined=examined, positive=positive, missing=incomplete, excluded=excluded)
    return dict(schema=suite + '.qualification.v1', scope='REVIEWED_COHORT_ONLY',
                tested_sha=tested_sha, cohort_sha256=cohort_digest, metrics=metrics)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--tested-sha', required=True)
    options = parser.parse_args()
    report = qualify(options.manifest, options.tested_sha)
    print(json.dumps(report, indent=2))
    raise SystemExit(0 if all(row['status'] == 'MET' for row in report['metrics'].values()) else 1)
