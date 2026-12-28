#!/usr/bin/env python3
"""Produce a revision-bound call index from the Gradle compiler outputs, using Gradle's ASM reader."""
import argparse
import collections
from datetime import datetime
import gzip
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'gateway'))
sys.path.insert(0, str(Path(__file__).resolve().parent))
from collect_app_audit_qualification import MAX_COVERAGE_REPORT_BYTES
from v14.code_graph.jvm_index_limits import JSON_LIMIT, MAX_SOURCE_FILES
from v14.code_graph.jvm_index_wire import IndexBoundsError, decode_index, encode_index


MAX_DECODED_CALL_BYTES = 2 * 1024 * 1024 * 1024
MAX_CALL_LINE_BYTES = 65536


def bounded_call_lines(stream):
    """Bound decompressed transport independently of its compressed staging size."""
    total = 0
    while True:
        line = stream.readline(MAX_CALL_LINE_BYTES + 1)
        if not line:
            return
        total += len(line)
        if len(line) > MAX_CALL_LINE_BYTES or total > MAX_DECODED_CALL_BYTES:
            raise ValueError('Decoded compiled calls exceed the extraction budget')
        yield line


def compiled_call_pass(stream):
    """Replay the compressed extraction for declaration and edge resolution."""
    stream.seek(0)
    with gzip.GzipFile(fileobj=stream, mode='rb') as decoded:
        yield from bounded_call_lines(decoded)


def git(repo, *args):
    return subprocess.check_output(['git', '-C', str(repo), *args])


def safe_path(repo, value):
    if (not isinstance(value, str) or not value or len(value) > 800 or '\\' in value or ':' in value
            or any(ord(character) < 32 for character in value)
            or any(part in {'', '.', '..'} for part in value.split('/')) or value.startswith('/')):
        raise ValueError('Invalid build provenance path')
    path = repo / value
    if any(item.is_symlink() for item in (path, *path.parents) if item != repo.parent):
        raise ValueError('Build provenance cannot follow symlinks')
    if not path.resolve().is_relative_to(repo.resolve()):
        raise ValueError('Build provenance escapes the repository')
    return path


def git_blob(data):
    return hashlib.sha1(b'blob ' + str(len(data)).encode() + b'\0' + data).hexdigest()


def class_file_digests(repo, class_dirs):
    """The later coverage report must describe these exact compiler outputs."""
    records, total = {}, 0
    for directory in class_dirs:
        if not directory.is_dir():
            continue
        for path in directory.rglob('*.class'):
            relative = path.resolve().relative_to(repo.resolve()).as_posix()
            selected = safe_path(repo, relative)
            if path.is_symlink() or not selected.is_file() or selected.stat().st_size > 8 * 1024 * 1024:
                raise ValueError('Invalid compiled class source')
            if relative in records:
                continue
            total += selected.stat().st_size
            if len(records) >= 160000 or total > 1024 * 1024 * 1024:
                raise ValueError('Compiled class sources exceed their bound')
            with selected.open('rb') as stream:
                records[relative] = hashlib.file_digest(stream, 'sha256').hexdigest()
    if not records:
        raise ValueError('No compiled class source was found')
    return records


