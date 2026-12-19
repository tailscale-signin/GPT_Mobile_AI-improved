"""Bounded structural review of a PR's observed, revision-bound path inventory."""
from collections import Counter, defaultdict
from pathlib import PurePosixPath
from urllib.parse import quote
import hashlib
import json
import re


def subsystem(path):
    parts = path.split('/')
    if len(parts) == 1:
        return '(repository root)', '(files)'
    collections = {'.github', 'apps', 'packages', 'services', 'modules', 'crates', 'plugins', 'libraries', 'components'}
    offset = 2 if len(parts) > 2 and parts[0] in collections else 1
    root = '/'.join(parts[:offset])
    directory = '/'.join(parts[offset:-1][:2]) or '(files)'
    return root, directory


def leading_counts(counts, limit):
    # Stable tie order makes equivalent inventories produce the same report.
    return sorted(counts.items(), key=lambda item: (-item[1], item[0]))[:limit]


def summarize(paths, coverage, pull, scope_paths=None):
    modules = Counter()
    directories = defaultdict(Counter)
    areas = defaultdict(Counter)
    exact = {path for path in scope_paths or () if not path.endswith('/')}
    folders = {path.rstrip('/') for path in scope_paths or () if path.endswith('/')}

    def in_scope(path):
        return path in exact or (bool(folders) and any(str(parent) in folders for parent in PurePosixPath(path).parents))

    unexpected = 0
    examples = []
    for path in sorted(paths):
        module, folder = subsystem(path)
        modules[module] += 1
        directories[module][folder] += 1
        parts = path.casefold().split('/')
        name = parts[-1]
        if 'tests' in parts or 'test' in parts or 'androidtest' in parts or name.startswith('test_') or name.endswith(('test.kt', 'test.java', '.test.js', '.spec.ts')):
            area = 'tests'
        elif parts[0] == 'docs' or name.endswith(('.md', '.rst')):
            area = 'documentation'
        elif parts[0] in {'.github', 'gradle'} or name.endswith(('.gradle', '.gradle.kts')):
            area = 'build_and_automation'
        else:
            area = 'other_files'
        areas[module][area] += 1
        previous = coverage.get('renamed', {}).get(path)
        if scope_paths is not None and (not in_scope(path) or previous is not None and not in_scope(previous)):
            unexpected += 1
            if len(examples) < 12:
                examples.append({'path': path, **({'previous_path': previous} if previous else {})})
    groups = []
    shown = leading_counts(modules, 24)
    for module, count in shown:
        children = leading_counts(directories[module], 8)
        groups.append({'subsystem': module, 'files': count, 'file_kinds': dict(areas[module]),
                       'directories': [{'path': path, 'files': n} for path, n in children],
                       'other_directory_files': count - sum(n for _, n in children)})
    return {'schema': 'gateway.pull-change-review.v1', 'pr': pull, 'base_sha': coverage['base_sha'], 'head_sha': coverage['head_sha'],
            'inventory_complete': coverage['complete'], 'inventory_source': coverage['source'],
            'expected_files': coverage['expected'], 'observed_files': len(paths), 'subsystem_count': len(modules),
            'subsystems': groups, 'other_subsystem_files': len(paths) - sum(n for _, n in shown),
            'scope_review': {'state': 'OBSERVED_PATHS_COMPARED' if scope_paths is not None else 'SCOPE_UNSPECIFIED',
                             'outside_count': unexpected if scope_paths is not None else None, 'examples': examples}}


