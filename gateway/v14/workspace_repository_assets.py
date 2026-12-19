"""Inspect external-source declarations without fetching or executing them."""
import configparser
import hashlib
import ipaddress
import json
import re
import shlex
import tomllib
from urllib.parse import urlsplit

from v14.engineering_backend import safe_path
from v14.engineering_workspace import load_file
from v14.execution_binding import canonical

MANIFESTS = {'package.json': 'npm', 'package-lock.json': 'npm-lock', 'yarn.lock': 'yarn-lock',
             'pnpm-lock.yaml': 'pnpm-lock', 'pyproject.toml': 'python', 'requirements.txt': 'pip',
             'poetry.lock': 'poetry-lock', 'uv.lock': 'uv-lock', 'Cargo.toml': 'cargo', 'Cargo.lock': 'cargo-lock',
             'go.mod': 'go', 'go.sum': 'go-lock', 'Gemfile': 'ruby', 'Gemfile.lock': 'ruby-lock',
             'build.gradle': 'gradle', 'build.gradle.kts': 'gradle', 'settings.gradle': 'gradle',
             'settings.gradle.kts': 'gradle', 'libs.versions.toml': 'gradle-catalog', 'pom.xml': 'maven',
             'composer.json': 'composer', 'composer.lock': 'composer-lock', 'packages.lock.json': 'nuget-lock'}
MAX_DOCUMENT = 256 * 1024
MAX_ROWS = 10000
MAX_PREVIEW = 12000
URI_SCHEMES = {'https', 'http', 'ssh', 'git', 'git+https', 'git+ssh', 'file', 'ftp', 'ftps', 'sftp'}


def _host(value):
    # Reject ambiguous authority encodings instead of reflecting them as a
    # hostname. Percent-encoded userinfo is not a DNS name or an IP address.
    if not value or '%' in value or len(value) > 253:
        return False
    try:
        ipaddress.ip_address(value)
        return True
    except ValueError:
        return bool(re.fullmatch(r'[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?'
                                 r'(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*\.?', value))


def remote(value):
    """Expose only a repository location; credentials, query and fragment stay private."""
    if not isinstance(value, str) or len(value) > 4000 or any(ord(char) < 32 for char in value):
        return {'kind': 'INVALID_DECLARATION'}
    if value.startswith(('../', './')):
        path = value.split('?', 1)[0].split('#', 1)[0]
        return {'kind': 'RELATIVE_REPOSITORY', 'path': path[:400], 'resolved': False,
                'query_or_fragment_omitted': path != value}
    # Drive-relative Windows paths also carry private local directory names.
    # A single-letter SCP hostname is ambiguous, so keep either form private.
    if re.match(r'^[A-Za-z]:', value):
        return {'kind': 'UNSUPPORTED_OR_LOCAL_REFERENCE', 'sha256': hashlib.sha256(value.encode()).hexdigest()}
    if '://' not in value and value.partition(':')[0].lower() in URI_SCHEMES:
        return {'kind': 'INVALID_DECLARATION'}
    scp = re.fullmatch(r'(?:[^/@:]+@)?([A-Za-z0-9.-]+):([^\s]+)', value)
    if scp and '://' not in value:
        if not _host(scp[1]):
            return {'kind': 'INVALID_DECLARATION'}
        return {'kind': 'SSH_REPOSITORY', 'host': scp[1], 'path': scp[2].split('?', 1)[0].split('#', 1)[0][:400]}
    try:
        parsed = urlsplit(value)
        hostname, port = parsed.hostname, parsed.port
    except ValueError:
        return {'kind': 'INVALID_DECLARATION'}
    if parsed.scheme not in {'https', 'http', 'ssh', 'git', 'git+https', 'git+ssh'} or not hostname:
        return {'kind': 'UNSUPPORTED_OR_LOCAL_REFERENCE', 'sha256': hashlib.sha256(value.encode()).hexdigest()}
    if not _host(hostname):
        return {'kind': 'INVALID_DECLARATION'}
    return {'kind': 'REMOTE_REPOSITORY', 'scheme': parsed.scheme, 'host': hostname, 'port': port,
            'path': parsed.path[:400], 'credentials_omitted': parsed.username is not None or parsed.password is not None,
            'query_or_fragment_omitted': bool(parsed.query or parsed.fragment)}


