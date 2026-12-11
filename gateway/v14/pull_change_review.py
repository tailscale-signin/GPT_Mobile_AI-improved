"""Bounded structural review of a PR's observed, revision-bound path inventory."""
from collections import Counter, defaultdict
from pathlib import PurePosixPath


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


def current_review(data):
    review = (data.get('readiness') or {}).get('change_review')
    if (isinstance(review, dict) and review.get('pr') == data.get('pr') and review.get('head_sha') == data.get('head_sha')
            and review.get('base_sha') == data['readiness'].get('base_sha')):
        return review
    return None
