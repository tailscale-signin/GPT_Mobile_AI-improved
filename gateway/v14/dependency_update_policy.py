"""Host-owned dependency resolver contracts and bounded lockfile observations."""
import hashlib
import re

MAX_FILE_BYTES = 256 * 1024
MAX_TOTAL_BYTES = 512 * 1024


def settings(policy, commands):
    from v14.engineering_validation import _checkout_relative_parts
    rows = policy.get('dependency_updates', [])
    if not isinstance(rows, list) or len(rows) > 8:
        raise ValueError('Configure at most eight dependency update recipes')
    identities, resolvers = set(), set()
    parallel = {index for group in policy.get('parallel_command_groups', []) for index in group}
    result = {}
    for row in rows:
        if (not isinstance(row, dict) or set(row) != {'id', 'manifests', 'lockfiles', 'resolver_index', 'compatibility_indices'}
                or not isinstance(row['id'], str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,64}', row['id'])
                or row['id'] in identities):
            raise ValueError('Dependency update recipes need distinct identities and exact fields')
        manifests, locks = row['manifests'], row['lockfiles']
        for paths in (manifests, locks):
            if (not isinstance(paths, list) or not 1 <= len(paths) <= 8 or len(set(paths)) != len(paths)
                    or any(_checkout_relative_parts(path) is None or len(path) > 240 for path in paths)):
                raise ValueError('Dependency recipes require exact bounded manifest and lockfile paths')
        if set(manifests).intersection(locks):
            raise ValueError('A dependency resolver cannot rewrite its manifest inputs')
        resolver, compatibility = row['resolver_index'], row['compatibility_indices']
        if (type(resolver) is not int or not 0 <= resolver < len(commands) or resolver in resolvers or resolver in parallel
                or not isinstance(compatibility, list) or not compatibility or len(compatibility) > len(commands)
                or any(type(index) is not int or not 0 <= index < len(commands) or index == resolver for index in compatibility)
                or len(set(compatibility)) != len(compatibility)):
            raise ValueError('A recipe requires a serial resolver and distinct approved compatibility commands')
        identities.add(row['id'])
        resolvers.add(resolver)
        result[row['id']] = dict(row)
    return result


def snapshot(root, recipe, *, require_locks=False):
    from v14.engineering_validation import _report_path
    result, size = {}, 0
    for relative in [*recipe['manifests'], *recipe['lockfiles']]:
        path = _report_path(root, relative)
        required = relative in recipe['manifests'] or require_locks
        if not path.exists() and not required:
            result[relative] = None
            continue
        if not path.is_file() or path.stat().st_size > MAX_FILE_BYTES:
            raise ValueError('Dependency inputs and outputs must be bounded regular files')
        with path.open('rb') as stream:
            raw = stream.read(MAX_FILE_BYTES + 1)
        size += len(raw)
        if len(raw) > MAX_FILE_BYTES or size > MAX_TOTAL_BYTES or b'\0' in raw:
            raise ValueError('Dependency file content exceeds the text allowance')
        raw.decode('utf-8')
        result[relative] = raw
    return result


def digests(values):
    return {path: hashlib.sha256(raw).hexdigest() if raw is not None else None for path, raw in values.items()}


def observe(job, recipe, before, after, *, generate):
    from v14.engineering_backend import blob_sha
    if any(before[path] != after[path] for path in recipe['manifests']):
        raise ValueError('The dependency resolver changed an admitted manifest input')
    modified = [path for path in recipe['lockfiles'] if before[path] != after[path]]
    receipt = {'schema': 'gateway.dependency-resolution.v1', 'update_id': recipe['id'],
               'source_sha': job['data']['head_sha'], 'input_sha256': digests(before), 'output_sha256': digests(after),
               'mode': 'GENERATE' if generate else 'VERIFY',
               'status': 'GENERATED' if generate else 'CURRENT' if not modified else 'LOCKFILE_DRIFT',
               'changed_lockfiles': modified, 'network': 'disabled'}
    generated = []
    if generate:
        tree = job['data']['tree']
        for path in recipe['lockfiles']:
            raw = after[path]
            if raw is None:
                raise ValueError('The dependency resolver did not produce every approved lockfile')
            entry = tree.get(path)
            if entry is not None and entry.get('mode') not in {'100644', '100755'}:
                raise ValueError('Dependency outputs cannot replace a linked source path')
            if entry is not None and entry['sha'] == blob_sha(raw):
                continue
            generated.append({'path': path, 'expected_blob_sha': entry['sha'] if entry else None,
                              'content': raw.decode('utf-8'), 'mode': entry['mode'] if entry else '100644'})
    return receipt, generated


def candidate_integrity(recipe, before, after, *, source_sha, patch_identity, allowed_lockfiles=()):
    """Bind every command to unchanged declared inputs, including parallel suites."""
    changed = [path for path in before if before[path] != after[path]]
    allowed = set(allowed_lockfiles).intersection(recipe['lockfiles'])
    drift = [path for path in changed if path not in allowed]
    return {'schema': 'gateway.dependency-candidate-integrity.v1', 'update_id': recipe['id'],
            'source_sha': source_sha, 'patch_identity': patch_identity,
            'input_sha256': digests(before), 'output_sha256': digests(after), 'changed_paths': changed,
            'status': 'DEPENDENCY_INPUT_DRIFT' if drift else 'GENERATED_LOCKFILES' if changed else 'INTACT'}


def verify_result(policy, commands, rows, *, source_sha, patch_identity):
    recipes = settings(policy, commands)
    for recipe in recipes.values():
        record = rows[recipe['resolver_index']].get('dependency_resolution', {})
        if (record.get('update_id') != recipe['id'] or record.get('mode') != 'VERIFY'
                or record.get('status') != 'CURRENT' or record.get('input_sha256') != record.get('output_sha256')
                or set(record.get('input_sha256', {})) != set(recipe['manifests'] + recipe['lockfiles'])
                or any(not re.fullmatch(r'[a-f0-9]{64}', str(digest)) for digest in record['input_sha256'].values())):
            raise ValueError('Approved dependency lockfiles have not been verified against the exact candidate')
    if not recipes:
        return
    for row in rows:
        receipts = row.get('dependency_candidate_integrity')
        if (not isinstance(receipts, list) or len(receipts) != len(recipes)
                or any(not isinstance(record, dict) or not isinstance(record.get('update_id'), str) for record in receipts)
                or {record['update_id'] for record in receipts} != set(recipes)):
            raise ValueError('Every command must preserve the exact candidate dependency inputs')
        for record in receipts:
            recipe = recipes[record['update_id']]
            inputs = record.get('input_sha256')
            if (record.get('schema') != 'gateway.dependency-candidate-integrity.v1'
                    or record.get('source_sha') != source_sha or record.get('patch_identity') != patch_identity
                    or record.get('status') != 'INTACT' or record.get('changed_paths') != []
                    or not isinstance(inputs, dict) or inputs != record.get('output_sha256')
                    or set(inputs) != set(recipe['manifests'] + recipe['lockfiles'])
                    or any(not re.fullmatch(r'[a-f0-9]{64}', str(digest)) for digest in inputs.values())):
                raise ValueError('Validation modified the exact candidate dependency inputs')