def fingerprint(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def location(repository, revision, path):
    result = {'path': path, 'sha': revision}
    if (re.fullmatch(r'[\w.-]+/[\w.-]+', repository) and re.fullmatch('[a-f0-9]{40}', revision)
            and not any(part in ('', '.', '..') for part in path.split('/'))):
        result['url'] = f'https://github.com/{repository}/blob/{revision}/{quote(path, safe="/")}'
    return result


def review_changes(job, observation):
    """Inventory-derived findings are advisory. Only the acceptance gate can verify behavior."""
    request = job['request']
    paths, coverage = observation['changed_files'], observation['changed_file_coverage']
    repository = request['repository']
    pull = observation['pr']
    explicit = request.get('review_scope_paths')
    contract = request.get('acceptance', [])
    declared = {path for item in contract for path in item.get('paths', [])}
    scope = explicit or sorted(declared) or None
    result = summarize(paths, coverage, pull, scope)
    scope_kind = 'EXPLICIT' if explicit else 'ACCEPTANCE_PATHS' if declared else 'UNSPECIFIED'
    result['scope_review']['basis'] = scope_kind
    result['repository'] = repository
    result['scope_sha256'] = fingerprint([repository, pull, coverage['base_sha'], scope_kind, scope, contract])
    # Use literal paths and declared behavior contracts. A test-looking filename
    # or a passing workflow cannot establish a behavior-to-test relationship.
    checks = defaultdict(list)
    for item in contract:
        if not item.get('id') or item.get('type', 'SOURCE_CHANGE') not in {'SOURCE_CHANGE', 'BEHAVIOR_VERIFICATION'}:
            continue
        expected = item.get('evidence') or [{'kind': 'behavior_test', 'name': item['id']}]
        if any(e.get('kind') == 'behavior_test' for e in expected):
            for path in item.get('paths', []):
                checks[path].append(item['id'])
    exact = set(scope or ())
    folders = {p.rstrip('/') for p in exact if p.endswith('/')}

    def matches(path):
        return path in exact or any(str(p) in folders for p in PurePosixPath(path).parents)

    counts = Counter()
    sample, mapped, locations = [], set(), []
    head, base = coverage['head_sha'], coverage['base_sha']
    for path in sorted(paths):
        previous = coverage.get('renamed', {}).get(path)
        requirements = set(checks.get(path, ())) | set(checks.get(previous, ()))
        mapped.update(requirements)
        reasons = []
        if scope and (not matches(path) or previous and not matches(previous)):
            reasons.append('OUTSIDE_SCOPE')
        if not requirements and path.lower().endswith(('.java', '.kt', '.py', '.js', '.ts', '.cs', '.cpp', '.c', '.rs', '.go', '.tsx', '.jsx')):
            reasons.append('NO_DECLARED_BEHAVIOR_TEST')
        if len(locations) < 12 or reasons and len(sample) < 32:
            source = location(repository, head, path)
            # The file itself may have been removed. The comparison is pinned
            # to both commits and remains useful for deletions.
            if 'url' in source:
                anchor = hashlib.sha256(path.encode()).hexdigest()
                source['diff_url'] = f'https://github.com/{repository}/compare/{base}...{head}#diff-{anchor}'
            if previous:
                source['previous'] = location(repository, base, previous)
            if len(locations) < 12:
                locations.append(source)
        for reason in reasons:
            counts[reason] += 1
            if len(sample) < 32:
                sample.append({'id': fingerprint([result['scope_sha256'], reason, path, previous]),
                               'reason': reason, 'source': source})
    result.update(source_locations=locations, behavior_requirements=sorted(mapped),
                  findings={'count': sum(counts.values()), 'counts': dict(counts), 'items': sample,
                            'truncated': sum(counts.values()) > len(sample), 'completion_authority': False})
    return result


def record_findings(data, observation):
    """Only a full comparison within the same scope can retire an outstanding finding."""
    review = observation.get('change_review') or {}
    if (review.get('inventory_complete') is not True or not review.get('scope_sha256')
            or review.get('pr') != data.get('pr') or review.get('head_sha') != data.get('head_sha')
            or review.get('base_sha') != observation.get('base_sha')):
        return None
    previous = data.get('review_history') or {}
    if previous.get('scope_sha256') != review['scope_sha256']:
        previous = {}
    digest = fingerprint([review['scope_sha256'], review['head_sha'], review['findings']])
    if previous.get('digest') == digest:
        return None
    findings = review['findings']
    ids = {item['id'] for item in findings['items']}
    prior = set(previous.get('outstanding', []))
    # A missing sample cannot resolve an issue in an omitted part of a large PR.
    comparable = not findings['truncated']
    result = {'scope_sha256': review['scope_sha256'], 'digest': digest, 'head_sha': review['head_sha'],
              'previous_head': previous.get('head_sha'), 'outstanding_count': findings['count'],
              'outstanding': sorted(ids), 'continuing': sorted(ids & prior),
              'new': sorted(ids - prior) if not previous.get('truncated') else None,
              'addressed': sorted(prior - ids) if comparable else None,
              'truncated': findings['truncated'], 'completion_authority': False}
    data['review_history'] = result
    return result


def current_review(data, verification=None):
    readiness = data.get('readiness') or {}
    review = readiness.get('change_review')
    if (not isinstance(review, dict) or review.get('pr') != data.get('pr') or review.get('head_sha') != data.get('head_sha')
            or review.get('base_sha') != readiness.get('base_sha')):
        return None
    if 'findings' not in review:
        return review
    result = dict(review)
    history = data.get('review_history') or {}
    if (review['inventory_complete'] and history.get('scope_sha256') == review['scope_sha256']
            and history.get('head_sha') == review['head_sha']):
        result['finding_history'] = history
    verification = verification if verification is not None else data.get('completion_verification') or {}
    verified = {item['id'] for item in verification.get('requirements', [])
                if item.get('head_sha') == review['head_sha'] and item.get('status') == 'BEHAVIOR_VERIFIED'
                and item.get('receipt_ids')}
    mapped = set(review['behavior_requirements'])
    result['behavior_review'] = {'verified': sorted(mapped & verified), 'missing_current_test_evidence': sorted(mapped - verified),
                                 'completion_authority': False}
    return result
