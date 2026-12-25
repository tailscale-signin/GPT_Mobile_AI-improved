"""Add source-linked tests and pinned dependencies to an inspected candidate."""
import re
import tomllib
from pathlib import PurePosixPath

from v14.code_graph.engine import is_test
from v14.engineering_backend import prepare_changes, safe_path
from v14.engineering_workspace import exposed_ranges


def _version(path, before, spec):
    if (not isinstance(spec, dict) or set(spec) != {'name', 'old', 'new'}
            or not all(isinstance(value, str) for value in spec.values())
            or not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9._-]{0,99}', spec['name'])
            or not all(len(spec[k]) <= 80 and re.fullmatch(r'[0-9][A-Za-z0-9]*(?:[._-][A-Za-z0-9]+)*', spec[k])
                       and not spec[k].casefold().endswith('-snapshot') for k in ('old', 'new'))
            or spec['old'] == spec['new']):
        raise ValueError('Specify one package or version alias and two distinct fixed versions.')
    name, old, new = spec['name'], spec['old'], spec['new']
    manifest = PurePosixPath(path).name
    lines = before.splitlines(keepends=True)
    matches = []
    if manifest == 'libs.versions.toml':
        parsed = tomllib.loads(before)
        versions = parsed.get('versions')
        if not isinstance(versions, dict) or versions.get(name) != old:
            raise ValueError('The version catalog does not contain the selected original pin.')
        pattern = re.compile(r'''[ \t]*''' + re.escape(name) + r'''[ \t]*=[ \t]*(["'])(?P<version>''' +
                             re.escape(old) + r''')\1[ \t]*(?:#.*)?''')
        for index, line in enumerate(lines):
            match = pattern.fullmatch(line.rstrip('\r\n'))
            if match:
                matches.append((index, *match.span('version')))
    elif manifest == 'requirements.txt':
        def normalized(value):
            return re.sub(r'[-_.]+', '-', value).lower()

        for index, line in enumerate(lines):
            text = line.split('#', 1)[0].strip()
            if not text:
                continue
            entry = re.fullmatch(r'([A-Za-z0-9][A-Za-z0-9._-]*)[ \t]*==[ \t]*([0-9][A-Za-z0-9._-]*)', text)
            if not entry:
                raise ValueError('Use a simple pinned requirements file without hashes, includes or markers.')
            if normalized(entry[1]) == normalized(name):
                if entry[2] != old:
                    raise ValueError('The requested original dependency version has changed.')
                start = line.index(text) + entry.start(2)
                matches.append((index, start, start + len(old)))
    else:
        raise ValueError('Choose a Gradle version catalog or simple pinned requirements file.')
    if len(matches) != 1:
        raise ValueError('A dependency update requires one unambiguous original pin.')
    index, start, end = matches[0]
    lines[index] = lines[index][:start] + new + lines[index][end:]
    updated = ''.join(lines)
    if manifest == 'libs.versions.toml':
        versions[name] = new
        if tomllib.loads(updated) != parsed:
            raise ValueError('The proposed edit changed another version catalog entry.')
    return updated


def extend(job, original, proposal):
    """Return one new patch. Never modify the retained parent or inherit its verdict."""
    data = job['data']
    if (not isinstance(proposal, dict) or set(proposal) != {'changes'}
            or not isinstance(proposal['changes'], list)
            or not 1 <= len(proposal['changes']) <= 20 - len(original)):
        raise ValueError('Supply companion changes within the combined 20-file limit.')
    occupied = {item['path'] for item in original}
    sources = {item['path'] for item in original if item['content'] is not None and not is_test(item['path'])}
    edits, links = [], []
    for change in proposal['changes']:
        if not isinstance(change, dict):
            raise ValueError('Invalid companion change.')
        item = dict(change)
        path = safe_path(item.get('path'))
        source = safe_path(item.pop('for_source', None))
        if source not in sources or path in occupied:
            raise ValueError('Link each additional file to a retained implementation change. Paths must be new to the patch.')
        occupied.add(path)
        if 'version_edit' in item:
            if set(item) != {'path', 'expected_blob_sha', 'version_edit'}:
                raise ValueError('Use a single version edit per dependency file.')
            record = data['files'].get(path)
            if (not record or path not in data['tree'] or data['tree'][path].get('mode') not in ('100644', '100755')
                    or [0, len(record['content'])] not in exposed_ranges(record, data['head_sha'])):
                raise ValueError('Inspect the complete dependency file at this revision before editing.')
            item['content'] = _version(path, record['content'], item.pop('version_edit'))
            kind = 'dependency'
        else:
            if (not is_test(path) or not path.endswith(('.py', '.java', '.kt', '.js', '.ts', '.go', '.rs', '.cpp'))
                    or 'delete' in item or data['tree'].get(path, {}).get('mode', '100644') not in ('100644', '100755')):
                raise ValueError('A test companion must add or update a test source file.')
            kind = 'test'
        edits.append(item)
        links.append({'path': path, 'for_source': source, 'kind': kind})
    prepared = prepare_changes({'changes': edits}, data['files'], data['tree'], head_sha=data['head_sha'])
    if len(prepared) != len(edits) or any(not item['content'].strip() for item in prepared):
        raise ValueError('Each companion must produce a nonempty change.')
    combined = original + prepared
    if sum(len((item['content'] or '').encode()) for item in combined) > 512 * 1024:
        raise ValueError('The combined candidate exceeds the companion text budget.')
    return combined, links
