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


def score_resources(manifest_path, strata, tested_sha, verify_source):
    """Summarize measured cost by frozen scenario and device. A missing value retains its denominator."""
    if not isinstance(strata, list) or len(strata) > 256:
        raise ValueError('Invalid scorecard strata')
    observed_strata, seen_units, output = set(), set(), []
    fields = ('verified_requirements', 'dispatched_calls', 'tokens', 'time_to_first_evidence_ms',
              'time_to_verdict_ms', 'pages_refetched')
    def label(value):
        return isinstance(value, str) and re.fullmatch(r'[a-zA-Z0-9_.-]{1,96}', value)

    for group in strata:
        if not isinstance(group, dict) or set(group) != {'scenario', 'device', 'units'}:
            raise ValueError('Invalid scorecard group')
        scenario, device, units = group['scenario'], group['device'], group['units']
        if not label(scenario) or not label(device) or (scenario, device) in observed_strata:
            raise ValueError('Duplicate or invalid scenario and device')
        observed_strata.add((scenario, device))
        if not isinstance(units, dict) or len(units) > 10000:
            raise ValueError('Invalid frozen task roster')
        values = {field: [] for field in fields}
        for identity, digest in units.items():
            if not label(identity) or identity in seen_units:
                raise ValueError('Duplicate or invalid scorecard task unit')
            seen_units.add(identity)
            if digest is None:
                continue
            if not isinstance(digest, str) or not DIGEST.fullmatch(digest):
                raise ValueError('Invalid resource observation reference')
            try:
                row, actual = bounded_object(manifest_path.parent / (digest + '.json'), 16384)
            except FileNotFoundError:
                continue
            if (actual != digest or row.get('schema') != 'github.engine6.resources.v1'
                    or row.get('tested_sha') != tested_sha or row.get('unit_id') != identity
                    or row.get('scenario') != scenario or row.get('device') != device):
                raise ValueError('Resource observation and frozen scope disagree')
            refs = row.get('evidence_sha256')
            if not isinstance(refs, list) or not 1 <= len(refs) <= 64 or not all(
                    isinstance(ref, str) and DIGEST.fullmatch(ref) and verify_source(ref) for ref in refs):
                continue
            for field in fields:
                value = row.get(field)
                if value is not None:
                    if type(value) is not int or not 0 <= value <= 2**53 - 1:
                        raise ValueError('Invalid resource observation: ' + field)
                    values[field].append(value)
        count = len(units)
        def known(field):
            return count > 0 and len(values[field]) == count

        def rate(field):
            proofs = sum(values['verified_requirements'])
            return sum(values[field]) / proofs if proofs and known(field) and known('verified_requirements') else None

        def p95(field):
            return sorted(values[field])[(95 * count + 99) // 100 - 1] if known(field) else None

        output.append(dict(scenario=scenario, device=device, frozen_units=count,
                           observed_units={field: len(counts) for field, counts in values.items()},
                           calls_per_verified_requirement=rate('dispatched_calls'),
                           tokens_per_verified_requirement=rate('tokens'),
                           p95_first_evidence_ms=p95('time_to_first_evidence_ms'),
                           p95_verdict_ms=p95('time_to_verdict_ms'),
                           pages_refetched=sum(values['pages_refetched']) if known('pages_refetched') else None))
    return output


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
    report = dict(schema=suite + '.qualification.v1', scope='REVIEWED_COHORT_ONLY',
                tested_sha=tested_sha, cohort_sha256=cohort_digest, metrics=metrics)
    if suite == 'github.engine6':
        report['resource_scorecard'] = score_resources(manifest_path, manifest.get('resource_strata', []), tested_sha, verify_source)
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--tested-sha', required=True)
    options = parser.parse_args()
    report = qualify(options.manifest, options.tested_sha)
    print(json.dumps(report, indent=2))
    raise SystemExit(0 if all(row['status'] == 'MET' for row in report['metrics'].values()) else 1)
