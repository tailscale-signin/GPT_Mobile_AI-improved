"""Source-bound directory, build-boundary, package and declared-owner summaries.

These are observations of the selected Git tree, never build, access, review or
runtime authority. CODEOWNERS follows the documented GitHub subset; unsupported
syntax is retained as an omission rather than silently treated as no ownership.
"""
from collections import Counter, defaultdict
from fnmatch import fnmatchcase
import hashlib
import json
import posixpath
import re
from urllib.parse import quote

from v14.github_origins import GitHubOrigins


CODEOWNERS_FILES = ('.github/CODEOWNERS', 'CODEOWNERS', 'docs/CODEOWNERS')
BUILD_MARKERS = frozenset({'build.gradle', 'build.gradle.kts', 'pom.xml', 'package.json',
                           'pyproject.toml', 'setup.py', 'Cargo.toml', 'CMakeLists.txt'})
MAX_OWNER_RULES = 2000
MAX_OWNER_PATTERN = 512
MAX_SAMPLES = 6


def parse_codeowners(text):
    rules, omissions = [], []
    for line, original in enumerate(text.splitlines(), 1):
        content = original.split('#', 1)[0].strip()
        if not content:
            continue
        parts = content.split()
        pattern, owners = parts[0], parts[1:]
        if len(rules) >= MAX_OWNER_RULES:
            omissions.append({'line': line, 'reason': 'RULE_LIMIT'})
            break
        if (len(pattern) > MAX_OWNER_PATTERN or pattern.startswith('!') or
                any(c in pattern for c in '\\[]') or '//' in pattern or
                any(p in {'.', '..'} for p in pattern.split('/')) or
                not pattern.strip('/') or pattern.count('*') > 64 or
                any(ord(c) < 32 for c in content)):
            omissions.append({'line': line, 'reason': 'UNSUPPORTED_PATTERN'})
        elif len(owners) > 32 or any(not re.fullmatch(
                r'@[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)?|[^\s@]+@[^\s@]+\.[^\s@]+', owner) for owner in owners):
            omissions.append({'line': line, 'reason': 'UNSUPPORTED_OWNER'})
        else:
            rules.append({'pattern': pattern, 'owners': list(dict.fromkeys(owners)), 'line': line})
        if len(omissions) >= 100:
            omissions.append({'line': line, 'reason': 'OMISSION_LIMIT'})
            break
    return {'rules': rules, 'omissions': omissions, 'complete': not omissions}


def pattern_matches(pattern, path):
    """Match bounded path components without regex backtracking across slashes."""
    directory = pattern.endswith('/')
    body = pattern.strip('/')
    pieces, target = body.split('/'), path.split('/')
    if '/' not in body and not pattern.startswith('/'):
        values = target[:-1] if directory else target if not any(c in body for c in '*?') else target[-1:]
        return any(fnmatchcase(part, body) for part in values)
    # A literal final component can be a directory; a final wildcard such as
    # docs/* matches only that level, as documented for CODEOWNERS.
    descendants = directory or not any(c in pieces[-1] for c in '*?')
    ends = range(1, len(target)) if directory else range(1, len(target) + 1) if descendants else (len(target),)
    accepted = {0}
    for number, piece in enumerate(pieces):
        if piece == '**':
            minimum = 1 if number == len(pieces) - 1 and number else 0
            accepted = set(range(min(accepted) + minimum, len(target) + 1)) if accepted else set()
        else:
            accepted = {offset + 1 for offset in accepted if offset < len(target) and fnmatchcase(target[offset], piece)}
        if not accepted:
            return False
    return any(end in accepted for end in ends)


def identifier(kind, *parts):
    raw = json.dumps([kind, *parts], ensure_ascii=False, separators=(',', ':')).encode()
    return 'hierarchy:' + hashlib.sha256(raw).hexdigest()[:32]