def generated_sources(repo, manifest_path, tracked):
    """Bind actual Gradle output ownership to committed inputs, without guessing by name."""
    if manifest_path is None:
        return {}, {'status': 'NOT_CAPTURED', 'ambiguous_outputs': 0}
    if manifest_path.stat().st_size > 8 * 1024 * 1024:
        raise ValueError('Generated origin manifest exceeds its bound')
    manifest = json.loads(manifest_path.read_text())
    if type(manifest.get('schema')) is not int or manifest['schema'] != 1 or not isinstance(manifest.get('tasks'), list) or len(manifest['tasks']) > 256:
        raise ValueError('Invalid generated origin manifest')
    definitions = {name for name in tracked if name.endswith(('build.gradle', 'build.gradle.kts', 'settings.gradle',
        'settings.gradle.kts', '.versions.toml')) or name in {'gradle.properties', 'gradle/wrapper/gradle-wrapper.properties'}}
    candidates, ambiguous, verified, total = {}, set(), set(), 0
    for task in manifest['tasks']:
        name, kind = task.get('task'), task.get('task_type')
        if (not isinstance(name, str) or not re.fullmatch(r'(?::[A-Za-z0-9_.-]+)+', name)
                or not isinstance(kind, str) or not re.fullmatch(r'[A-Za-z0-9_.$]{1,300}', kind)):
            raise ValueError('Invalid generator task identity')
        for field in ('inputs', 'outputs'):
            if not isinstance(task.get(field), list) or len(task[field]) > 16000:
                raise ValueError('Invalid generator task file bound')
        inputs = set(definitions)
        for value in task['inputs']:
            path = safe_path(repo, value)
            if value in tracked:
                inputs.add(value)
            elif path.is_dir():
                inputs.update(name for name in tracked if name.startswith(value + '/'))
        if not inputs:
            continue
        for value in sorted(inputs - verified):
            if git_blob(safe_path(repo, value).read_bytes()) != tracked[value]:
                raise ValueError('Generator input differs from selected revision')
        verified.update(inputs)
        origin = {'task': name, 'task_type': kind, 'inputs': [[path, tracked[path]] for path in sorted(inputs)],
                  'input_coverage': 'TRACKED_TASK_INPUTS_AND_BUILD_DEFINITIONS'}
        outputs = set()
        for value in task['outputs']:
            root = safe_path(repo, value)
            if 'build' not in value.split('/'):
                continue
            for output in ([root] if root.is_file() else root.rglob('*') if root.is_dir() else []):
                if output.suffix not in {'.kt', '.java'} or not output.is_file():
                    continue
                relative = output.relative_to(repo).as_posix()
                safe_path(repo, relative)
                if relative in tracked or relative in outputs:
                    continue
                outputs.add(relative)
                if len(outputs) > 16000 or output.stat().st_size > 4 * 1024 * 1024:
                    raise ValueError('Generated source exceeds its bound')
                data = output.read_bytes()
                total += len(data)
                if total > 64 * 1024 * 1024:
                    raise ValueError('Generated sources exceed their aggregate bound')
                if relative in candidates:
                    ambiguous.add(relative)
                else:
                    candidates[relative] = (data, origin)
    return {path: row for path, row in candidates.items() if path not in ambiguous}, {
        'status': 'BUILD_TASK_OUTPUTS', 'ambiguous_outputs': len(ambiguous),
        'qualification': 'Task output ownership and committed inputs; external toolchain/classpath and generator internals are not source mappings.'}