def specification(value):
    if not isinstance(value, str):
        raise ValueError('Dependency specifications must be strings')
    if '://' in value or re.match(r'[^/@:]+@[^:]+:', value):
        # PEP 508 adds a package name before " @ "; it is not URL authority.
        location = value.split(' @ ', 1)[-1].strip()
        if location.startswith('@ '):
            location = location[2:].strip()
        return {'kind': 'REMOTE_REFERENCE', 'location': remote(location)}
    if re.fullmatch(r'[A-Za-z0-9_.<>=!~^*+,; ()\[\]-]{1,500}', value):
        return {'kind': 'DECLARED_VERSION', 'value': value}
    return {'kind': 'UNPARSED_SPECIFICATION', 'sha256': hashlib.sha256(value.encode()).hexdigest(),
            'characters': len(value)}


def classify(path, entry):
    if entry.get('mode') == '160000':
        return 'submodule'
    if entry.get('mode') not in {'100644', '100755'}:
        return None
    name = path.rsplit('/', 1)[-1]
    return ('submodule_configuration' if path == '.gitmodules' else
            'lfs_configuration' if path == '.lfsconfig' else
            'lfs_attributes' if name == '.gitattributes' else
            'dependency_manifest' if name in MANIFESTS else None)


def document(backend, job, path):
    safe_path(path)
    source = load_file(backend, job, path)
    if len(source['content'].encode()) > MAX_DOCUMENT:
        raise ValueError('Dependency declaration exceeds the bounded inspection allowance')
    return source


def submodules(backend, job):
    tree = job['data']['tree']
    definitions, source = {}, None
    if '.gitmodules' in tree:
        source = document(backend, job, '.gitmodules')
        config = configparser.ConfigParser(interpolation=None, strict=True)
        try:
            config.read_string(source['content'])
        except configparser.Error as error:
            raise ValueError('The pinned .gitmodules declaration is malformed') from error
        if config.defaults():
            raise ValueError('Submodule declarations cannot inherit default directives')
        for section in config.sections():
            match = re.fullmatch(r'submodule "([^\r\n]{1,400})"', section)
            if not match:
                continue
            path = safe_path(config.get(section, 'path', fallback=''))
            if path in definitions:
                raise ValueError('Duplicate submodule path declaration')
            definitions[path] = {'module': match[1], 'location': remote(config.get(section, 'url', fallback='')),
                                 'custom_update_defined': config.get(section, 'update', fallback='').startswith('!')}
    paths = sorted(set(definitions) | {path for path, row in tree.items() if row.get('mode') == '160000'})
    rows = []
    for path in paths:
        entry = tree.get(path, {})
        linked = entry.get('mode') == '160000'
        sha = entry.get('sha') if linked else None
        if linked and (not isinstance(sha, str) or not re.fullmatch('[a-f0-9]{40}', sha)):
            raise ValueError('Submodule commit identity is invalid')
        rows.append({'path': path, 'kind': 'submodule', 'commit_sha': sha, 'gitlink_observed': linked,
                     'configuration_observed': path in definitions, **definitions.get(path, {}),
                     'configuration_blob_sha': source['sha'] if source else None, 'external_content_read': False})
    return rows


def lfs_attributes(source, path):
    rows = []
    for number, line in enumerate(source['content'].splitlines(), 1):
        if not line.strip() or line.lstrip().startswith('#'):
            continue
        try:
            tokens = shlex.split(line)
        except ValueError as error:
            raise ValueError('A pinned attributes rule has invalid quoting') from error
        if len(tokens) < 2:
            continue
        filters = [token for token in tokens[1:] if token in {'-filter', '!filter'} or token.startswith('filter=')]
        if filters:
            rows.append({'path': path, 'blob_sha': source['sha'], 'line': number, 'pattern': tokens[0][:400],
                         'filter': filters[-1][:100], 'pattern_truncated': len(tokens[0]) > 400,
                         'confidence': 'LEXICAL_ATTRIBUTE_RULE', 'resolved_file_match': False})
    return rows


