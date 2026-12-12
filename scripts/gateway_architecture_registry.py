"""Query the declared Gateway architecture dependencies and map a Git change to affected requirements."""
import argparse
from collections import defaultdict, deque
from graphlib import CycleError, TopologicalSorter
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

from resolve_validation_base import exact_commit

LEDGER = 'docs/architecture/gateway-20-intelligence-10.json'


def registry(document):
    components = document['components']
    evidence = document['host_evidence']
    result = {}
    for area in document['areas'].values():
        for row in area['requirements']:
            key = row['id']
            if key in result:
                raise ValueError(f'Duplicate requirement {key}')
            owner = components[row['component']]
            cases = [evidence[case] for case in row['evidence']]
            sources = {owner['source'], *(path for case in cases for path in case['sha256'])}
            tests = {owner['test_suite'], *(case['test'] for case in cases)}
            result[key] = {'subsystem': area.get('area', key[:-2]), 'criterion': row['criterion'], 'component': row['component'], 'source': owner['source'],
                           'depends_on': sorted(row['depends_on']), 'status': row['status'],
                           'evidence_ids': sorted(row['evidence']), 'paths': sorted(sources | tests),
                           'tests': sorted(tests)}
    for key, row in result.items():
        unknown = set(row['depends_on']) - result.keys()
        if unknown:
            raise ValueError(f'{key} depends on unknown requirements {sorted(unknown)}')
    try:
        TopologicalSorter({key: row['depends_on'] for key, row in result.items()}).prepare()
    except CycleError as error:
        raise ValueError(f'Cyclic requirement prerequisites: {error.args[1]}') from error
    return result


def ownership(rows, boundaries=None):
    """Index the explicit primary components separately from shared sources of evidence."""
    areas, sources, symbols, mutations = {}, defaultdict(list), {}, {}
    for key, row in sorted(rows.items()):
        group = key[:-2]
        owner = row['component']
        source = row['source']
        if not group or not key[-2:].isdigit() or not owner or not source:
            raise ValueError('Missing engineering requirement owner')
        area = areas.setdefault(group, {'name': row['subsystem'], 'owners': {}})
        component = area['owners'].setdefault(owner, {'source': source, 'requirements': []})
        if component['source'] != source or area['name'] != row['subsystem']:
            raise ValueError('Inconsistent subsystem or component ownership')
        component['requirements'].append(key)
        sources[source].append(key)
    for owner in (boundaries or {}).get('owners', []):
        symbol, path = owner['symbol'], owner['path']
        if symbol in symbols or not symbol or not path or not owner['authority']:
            raise ValueError('Ambiguous canonical state owner')
        symbols[symbol] = {'path': path, 'authority': owner['authority'], 'requirements': sources.get(path, [])}
        for mutation in owner['exclusive_mutations']:
            if not mutation or mutation in mutations:
                raise ValueError('Ambiguous exclusive mutation owner')
            mutations[mutation] = symbol
    return {'schema': 'gateway.architecture-ownership.v1', 'subsystems': areas,
            'requirements_by_primary_source': dict(sorted(sources.items())),
            'state_owners': symbols, 'exclusive_mutations': mutations}


def owner_changes(before, after):
    """Attach explicit handoffs even if both owners depend on the same files."""
    def primary(rows, key):
        return {field: rows[key][field] for field in ('component', 'source')} if key in rows else None
    return [{'requirement': key, 'before': primary(before, key), 'after': primary(after, key)}
            for key in sorted(before.keys() | after.keys()) if primary(before, key) != primary(after, key)]


def impact(before, after, changed_paths):
    changed = set(changed_paths)
    direct = set()
    mapped = set()
    downstream = defaultdict(set)
    for rows in (before, after):
        for key, row in rows.items():
            paths = changed.intersection(row['paths'])
            mapped.update(paths)
            if paths or before.get(key) != after.get(key):
                direct.add(key)
            for dependency in row['depends_on']:
                downstream[dependency].add(key)
    affected = direct.copy()
    pending = deque(direct)
    while pending:
        key = pending.popleft()
        for child in downstream[key] - affected:
            affected.add(child)
            pending.append(child)
    suites = {test for key in affected if key in after for test in after[key]['tests']}
    return {'owner_changes': owner_changes(before, after), 'direct_requirements': sorted(direct), 'dependent_requirements': sorted(affected - direct),
            'retired_requirements': sorted(affected - after.keys()), 'candidate_test_paths': sorted(suites),
            'changed_mapped_paths': sorted(mapped), 'unmapped_paths': sorted(changed - mapped - {LEDGER})}