def create(repo, class_dirs, asm, requested=None, generation_manifest=None):
    analyzed = git(repo, 'rev-parse', 'HEAD').decode().strip()
    tree = git(repo, 'rev-parse', 'HEAD^{tree}').decode().strip()
    source_sha = analyzed
    if requested and re.fullmatch('[0-9a-f]{40}', requested):
        result = subprocess.run(['git', '-C', str(repo), 'rev-parse', '--verify', requested + '^{tree}'], capture_output=True)
        if result.returncode == 0 and result.stdout.decode().strip() == tree:
            source_sha = requested
    by_name = collections.defaultdict(list)
    files, tracked = [], {}
    for row in git(repo, 'ls-tree', '-rz', analyzed).split(b'\0'):
        if not row:
            continue
        meta, raw = row.split(b'\t', 1)
        path = raw.decode('utf-8', errors='surrogateescape')
        if meta.split()[0] not in (b'100644', b'100755'):
            continue
        tracked[path] = meta.split()[2].decode()
        if not path.endswith(('.kt', '.java')):
            continue
        data = safe_path(repo, path).read_bytes()
        # Build and index must see the committed source, including line numbers.
        sha = meta.split()[2].decode()
        if git_blob(data) != sha:
            raise ValueError('Tracked JVM source differs from selected revision')
        package = re.search(rb'(?m)^\s*package\s+([a-zA-Z_$][a-zA-Z0-9_$.]*)', data)
        pkg = package[1].decode().replace('.', '/') if package else ''
        by_name[pkg, Path(path).name].append(len(files))
        files.append([path, sha, data.count(b'\n') + 1])

    generated, generation_coverage = generated_sources(repo, generation_manifest, tracked)
    if len(files) + len(generated) > MAX_SOURCE_FILES:
        raise ValueError(f'JVM sources exceed their index bound: {len(files)} tracked + '
                         f'{len(generated)} generated > {MAX_SOURCE_FILES}')
    origins, tasks, task_ids = [], [], {}
    for path, (data, origin) in sorted(generated.items()):
        package = re.search(rb'(?m)^\s*package\s+([a-zA-Z_$][a-zA-Z0-9_$.]*)', data)
        pkg = package[1].decode().replace('.', '/') if package else ''
        by_name[pkg, Path(path).name].append(len(files))
        # One KSP/KAPT invocation can generate thousands of files from thousands
        # of inputs. Retain its input set once, not once per generated source.
        if id(origin) not in task_ids:
            task_ids[id(origin)] = len(tasks)
            tasks.append(origin)
        origins.append({'file': len(files), 'task_index': task_ids[id(origin)]})
        files.append([path, git_blob(data), data.count(b'\n') + 1])

    paths = [str(p.resolve()) for p in class_dirs if p.is_dir()]
    if not paths:
        raise ValueError('No compiler output directory was found')
    compiled_classes = class_file_digests(repo, class_dirs)
    extracted, classes = {}, {}
    excluded = set()
    excluded_classes = set()
    with tempfile.TemporaryFile() as stream:
        # JVM source-file mode runs only the trusted reader; application classes are data.
        subprocess.run(['java', '-Xmx512m', '-Dcompiler.calls.gzip=true', '--class-path', str(asm.resolve()), str(Path(__file__).parent / 'jvm/CompilerCalls.java'), *paths],
                       stdout=stream, timeout=180, check=True)
        if stream.tell() > 512 * 1024 * 1024:
            raise ValueError('Compiled call list exceeds the extraction budget')
        current = None
        for line in compiled_call_pass(stream):
            row = line.decode().rstrip('\r\n').split('\t')
            if row[0] == 'T':
                _, owner, filename, flags, parent, *interfaces = row
                matches = by_name[owner.rpartition('/')[0], filename]
                current = None
                if owner in classes or len(matches) != 1:
                    excluded_classes.add(owner)
                elif owner not in excluded_classes:
                    classes[owner] = [matches[0], int(flags), parent, interfaces]
            elif row[0] == 'M':
                _, key, owner, filename, flags = row
                matches = by_name[owner.rpartition('/')[0], filename]
                current = None
                if len(matches) == 1 and key not in excluded:
                    if key in extracted:
                        excluded.add(key)
                        del extracted[key]
                    else:
                        current = [matches[0], 0, None, int(flags), []]
                        extracted[key] = current
            elif current is not None and row[0] == 'N':
                n = int(row[1])
                if 0 < n <= files[current[0]][2]:
                    current[4].append(n)
            elif current is not None and row[0] == 'L':
                n = int(row[1])
                current[2] = row[2]
                current[1] = n if 0 < n <= files[current[0]][2] else 0
        classes = {owner: row for owner, row in classes.items() if owner not in excluded_classes}
        extracted = {key: row for key, row in extracted.items() if key.split('(', 1)[0].rpartition('.')[0] in classes}
        ids = {key: n for n, key in enumerate(sorted(extracted))}
        if not ids:
            raise ValueError('No compiled methods matched tracked Java/Kotlin source')
        methods = [[key, *extracted[key][:3]] for key in ids]
        # Resolve targets only after all method IDs are known. CPU and memory stay
        # proportional to repository-internal call edges, including unit-test callers.
        calls, invocations = [], []
        external_invocations = 0
        caller = None
        targets = set()
        for line in compiled_call_pass(stream):
            row = line.decode().rstrip('\r\n').split('\t')
            if row[0] == 'M':
                caller = ids.get(row[1])
                targets.clear()
            elif caller is not None and row[0] == 'C':
                n = int(row[2])
                n = n if 0 < n <= files[methods[caller][1]][2] else 0
                owner = row[1].split('(', 1)[0].rpartition('.')[0]
                if owner in classes:
                    targets.add((row[1], int(row[3]), n))
                else:
                    external_invocations += 1
            elif caller is not None and row[0] == 'L':
                invocations.extend([caller, target, opcode, line] for target, opcode, line in sorted(targets))
                calls.extend([caller, ids[target], line] for target, _, line in sorted(targets) if target in ids)
    return {'schema': 2, 'commit_sha': source_sha, 'analyzed_sha': analyzed, 'tree_sha': tree,
            'run_id': os.getenv('GITHUB_RUN_ID', ''), 'run_attempt': os.getenv('GITHUB_RUN_ATTEMPT', ''),
            'files': files, 'methods': methods, 'calls': calls,
            'classes': [[owner, *classes[owner]] for owner in sorted(classes)],
            'method_access': [extracted[key][3] for key in ids], 'invocations': invocations,
            'method_lines': [extracted[key][4] for key in ids],
            'compiled_class_files': compiled_classes,
            'generated_origins': origins, 'generation_tasks': tasks, 'generation_coverage': generation_coverage,
            'hierarchy_coverage': {'excluded_classes': len(excluded_classes), 'external_invocations': external_invocations}}


