"""Query the declared Gateway architecture dependencies and map a Git change to affected requirements."""
import argparse
from collections import defaultdict, deque
from graphlib import CycleError, TopologicalSorter
import json
import os
from pathlib import Path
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
            result[key] = {'criterion': row['criterion'], 'component': row['component'], 'source': owner['source'],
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
    return {'direct_requirements': sorted(direct), 'dependent_requirements': sorted(affected - direct),
            'retired_requirements': sorted(affected - after.keys()), 'candidate_test_paths': sorted(suites),
            'changed_mapped_paths': sorted(mapped), 'unmapped_paths': sorted(changed - mapped - {LEDGER})}


def read_registry(root, revision):
    paths = subprocess.check_output(['git', 'ls-tree', '--name-only', revision, '--', LEDGER], cwd=root)
    if not paths:
        return {}
    data = subprocess.check_output(['git', 'show', revision + ':' + LEDGER], cwd=root)
    return registry(json.loads(data))


def report(root, base, *, staged=False):
    candidate = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True).strip()
    candidate = exact_commit(candidate, root)
    target = subprocess.check_output(['git', 'write-tree'] if staged else ['git', 'rev-parse', candidate + '^{tree}'],
                                     cwd=root, text=True).strip()
    current = read_registry(root, target)
    result = {'candidate_commit': None if staged else candidate, 'candidate_tree': target,
              'parent_commit': candidate if staged else None, 'requirements': current}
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