def read_registry(root, revision):
    paths = subprocess.check_output(['git', 'ls-tree', '--name-only', revision, '--', LEDGER], cwd=root)
    if not paths:
        return {}
    data = subprocess.check_output(['git', 'show', revision + ':' + LEDGER], cwd=root)
    return registry(json.loads(data))


def evidence_freshness(document, read_source):
    """Compare recorded hashes without manufacturing a new execution outcome."""
    observed = {}
    records = {}
    for key, item in document['host_evidence'].items():
        changed, missing, invalid = [], [], []
        bindings = item['sha256']
        for path, expected in bindings.items():
            if (not isinstance(expected, str) or not re.fullmatch(r'[a-f0-9]{64}', expected)
                    or Path(path).is_absolute() or '..' in Path(path).parts):
                invalid.append(path)
                continue
            if path not in observed:
                raw = read_source(path)
                observed[path] = hashlib.sha256(raw).hexdigest() if raw is not None else None
            if observed[path] is None:
                missing.append(path)
            elif observed[path] != expected:
                changed.append(path)
        state = ('INVALID_BINDING' if invalid else 'SOURCE_UNAVAILABLE' if missing else
                 'HISTORICAL_SOURCE' if changed else 'CURRENT_SOURCE')
        records[key] = {'source_binding': state, 'changed_paths': sorted(changed),
                        'missing_paths': sorted(missing), 'invalid_paths': sorted(invalid),
                        'execution_receipt': item.get('execution_receipt'),
                        'scope': item.get('scope'), 'kind': item.get('kind')}
    requirements = {}
    for area in document['areas'].values():
        for row in area['requirements']:
            listed = row['evidence']
            requirements[row['id']] = {'listed_evidence_ids': sorted(listed),
                'current_source_evidence_ids': sorted(key for key in listed
                    if records[key]['source_binding'] == 'CURRENT_SOURCE'),
                'noncurrent_source_evidence_ids': sorted(key for key in listed
                    if records[key]['source_binding'] != 'CURRENT_SOURCE')}
    counts = {state: sum(row['source_binding'] == state for row in records.values())
              for state in ('CURRENT_SOURCE', 'HISTORICAL_SOURCE', 'SOURCE_UNAVAILABLE', 'INVALID_BINDING')}
    return {'scope': 'Hash comparison only; no test is executed and no qualification status is advanced.',
            'record_counts': counts, 'requirements_with_listed_evidence': sum(bool(row['listed_evidence_ids'])
                for row in requirements.values()),
            'requirements_with_current_source_evidence': sum(bool(row['current_source_evidence_ids'])
                for row in requirements.values()), 'records': records, 'requirements': requirements}


def report(root, base, *, staged=False):
    candidate = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    candidate = exact_commit(candidate, root)
    target = subprocess.check_output(['git', 'write-tree'] if staged else ['git', 'rev-parse', candidate + '^{tree}'],
                                     cwd=root, text=True).strip()
    current = read_registry(root, target)
    result = {'candidate_commit': None if staged else candidate, 'candidate_tree': target,
              'parent_commit': candidate if staged else None, 'requirements': current}
    if current:
        document = json.loads(subprocess.check_output(['git', 'show', target + ':' + LEDGER], cwd=root))
        def read_source(path):
            value = subprocess.run(['git', 'cat-file', 'blob', target + ':' + path], cwd=root, capture_output=True)
            return value.stdout if value.returncode == 0 else None
        policy = read_source('docs/architecture/authority-boundaries.json')
        result['ownership'] = ownership(current, json.loads(policy) if policy is not None else None)
        result['evidence_freshness'] = evidence_freshness(document, read_source)
    if base is not None:
        base = exact_commit(base, root)
        data = subprocess.check_output(['git', 'diff', '--name-only', '-z', '--no-renames', base, target, '--'], cwd=root)
        changed = [os.fsdecode(path) for path in data.split(b'\0') if path]
        result.update(base_commit=base, impact=impact(read_registry(root, base), current, changed))
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--base', help='Compare both revisions of the registry against this full commit SHA')
    parser.add_argument('--staged', action='store_true', help='Use the index and default to HEAD as the comparison base')
    parser.add_argument('--output', type=Path)
    args = parser.parse_args()
    base = args.base
    if base is None and args.staged:
        base = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
    value = json.dumps(report(Path.cwd(), base, staged=args.staged), indent=2) + '\n'
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(value, encoding='utf-8', newline='\n')
    else:
        print(value, end='')