def add_runtime_coverage(index, report, started_at, repo):
    """Read measured execution lines only from the current validation's bounded report."""
    stamp = started_at.read_text().strip()
    start = datetime.fromisoformat(stamp.replace('Z', '+00:00')).timestamp()
    compiled = index.get('compiled_class_files')
    if not isinstance(compiled, dict) or not 1 <= len(compiled) <= 160000:
        raise ValueError('Runtime coverage requires exact compiled class identities')
    for path, digest in compiled.items():
        selected = safe_path(repo, path)
        if (not path.endswith('.class') or not isinstance(digest, str) or not re.fullmatch('[a-f0-9]{64}', digest)
                or not selected.is_file() or selected.stat().st_size > 8 * 1024 * 1024):
            raise ValueError('Runtime compiled class identity is unavailable')
        with selected.open('rb') as stream:
            if hashlib.file_digest(stream, 'sha256').hexdigest() != digest:
                raise ValueError('Compiler output changed before runtime observation')
    if report.stat().st_mtime < start or report.stat().st_size > MAX_COVERAGE_REPORT_BYTES:
        raise ValueError('Runtime coverage is stale or exceeds its bound')
    raw = report.read_bytes()
    if b'<!ENTITY' in raw.upper():
        raise ValueError('Coverage entities are not supported')
    root = ET.fromstring(raw)
    if root.tag != 'report':
        raise ValueError('Expected a JaCoCo runtime coverage report')
    # A session predating this invocation could be a retained cache observation.
    sessions = root.findall('sessioninfo')
    if not sessions or any(not int(start * 1000) <= int(row.get('start', '0')) <= int(row.get('dump', '0'))
                           <= int(report.stat().st_mtime * 1000) + 1000 for row in sessions):
        raise ValueError('Runtime coverage lacks current execution sessions')
    source_ids = collections.defaultdict(set)
    owners = {owner: file for owner, file, *_ in index['classes']}
    for package in root.findall('package'):
        for cls in package.findall('class'):
            file = owners.get(cls.get('name'))
            if (file is not None and cls.get('sourcefilename') == Path(index['files'][file][0]).name
                    and cls.get('name', '').rpartition('/')[0] == package.get('name')):
                source_ids[package.get('name'), cls.get('sourcefilename')].add(file)
    observations, seen, unmapped = [], set(), 0
    for package in root.findall('package'):
        for source in package.findall('sourcefile'):
            matches = source_ids[package.get('name'), source.get('name')]
            if len(matches) != 1:
                unmapped += 1
                continue
            file = next(iter(matches))
            for row in source.findall('line'):
                n, instructions, branches = (int(row.get(key, '0')) for key in ('nr', 'ci', 'cb'))
                if min(instructions, branches) < 0 or not 0 < n <= index['files'][file][2] or (file, n) in seen:
                    raise ValueError('Invalid or duplicate runtime line observation')
                seen.add((file, n))
                if instructions or branches:
                    observations.append([file, n, instructions, branches])
                    if len(observations) > 1200000:
                        raise ValueError('Runtime observations exceed their bound')
    index['runtime_coverage'] = {'kind': 'JACOCO_EXECUTED_LINES', 'report_sha256': hashlib.sha256(raw).hexdigest(),
        'compiled_classes_sha256': hashlib.sha256(json.dumps(compiled, sort_keys=True, separators=(',', ':')).encode()).hexdigest(),
        'lines': observations, 'unmapped_source_files': unmapped, 'session_count': len(sessions),
        'source_sha': index['commit_sha'], 'analyzed_sha': index['analyzed_sha'], 'tree_sha': index['tree_sha'],
        'run_id': index['run_id'], 'run_attempt': index['run_attempt'],
        'qualification': 'Executed instructions/branches at source lines; no runtime call-edge or receiver inference.'}
    return index


def diagnostic_path(output):
    return output.with_name(output.stem + '-diagnostic.json')