def source(snapshot, path, line=1):
    return {'path': path, 'line': line, 'blob_sha': snapshot['manifest'][path]['sha'],
            'commit_sha': snapshot['sha'], 'repository': snapshot['repository'],
            'url': GitHubOrigins.from_endpoint(snapshot.get('github_host')).web + '/' + snapshot['repository'] + '/blob/' + snapshot['sha'] + '/' + quote(path, safe='/') + '#L' + str(line)}


def parents(path):
    current = posixpath.dirname(path)
    while current:
        yield current
        current = posixpath.dirname(current)
    yield '.'


def package_for(path, fragment, manifest):
    if fragment.get('package'):
        return fragment['package'], 'SOURCE_DECLARATION'
    if fragment.get('language') != 'python':
        return None, None
    current, parts = posixpath.dirname(path), []
    while current and current + '/__init__.py' in manifest:
        parts.append(posixpath.basename(current))
        current = posixpath.dirname(current)
    return ('.'.join(reversed(parts)), 'PYTHON_PACKAGE_PATH') if parts else (None, None)


def summarize(graph):
    snapshot = graph.snapshot
    manifest, fragments = snapshot['manifest'], snapshot['fragments']
    coverage = graph.metadata()
    directories, markers = {}, defaultdict(list)
    for path in sorted(manifest):
        if posixpath.basename(path) in BUILD_MARKERS:
            markers[posixpath.dirname(path) or '.'].append(path)
        for parent in parents(path):
            directories.setdefault(parent, {'id': identifier('directory', parent), 'kind': 'directory', 'path': parent,
                'parent_id': identifier('directory', posixpath.dirname(parent) or '.') if parent != '.' else None,
                'file_count': 0, 'symbol_count': 0, 'file_statuses': Counter(), 'languages': Counter()})
    directories.setdefault('.', {'id': identifier('directory', '.'), 'kind': 'directory', 'path': '.', 'parent_id': None,
                                  'file_count': 0, 'symbol_count': 0, 'file_statuses': Counter(), 'languages': Counter()})
    modules = {path: {'id': identifier('module', path), 'kind': 'module', 'path': path,
                     'directory_id': identifier('directory', path), 'boundary_sources': [source(snapshot, p) for p in values],
                     'confidence': 'BUILD_FILE_BOUNDARY_CANDIDATE', 'file_count': 0, 'symbol_count': 0,
                     'build_executed': False} for path, values in sorted(markers.items())}
    for path, module in modules.items():
        ancestor = next((p for p in parents(path) if p != path and p in modules), None) if path != '.' else None
        module['parent_id'] = modules[ancestor]['id'] if ancestor is not None else None
    owner_path = next((path for path in CODEOWNERS_FILES if path in manifest), None)
    owner_fragment = fragments.get(owner_path, {})
    ownership = (owner_fragment.get('ownership') if owner_fragment.get('parser') == 'github.codeowners.source'
                 and owner_fragment.get('status') in {'indexed', 'partial'} else None)
    owner_state = ('INDEXED_SOURCE_RULES' if ownership and ownership['complete'] else 'INCOMPLETE_SOURCE_RULES'
                   if ownership else 'UNAVAILABLE' if owner_fragment else 'NOT_INDEXED' if owner_path else 'NOT_OBSERVED')
    if owner_path and owner_path != CODEOWNERS_FILES[0] and not coverage['tree_complete']:
        owner_state = 'UNCONFIRMED_FILE_PRIORITY'
    ownership_info = {'status': owner_state, 'source': source(snapshot, owner_path) if owner_path else None,
                      'rules': len(ownership['rules']) if ownership else 0,
                      'omissions': ownership['omissions'] if ownership else [],
                      'permissions_verified': False, 'grants_authority': False,
                      'scope': 'Selected revision; PR review policy requires the separately observed base revision'}
    packages, files, files_by_path = {}, [], {}
    symbols = defaultdict(list)
    for node in graph.nodes.values():
        if node['kind'] != 'file':
            symbols[node['path']].append(node)
    for path in sorted(manifest):
        fragment = fragments.get(path, {})
        status = fragment.get('status', 'pending')
        language = fragment.get('language', 'unknown')
        file_symbols = symbols[path]
        for parent in parents(path):
            directory = directories[parent]
            directory['file_count'] += 1
            directory['symbol_count'] += len(file_symbols)
            directory['file_statuses'][status] += 1
            directory['languages'][language] += 1
        module_path = next((parent for parent in parents(path) if parent in modules), None)
        module = modules.get(module_path)
        if module:
            module['file_count'] += 1
            module['symbol_count'] += len(file_symbols)
        package, basis = package_for(path, fragment, manifest)
        package_id = None
        if package:
            package_id = identifier('package', module_path, language, package)
            record = packages.setdefault(package_id, {'id': package_id, 'kind': 'package', 'name': package,
                'module_id': module['id'] if module else None, 'language': language, 'basis': basis,
                'file_count': 0, 'symbol_count': 0, 'source_samples': [], 'omitted_sources': 0})
            record['file_count'] += 1
            record['symbol_count'] += len(file_symbols)
            if len(record['source_samples']) < MAX_SAMPLES:
                record['source_samples'].append(source(snapshot, path))
            else:
                record['omitted_sources'] += 1
        matched = next((rule for rule in reversed(ownership['rules']) if pattern_matches(rule['pattern'], path)), None) if ownership else None
        record = {'id': identifier('file', path), 'kind': 'file', 'path': path,
                  'parent_id': identifier('directory', posixpath.dirname(path) or '.'),
                  'module_id': module['id'] if module else None, 'package_id': package_id,
                  'source': source(snapshot, path), 'status': status, 'language': language,
                  'symbol_count': len(file_symbols), 'symbol_samples': [
                      {'id': node['id'], 'name': node['qualified'], 'kind': node['kind'], 'line': node['line'], 'end_line': node['end_line']}
                      for node in file_symbols[:MAX_SAMPLES]], 'omitted_symbols': max(0, len(file_symbols) - MAX_SAMPLES),
                  'ownership_status': owner_state, 'declared_owners': matched['owners'] if matched else [],
                  'owner_source': source(snapshot, owner_path, matched['line']) if matched else None}
        files.append(record)
        files_by_path[path] = record
    relationships = {}
    for edge in graph.edges:
        left, right = graph.nodes[edge['source']], graph.nodes[edge['target']]
        if left['path'] == right['path'] or edge['relation'] == 'contains':
            continue
        for relation, key in (('module_dependency', 'module_id'), ('package_dependency', 'package_id')):
            a, b = files_by_path[left['path']][key], files_by_path[right['path']][key]
            if not a or not b or a == b:
                continue
            record = relationships.setdefault((relation, a, b), {'id': identifier(relation, a, b), 'kind': 'dependency',
                'relation': relation, 'source_id': a, 'target_id': b, 'relationships': Counter(), 'confidence_counts': Counter(),
                'evidence_samples': [], 'omitted_evidence': 0, 'runtime_verified': False})
            record['relationships'][edge['relation']] += 1
            record['confidence_counts'][edge['confidence']] += 1
            if len(record['evidence_samples']) < MAX_SAMPLES:
                record['evidence_samples'].append({'source': source(snapshot, left['path'], edge.get('line', left['line'])),
                    'target': source(snapshot, right['path'], right['line']), 'relation': edge['relation'],
                    'confidence': edge['confidence'], 'method': edge.get('method', 'source_extraction')})
            else:
                record['omitted_evidence'] += 1
    records = [directories[path] for path in sorted(directories, key=lambda p: (0 if p == '.' else p.count('/') + 1, p))]
    records.extend(modules.values())
    records.extend(sorted(packages.values(), key=lambda r: (r['language'], r['name'], r['id'])))
    records.extend(files)
    records.extend(relationships[key] for key in sorted(relationships))
    return {'records': records, 'totals': dict(Counter(row['kind'] for row in records)),
            'ownership': ownership_info, 'runtime_verified': False, 'grants_authority': False,
            'boundary_method': 'Nearest ancestor containing a recognized build file; source candidate, not an evaluated build model',
            'coverage': coverage}
