"""Affected-test navigation using existing source and compiler evidence owners."""
import hashlib
import json

from v14.code_graph.engine import is_test


def select(backend, job, action):
    from v14.engineering_workspace_checks import catalog, retained_candidate
    data = job['data']
    candidate = action.get('candidate_check_id')
    if candidate is not None and 'paths' in action:
        raise ValueError('Select changed paths or one retained candidate')
    paths = ([row['path'] for row in retained_candidate(backend, job, candidate)]
             if candidate is not None else action.get('paths'))
    tree = data['tree']
    if (not isinstance(paths, list) or not 1 <= len(paths) <= 60
            or any(not isinstance(path, str) for path in paths) or len(set(paths)) != len(paths)
            or any(path not in tree for path in paths) and candidate is None):
        raise ValueError('Affected-test selection requires 1–60 distinct observed source paths')
    paths = sorted(paths)
    policy, checks = catalog(job)
    eligible = {path for path, row in tree.items()
                if row.get('mode') in {'100644', '100755'} and is_test(path)
                and path.endswith(('.py', '.kt', '.java'))}
    selected = {path: {'path': path, 'reasons': ['CHANGED_TEST'], 'confidence': 'EXACT_PATH'}
                for path in paths if path in eligible}
    available = getattr(backend, 'recall_test_impact', None)
    impact = available(job, [path for path in paths if path in tree]) if callable(available) else {
        'status': 'UNAVAILABLE', 'reason': 'INDEX_NOT_READY'}
    source_valid = (isinstance(impact, dict) and impact.get('status') == 'FOUND'
                    and impact.get('source_sha') == data['head_sha'])
    if not source_valid:
        impact = {'status': 'UNAVAILABLE', 'reason': 'INDEX_NOT_READY_OR_REVISION_MISMATCH', 'unindexed_paths': paths}
    unindexed = sorted(set(paths) - tree.keys() | set(impact.get('unindexed_paths', [])))
    for row in impact.get('tests', []):
        if isinstance(row, dict) and row.get('path') in eligible:
            selected.setdefault(row['path'], {'path': row['path'], 'reasons': [], 'confidence': 'SOURCE_CANDIDATE'})[
                'reasons'].append('INDEXED_DEPENDENCY')
    compiler = impact.get('compiler_impact', {})
    if not isinstance(compiler, dict):
        compiler = {}
    compiler_valid = (isinstance(compiler, dict) and compiler.get('status') == 'COMPILER_BACKED'
                      and compiler.get('source_sha') == data['head_sha'])
    if compiler_valid:
        for row in compiler.get('tests', []):
            if (not isinstance(row, dict) or row.get('path') not in eligible
                    or tree[row['path']]['sha'] != row.get('blob_sha')):
                continue
            relationships = row.get('relationships', [])
            relationships = relationships if isinstance(relationships, list) else []
            confidence = ('JVM_POSSIBLE_DISPATCH' if any(isinstance(edge, dict) and edge.get('confidence') == 'JVM_POSSIBLE_DISPATCH'
                          for edge in relationships) else compiler.get('confidence', 'JVM_INVOKE_INSTRUCTION'))
            item = selected.setdefault(row['path'], {'path': row['path'], 'reasons': [], 'confidence': confidence})
            item['reasons'].append('COMPILER_CALL_PATH')
            item['compiler_call_chain'] = row.get('chain', [])[:5]
            item['compiler_confidence'] = confidence
            item['runtime_receiver'] = 'UNOBSERVED'
            item['compiler_relationships'] = []
            used = 0
            for edge in relationships[:4]:
                if not isinstance(edge, dict):
                    continue
                observed = {key: edge[key] for key in ('source', 'target', 'declared_target', 'confidence', 'invocation') if key in edge}
                size = len(json.dumps(observed, separators=(',', ':')).encode())
                if used + size > 4096:
                    break
                item['compiler_relationships'].append(observed)
                used += size
            item['compiler_chain_truncated'] = len(row.get('chain', [])) > 5 or len(item['compiler_relationships']) < len(relationships)
    changed_tests = sorted(path for path in paths if path in eligible)
    # A filename convention is an explicit weak candidate when dependency
    # indexing is unavailable; it cannot become evidence that behavior is tested.
    for path in paths:
        if path in eligible:
            continue
        stem = path.rsplit('/', 1)[-1].rsplit('.', 1)[0].casefold()
        names = {('test_' + stem), (stem + '_test'), (stem + 'test'), (stem + 'tests')}
        for test in sorted(eligible):
            if test.rsplit('/', 1)[-1].rsplit('.', 1)[0].casefold() in names:
                selected.setdefault(test, {'path': test, 'reasons': [], 'confidence': 'FILENAME_CANDIDATE'})[
                    'reasons'].append('FILENAME_CONVENTION')
    rows = sorted(selected.values(), key=lambda row: ('COMPILER_CALL_PATH' not in row['reasons'],
        'CHANGED_TEST' not in row['reasons'], 'INDEXED_DEPENDENCY' not in row['reasons'], row['path']))
    for row in rows:
        row['reasons'] = sorted(set(row['reasons']))
        row['blob_sha'] = tree[row['path']]['sha']
    binding = hashlib.sha256(json.dumps([data['head_sha'], policy, paths, candidate, rows], sort_keys=True).encode()).hexdigest()
    cursor = action.get('cursor')
    offset = 0
    if cursor is not None:
        if (not isinstance(cursor, dict) or set(cursor) != {'binding', 'offset'} or cursor['binding'] != binding
                or type(cursor['offset']) is not int or not 0 <= cursor['offset'] <= len(rows)):
            raise ValueError('Affected-test cursor belongs to another candidate, policy or source observation')
        offset = cursor['offset']
    end = min(offset + 100, len(rows))
    page = rows[offset:end]
    return {'selection_id': binding, 'source_sha': data['head_sha'], 'policy_sha256': policy,
            'changed_paths': paths, 'changed_tests': changed_tests, 'test_candidates': page,
            'total_candidates': len(rows), 'omitted_candidates': len(rows) - len(page), 'unindexed_paths': unindexed,
            'next_cursor': {'binding': binding, 'offset': end} if end < len(rows) else None,
            'dependency_status': impact.get('status'),
            'index_coverage_complete': (impact.get('graph') or {}).get('coverage_complete') is True,
            'compiler_status': compiler.get('status', 'UNAVAILABLE') if compiler_valid else 'UNAVAILABLE',
            'compiler_scope': compiler.get('qualification') if compiler_valid else None,
            'compiler_source_receipt': {key: compiler[key] for key in ('source_sha', 'artifact_id', 'artifact_sha256',
                'analyzed_sha', 'tree_sha', 'index_schema', 'run_id', 'run_attempt') if key in compiler} if compiler_valid else None,
            'dependency_truncated': impact.get('truncated', False) or compiler.get('truncated', False),
            'candidate_coverage': 'CANDIDATES_FOUND' if rows else 'NO_MATCHING_TESTS_OBSERVED',
            'behavior_coverage': 'NOT_ESTABLISHED', 'test_execution': 'NOT_RUN',
            'required_ci_unchanged': True, 'full_validation_required': True,
            'approved_test_check_indices': [row['index'] for row in checks if 'run_test' in row['capabilities']],
            'next_action': {'action': 'discover_tests', 'head_sha': data['head_sha'],
                            'paths': [row['path'] for row in page]} if page else {'action': 'checks', 'head_sha': data['head_sha']}}