def write_bounds_diagnostic(index, output, error):
    """Retain only fixed table counts and validated build identities, never symbols."""
    identity = {}
    for name in ('commit_sha', 'analyzed_sha', 'tree_sha', 'run_id', 'run_attempt'):
        value = index.get(name)
        pattern = r'[0-9a-f]{40}' if name.endswith('_sha') else r'[1-9][0-9]{0,19}'
        identity[name] = value if isinstance(value, str) and re.fullmatch(pattern, value) else None
    report = {'schema': 1, 'status': 'REJECTED', 'reason': 'JVM_INDEX_BOUNDS',
              'binding_status': 'BOUND' if all(identity.values()) else 'INCOMPLETE',
              'identity': identity, 'phase': error.phase, 'tables': error.tables,
              'failing_tables': error.failing_tables}
    raw = (json.dumps(report, sort_keys=True, separators=(',', ':')) + '\n').encode('utf-8')
    if len(raw) > 4096:
        raise ValueError('JVM index diagnostic exceeds its metadata bound')
    target = diagnostic_path(output)
    with tempfile.TemporaryDirectory(dir=output.parent) as staging:
        candidate = Path(staging) / target.name
        candidate.write_bytes(raw)
        candidate.replace(target)


def write_bounded_json(data, stream):
    """Keep staged JSON bytes within the Gateway limit during serialization."""
    size = 0
    for chunk in json.JSONEncoder(separators=(',', ':')).iterencode(data):
        # Default ensure_ascii=True makes the encoded byte count exact.
        next_size = size + len(chunk)
        if next_size > JSON_LIMIT:
            raise ValueError(f'Compiled JVM call index exceeds the {JSON_LIMIT}-byte Gateway limit (at least {next_size} bytes)')
        stream.write(chunk.encode('ascii'))
        size = next_size
    return size


def write_index(index, output):
    output.parent.mkdir(parents=True, exist_ok=True)
    diagnostic_path(output).unlink(missing_ok=True)
    try:
        with tempfile.TemporaryDirectory(dir=output.parent) as staging:
            candidate = Path(staging) / output.name
            with candidate.open('wb') as stream:
                size = write_bounded_json(encode_index(index), stream)
            candidate.replace(output)
    except IndexBoundsError as error:
        try:
            write_bounds_diagnostic(index, output, error)
        except OSError:
            # The original bounded error remains visible even if the disk cannot
            # retain its separate diagnostic. Publication still fails closed.
            print('Could not retain JVM index bounds diagnostic.', file=sys.stderr)
        raise
    return size


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, default=Path.cwd())
    parser.add_argument('--classes', type=Path, nargs='+')
    parser.add_argument('--asm', type=Path)
    parser.add_argument('--head', default='')
    parser.add_argument('--generation-manifest', type=Path)
    parser.add_argument('--coverage', type=Path)
    parser.add_argument('--started-at-file', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    # A new invocation can fail during extraction before reaching write_index.
    # Its validation upload must not retain a previous revision/run's diagnosis.
    diagnostic_path(args.output).unlink(missing_ok=True)
    if args.coverage:
        if not args.started_at_file or args.output.stat().st_size > JSON_LIMIT:
            parser.error('Coverage requires an existing bounded index and --started-at-file')
        index = decode_index(json.loads(args.output.read_text()))
        if (index['analyzed_sha'] != git(args.repo, 'rev-parse', 'HEAD').decode().strip()
                or index['run_id'] != os.getenv('GITHUB_RUN_ID', '')
                or index['run_attempt'] != os.getenv('GITHUB_RUN_ATTEMPT', '')):
            raise ValueError('Runtime observation does not belong to this build and run')
        add_runtime_coverage(index, args.coverage, args.started_at_file, args.repo.resolve())
    else:
        if not args.classes or not args.asm:
            parser.error('Index creation requires --classes and --asm')
        index = create(args.repo.resolve(), args.classes, args.asm, args.head, args.generation_manifest)
    size = write_index(index, args.output)
    print(f"Indexed {len(index['methods'])} methods and {len(index['calls'])} source-mapped calls at {index['commit_sha']} ({size} bytes)")
    if os.getenv('GITHUB_OUTPUT') and args.asm:
        with open(os.environ['GITHUB_OUTPUT'], 'a', encoding='utf-8') as out:
            print('source_sha=' + index['commit_sha'], file=out)
            print('asm=' + str(args.asm.resolve()), file=out)


if __name__ == '__main__':
    main()