def lfs_pointer(source, path):
    body = source['content'].replace('\r\n', '\n')
    row = {'path': path, 'blob_sha': source['sha'], 'external_content_read': False}
    if not body.startswith('version https://git-lfs.github.com/spec/'):
        return [dict(row, status='NOT_LFS_POINTER')]
    if len(source['content'].encode()) >= 1024:
        return [dict(row, status='MALFORMED_LFS_POINTER')]
    lines = body.splitlines()
    oid = [re.fullmatch(r'oid sha256:([a-f0-9]{64})', line) for line in lines[1:] if line.startswith('oid ')]
    size = [re.fullmatch(r'size ([0-9]{1,16})', line) for line in lines[1:] if line.startswith('size ')]
    known = all(re.fullmatch(r'(?:oid sha256:[a-f0-9]{64}|size [0-9]{1,16}|ext-[0-9]+-[A-Za-z0-9_.-]+ [^\r\n]+)', line)
                for line in lines[1:])
    if (lines[0] != 'version https://git-lfs.github.com/spec/v1' or len(oid) != 1 or len(size) != 1
            or not oid[0] or not size[0] or not known):
        return [dict(row, status='MALFORMED_LFS_POINTER')]
    return [dict(row, status='LFS_POINTER_IDENTIFIED', oid_sha256=oid[0][1], object_bytes=int(size[0][1]))]


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError('Duplicate dependency manifest key')
        result[key] = value
    return result


def dependencies(source, path):
    name, rows, dynamic = path.rsplit('/', 1)[-1], [], []
    if name == 'package.json':
        parsed = json.loads(source['content'], object_pairs_hook=_unique_object)
        if not isinstance(parsed, dict):
            raise ValueError('Expected an object in package.json')
        for group in ('dependencies', 'devDependencies', 'optionalDependencies', 'peerDependencies'):
            values = parsed.get(group, {})
            if not isinstance(values, dict):
                raise ValueError('Expected named package dependencies')
            for package, version in values.items():
                if not isinstance(package, str) or not re.fullmatch(r'(?:@[a-z0-9_.-]+/)?[a-z0-9_.-]{1,214}', package) or len(package) > 214:
                    raise ValueError('Invalid declared npm package name')
                rows.append({'package': package, 'ecosystem': 'npm', 'group': group, 'specification': specification(version)})
        coverage = 'DECLARED_PACKAGE_GROUPS'
    elif name == 'pyproject.toml':
        parsed = tomllib.loads(source['content'])
        project = parsed.get('project', {})
        if not isinstance(project, dict) or not isinstance(project.get('optional-dependencies', {}), dict):
            raise ValueError('Expected PEP 621 project dependency tables')
        declared_dynamic = project.get('dynamic', [])
        if not isinstance(declared_dynamic, list) or any(not isinstance(name, str) for name in declared_dynamic):
            raise ValueError('Invalid dynamic Python metadata declaration')
        dynamic = sorted(set(declared_dynamic) & {'dependencies', 'optional-dependencies'})
        groups = [('dependencies', project.get('dependencies', []))]
        groups += [('optional-dependencies.' + name, values) for name, values in project.get('optional-dependencies', {}).items()]
        for group, values in groups:
            if len(group) > 160 or any(ord(char) < 32 for char in group):
                raise ValueError('Invalid dependency group name')
            if not isinstance(values, list) or any(not isinstance(value, str) for value in values):
                raise ValueError('Expected PEP 508 dependency strings')
            for value in values:
                match = re.match(r'^([A-Za-z0-9][A-Za-z0-9_.-]*)(.*)$', value)
                if not match or len(match[1]) > 214:
                    raise ValueError('Invalid declared Python dependency')
                rows.append({'package': match[1], 'ecosystem': 'pypi', 'group': group,
                             'specification': specification(match[2].strip() or '*')})
        coverage = 'PEP621_DECLARATIONS_ONLY'
    else:
        return [{'path': path, 'blob_sha': source['sha'], 'ecosystem': MANIFESTS[name],
                 'status': 'MANIFEST_IDENTIFIED', 'parser_status': 'SOURCE_INSPECTION_REQUIRED'}]
    metadata = {'path': path, 'blob_sha': source['sha'], 'ecosystem': MANIFESTS[name],
                'status': 'MANIFEST_INSPECTED', 'coverage': coverage, 'declared_dependency_count': len(rows),
                'dynamic_dependency_fields': dynamic, 'resolved_or_installed': False}
    return [metadata] + [{'path': path, 'blob_sha': source['sha'], 'status': 'DECLARED_DEPENDENCY', 'coverage': coverage,
                         'resolved_or_installed': False, **row} for row in rows]


def _live(backend, job):
    if backend.cancellation(job).is_set():
        raise InterruptedError('Repository asset inspection stopped')
    store = getattr(getattr(backend, 'private_artifacts', None), 'store', None)
    if store is None or not callable(getattr(store, 'assert_claim', None)):
        raise ValueError('Repository asset inspection requires the existing private execution journal')
    store.assert_claim(job)


def act(backend, job, action):
    if (action.get('head_sha') != job['data']['head_sha'] or set(action) - {'action', 'head_sha', 'operation', 'path', 'offset'}):
        raise ValueError('Repository asset inspection requires the pinned source and named arguments')
    _live(backend, job)
    operation = action.get('operation', 'inventory')
    if not isinstance(operation, str):
        raise ValueError('Choose a named repository inspection operation')
    offset = action.get('offset', 0)
    if type(offset) is not int or offset < 0:
        raise ValueError('Select a nonnegative inventory offset')
    tree = job['data']['tree']
    if operation == 'inventory':
        if 'path' in action:
            raise ValueError('Inventory lists the selected repository tree')
        rows = [{'path': path, 'kind': kind, 'object_sha': entry['sha'],
                 'ecosystem': MANIFESTS.get(path.rsplit('/', 1)[-1])}
                for path, entry in sorted(tree.items()) if (kind := classify(path, entry))]
    elif operation == 'submodules':
        if 'path' in action:
            raise ValueError('Submodule inspection uses the root .gitmodules declaration')
        rows = submodules(backend, job)
    elif operation in {'lfs_attributes', 'lfs_pointer', 'manifest', 'lfs_configuration'}:
        path = safe_path(action.get('path'))
        kind = classify(path, tree.get(path, {}))
        expected = {'lfs_attributes': 'lfs_attributes', 'manifest': 'dependency_manifest', 'lfs_configuration': 'lfs_configuration'}
        if operation in expected and kind != expected[operation]:
            raise ValueError('Select a matching observed repository declaration')
        source = document(backend, job, path)
        if operation == 'lfs_attributes':
            rows = lfs_attributes(source, path)
        elif operation == 'lfs_pointer':
            rows = lfs_pointer(source, path)
        elif operation == 'manifest':
            rows = dependencies(source, path)
        else:
            config = configparser.ConfigParser(interpolation=None, strict=True)
            try:
                config.read_string(source['content'])
            except configparser.Error as error:
                raise ValueError('The pinned LFS configuration is malformed') from error
            if config.defaults():
                raise ValueError('LFS configuration cannot inherit default directives')
            rows = [{'path': path, 'blob_sha': source['sha'], 'location': remote(config.get('lfs', 'url', fallback='')),
                     'external_content_read': False}]
    else:
        raise ValueError('Choose inventory, submodules, lfs_attributes, lfs_pointer, lfs_configuration or manifest')
    if len(rows) > MAX_ROWS or offset > len(rows):
        raise ValueError('Repository declaration inventory exceeds its accepted bound')
    result = {'operation': operation, 'source_sha': job['data']['head_sha'], 'total': len(rows), 'offset': offset,
              'items': [], 'external_content_read': False, 'execution_authority': False}
    for row in rows[offset:offset + 40]:
        if len(canonical(dict(result, items=result['items'] + [row])).encode()) > MAX_PREVIEW - 256:
            if not result['items']:
                raise ValueError('Repository declaration exceeds the bounded result window')
            break
        result['items'].append(row)
    end = offset + len(result['items'])
    result['next_offset'] = end if end < len(rows) else None
    result['page_complete'] = result['next_offset'] is None
    _live(backend, job)
    return result
