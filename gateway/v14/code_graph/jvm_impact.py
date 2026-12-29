"""Read exact-revision debug JVM call evidence from the repository's validation workflow."""
from collections import OrderedDict, defaultdict, deque
import hashlib
import io
import json
import re
import threading
import zipfile

from .source_roles import is_test
from .jvm_index_limits import ARCHIVE_LIMIT, JSON_LIMIT, MAX_SOURCE_FILES
from .jvm_index_wire import LEGACY_MAX_METHODS, MAX_METHODS, decode_index
from .jvm_hierarchy import Hierarchy, SearchLimit, INTERFACE, PRIVATE, STATIC, PUBLIC, PROTECTED

SHA = re.compile(r'[0-9a-f]{40}')
DIGEST = re.compile(r'[0-9a-f]{64}')
QUALIFICATION = 'Debug main and unit-test bytecode. Virtual calls target the declared method. Reflection, invokedynamic, inlining and uncompiled variants can omit paths.'
HIERARCHY_QUALIFICATION = ('Debug main and unit-test bytecode with source-visible class hierarchy. Virtual/interface implementations are possible dispatch targets; '
                         'the runtime receiver is unobserved. External classes, reflection, invokedynamic, inlining and uncompiled variants can omit paths.')
MAX_IMPACT_SEEDS = 2500
MAX_IMPACT_VISITED = 5000


def manifest_identity(snapshot):
    """A pinned commit can still have a growing, partial local tree manifest."""
    # Generated outputs also depend on committed schemas, templates and build files.
    rows = sorted((path, entry['sha']) for path, entry in snapshot['manifest'].items())
    return hashlib.sha256(json.dumps([rows, not snapshot.get('tree_frontier'),
                                      not snapshot.get('session_subset')],
                                     separators=(',', ':'), ensure_ascii=True).encode()).hexdigest()


class Unavailable(ValueError):
    pass


def positive(value):
    return type(value) is int and value > 0


def numbered(value, maximum):
    return type(value) is int and 0 <= value < maximum


def source_path(value):
    return (isinstance(value, str) and 0 < len(value) <= 800 and '\\' not in value
            and ':' not in value and not any(ord(character) < 32 for character in value)
            and not any(part in {'', '.', '..'} for part in value.split('/')))


def unpack(raw, receipt):
    if len(raw) > ARCHIVE_LIMIT or hashlib.sha256(raw).hexdigest() != receipt:
        raise Unavailable('ARCHIVE_DIGEST_MISMATCH')
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        entries = archive.infolist()
        if (len(entries) != 1 or entries[0].filename != 'jvm-call-index.json'
                or entries[0].file_size > JSON_LIMIT or entries[0].flag_bits & 1
                or entries[0].compress_type not in {zipfile.ZIP_DEFLATED, zipfile.ZIP_STORED}):
            raise Unavailable('INVALID_INDEX_ARCHIVE')
        with archive.open(entries[0]) as stream:
            return json.load(stream)


class Index:
    def __init__(self, data, snapshot):
        schema = data.get('schema') if isinstance(data, dict) else None
        try:
            data = decode_index(data)
        except (ValueError, TypeError, KeyError, IndexError) as error:
            raise Unavailable('INVALID_INDEX_WIRE') from error
        files, methods, calls = (data[key] for key in ('files', 'methods', 'calls'))
        # Only schema 3 has passed the shared compact row and expansion checks.
        method_limit = MAX_METHODS if schema == 3 else LEGACY_MAX_METHODS
        if (type(data['schema']) is not int or data['schema'] not in {1, 2} or not isinstance(files, list) or len(files) > MAX_SOURCE_FILES
                or not isinstance(methods, list) or len(methods) > method_limit or not isinstance(calls, list) or len(calls) > 1200000):
            raise Unavailable('INVALID_INDEX_BOUNDS')
        self.files = files
        self.methods = methods
        self.schema = schema
        self.artifact_identity = {key: data[key] for key in ('analyzed_sha', 'tree_sha') if key in data}
        self.by_key = {}
        self.by_path = defaultdict(list)
        self.incoming = defaultdict(list)
        self.generated = {}
        origins = data.get('generated_origins', [])
        tasks = data.get('generation_tasks', [])
        if (not isinstance(origins, list) or len(origins) > len(files)
                or not isinstance(tasks, list) or len(tasks) > 256):
            raise Unavailable('INVALID_GENERATED_ORIGINS')
        # Validate each generator's inputs once, even when thousands of output
        # files share it. A partial manifest must still hide all affected rows.
        visible_tasks = set()
        for index, task in enumerate(tasks):
            inputs = task.get('inputs')
            if (not isinstance(task.get('task'), str) or not re.fullmatch(r'(?::[A-Za-z0-9_.-]+)+', task['task'])
                    or not isinstance(task.get('task_type'), str) or not re.fullmatch(r'[A-Za-z0-9_.$]{1,300}', task['task_type'])
                    or task.get('input_coverage') != 'TRACKED_TASK_INPUTS_AND_BUILD_DEFINITIONS'
                    or not isinstance(inputs, list) or not 1 <= len(inputs) <= 16000):
                raise Unavailable('INVALID_GENERATED_ORIGIN')
            paths = set()
            complete = True
            for path, blob in inputs:
                if not source_path(path) or path in paths or not isinstance(blob, str) or not SHA.fullmatch(blob):
                    raise Unavailable('INVALID_GENERATOR_INPUT')
                paths.add(path)
                current = snapshot['manifest'].get(path)
                if current is None:
                    complete = False
                elif current['sha'] != blob:
                    raise Unavailable('GENERATOR_INPUT_BLOB_MISMATCH')
            if complete:
                visible_tasks.add(index)
        visible_generated = set()
        for origin in origins:
            file, task = origin.get('file'), origin.get('task_index')
            if not numbered(file, len(files)) or file in self.generated or not numbered(task, len(tasks)):
                raise Unavailable('INVALID_GENERATED_ORIGIN')
            self.generated[file] = tasks[task]
            if task in visible_tasks:
                visible_generated.add(file)
        visible, source_paths = set(), set()
        for i, (path, blob, lines) in enumerate(files):
            if (not source_path(path) or not path.endswith(('.kt', '.java'))
                    or path in source_paths or not isinstance(blob, str) or not SHA.fullmatch(blob) or not positive(lines)):
                raise Unavailable('INVALID_INDEX_SOURCE')
            source_paths.add(path)
            current = snapshot['manifest'].get(path)
            if current is not None and current['sha'] != blob:
                raise Unavailable('INDEX_SOURCE_BLOB_MISMATCH')
            if current is not None or i in visible_generated:
                visible.add(i)
        self.visible_files = visible
        self.all_keys = set()
        for i, (key, file, line, fingerprint) in enumerate(methods):
            if (not isinstance(key, str) or not 1 < len(key) <= 8192 or '(' not in key or not numbered(file, len(files))
                    or not numbered(line, files[file][2] + 1) or not isinstance(fingerprint, str)
                    or not DIGEST.fullmatch(fingerprint) or key in self.all_keys):
                raise Unavailable('INVALID_INDEX_METHOD')
            self.all_keys.add(key)
            if file in visible:
                self.by_key[key] = i
                self.by_path[files[file][0]].append(i)
        self.method_lines = data.get('method_lines')
        if self.method_lines is not None:
            if not isinstance(self.method_lines, list) or len(self.method_lines) != len(methods):
                raise Unavailable('INVALID_COMPILER_LINE_TABLE')
            count = 0
            for i, lines in enumerate(self.method_lines):
                if (not isinstance(lines, list) or len(lines) > 200000 or
                        any(not positive(line) or line > files[methods[i][1]][2] for line in lines)
                        or lines != sorted(set(lines))):
                    raise Unavailable('INVALID_COMPILER_LINE_TABLE')
                count += len(lines)
                if count > 4000000:
                    raise Unavailable('COMPILER_LINE_TABLE_TOO_LARGE')
        self.observed_lines = {}
        self.runtime_receipt = None
        runtime = data.get('runtime_coverage')
        if runtime is not None:
            compiled = data.get('compiled_class_files')
            if (not isinstance(runtime, dict) or runtime.get('kind') != 'JACOCO_EXECUTED_LINES'
                    or not isinstance(runtime.get('report_sha256'), str) or not DIGEST.fullmatch(runtime['report_sha256'])
                    or not positive(runtime.get('session_count'))
                    or not numbered(runtime.get('unmapped_source_files'), 1000000)
                    or not isinstance(runtime.get('lines'), list) or len(runtime['lines']) > 1200000
                    or not isinstance(compiled, dict) or not 1 <= len(compiled) <= 160000
                    or any(not source_path(path) or not path.endswith('.class') or not isinstance(digest, str)
                           or not DIGEST.fullmatch(digest) for path, digest in compiled.items())
                    or runtime.get('compiled_classes_sha256') != hashlib.sha256(
                        json.dumps(compiled, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
                    or any(runtime.get(key) != data.get('commit_sha' if key == 'source_sha' else key)
                           for key in ('source_sha', 'analyzed_sha', 'tree_sha', 'run_id', 'run_attempt'))):
                raise Unavailable('INVALID_RUNTIME_OBSERVATION')
            for file, line, instructions, branches in runtime['lines']:
                if (not numbered(file, len(files)) or not positive(line) or line > files[file][2]
                        or not numbered(instructions, 2 ** 31) or not numbered(branches, 2 ** 31)
                        or instructions + branches == 0 or (file, line) in self.observed_lines):
                    raise Unavailable('INVALID_RUNTIME_LINE')
                self.observed_lines[file, line] = (instructions, branches)
            self.runtime_receipt = {key: runtime[key] for key in ('kind', 'report_sha256', 'compiled_classes_sha256', 'session_count', 'unmapped_source_files')}
        # Hidden artifact keys are used internally only to distinguish missing
        # authorization/coverage from an actual method addition or removal.
        self.coverage = {'artifact_source_files': len(files), 'visible_source_files': len(visible),
                         'artifact_methods': len(methods), 'visible_methods': len(self.by_key),
                         'manifest_complete': not snapshot.get('tree_frontier') and not snapshot.get('session_subset'),
                         'all_artifact_methods_visible': len(self.by_key) == len(methods),
                         'generated_source_files': len(self.generated),
                         'visible_generated_source_files': len(visible & self.generated.keys())}
        for caller, target, line in calls:
            if (not numbered(caller, len(methods)) or not numbered(target, len(methods))
                    or not numbered(line, files[methods[caller][1]][2] + 1)):
                raise Unavailable('INVALID_INDEX_CALL')
            if methods[caller][1] in visible and methods[target][1] in visible:
                self.incoming[target].append((caller, line))
        self.type_graph = None
        if self.schema in {2, 3}:
            try:
                self.type_graph = Hierarchy(data, files, methods, visible)
            except (ValueError, TypeError, KeyError, IndexError) as error:
                raise Unavailable('INVALID_INDEX_HIERARCHY') from error

    def semantic_fingerprint(self, method, *, hierarchy=False):
        return (self.type_graph.semantic_fingerprint(method) if hierarchy and self.type_graph
                else self.methods[method][3])

    def seeds(self, paths, symbol):
        seeds = {i for path in paths for i in self.by_path.get(path, ())}
        if not symbol:
            return seeds
        rows = self.by_path.get(symbol['path'], ())
        if symbol['kind'] == 'file':
            return seeds.union(rows)
        # Names alone conflate overloads and nested declarations. Bind to both the source
        # declaration range and the method's emitted JVM name, else suggest a descriptor.
        selected = [i for i in rows if symbol['line'] <= self.methods[i][2] <= symbol['end_line']
                    and self.methods[i][0].split('(', 1)[0].rsplit('.', 1)[-1] == symbol['name']]
        if len(selected) != 1:
            raise Unavailable('METHOD_MAPPING_AMBIGUOUS' if selected else 'NO_COMPILER_METHOD_FOR_SYMBOL')
        return seeds.union(selected)

    def describe(self, i):
        key, file, line, _ = self.methods[i]
        path, blob, _ = self.files[file]
        return {'symbol': key, 'path': path, 'line': line, 'blob_sha': blob,
                **({'generated_origin': self.describe_origin(file)} if file in self.generated else {})}

    def describe_origin(self, file):
        origin = self.generated[file]
        return {key: origin[key] for key in ('task', 'task_type', 'input_coverage')} | {
            'inputs': origin['inputs'][:10], 'input_count': len(origin['inputs']), 'truncated': len(origin['inputs']) > 10,
            'inputs_sha256': hashlib.sha256(json.dumps(origin['inputs'], separators=(',', ':')).encode()).hexdigest()}

    def runtime(self, paths, limit):
        if self.runtime_receipt is None:
            return {'status': 'NOT_OBSERVED', 'runtime_receiver': 'UNOBSERVED'}
        selected = set(paths)
        rows = []
        for (file, line), (instructions, branches) in self.observed_lines.items():
            path, blob, _ = self.files[file]
            if file not in self.visible_files or selected and path not in selected:
                continue
            methods = [self.methods[i][0] for i in self.by_path[path]
                       if self.method_lines is not None and line in self.method_lines[i]]
            rows.append({'path': path, 'blob_sha': blob, 'line': line,
                         'executed_instructions': instructions, 'covered_branches': branches,
                         'compiler_methods': methods[:10], 'methods_truncated': len(methods) > 10,
                         **({'generated_origin': self.describe_origin(file)} if file in self.generated else {})})
            if len(rows) > limit:
                break
        return dict(self.runtime_receipt, status='OBSERVED_SOURCE_LINES', lines=rows[:limit], truncated=len(rows) > limit,
                    runtime_receiver='UNOBSERVED', confidence='EXECUTED_LINE_AT_COMPILED_REVISION',
                    qualification='Executed instructions/branches at source lines; compiler methods are line-table mappings, not observed call edges or runtime receivers.')

    def diagnose(self, log, limit):
        frames = list(re.finditer(r'(?m)^\s*at\s+(?:[\w.@-]*/){0,2}([\w.$]+)\.([\w$<>-]+)\(([^():/\\]+\.(?:kt|java)):(\d{1,9})\)', log))
        rows, paths = [], set()
        for frame in frames[:limit]:
            owner, name, filename, number = frame.groups()
            line = int(number)
            prefix = owner.replace('.', '/') + '.' + name + '('
            candidates = [i for key, i in self.by_key.items() if key.startswith(prefix)
                          and self.files[self.methods[i][1]][0].rsplit('/', 1)[-1] == filename
                          and self.method_lines is not None and line in self.method_lines[i]]
            mapped = [dict(self.describe(i), observed_line=line) for i in candidates[:10]]
            paths.update(row['path'] for row in mapped)
            rows.append({'frame': frame.group(0).strip(), 'source_line': line, 'methods': mapped,
                         'status': 'COMPILER_LINE_MAPPING' if len(candidates) == 1 else 'AMBIGUOUS' if candidates else 'UNMAPPED',
                         'truncated': len(candidates) > 10})
        return {'status': 'COMPILER_SOURCE_MAPPING', 'confidence': 'JVM_DEBUG_LINE_TABLE', 'frames': rows,
                'truncated': len(frames) > limit, 'input_observation': 'CALLER_SUPPLIED_UNVERIFIED',
                'root_cause_proven': False, 'runtime_receiver': 'UNOBSERVED',
                'runtime_coverage': self.runtime(paths, limit) if paths else {'status': 'NO_MAPPED_SOURCE_LINES'},
                'qualification': 'Stack excerpt matching does not establish which binary produced the log. Separate workflow coverage records measured execution at the selected revision.'}

    def impact(self, seeds, depth, limit):
        if not seeds:
            raise Unavailable('NO_MATCHING_COMPILED_METHODS')
        admitted_seeds = set(sorted(seeds)[:MAX_IMPACT_SEEDS])
        parents = {i: None for i in admitted_seeds}
        queue = deque((i, 0) for i in sorted(admitted_seeds))
        callers, tests = [], []
        reported_seeds = set()
        visited_at_limit = False
        omitted = False
        hierarchy = self.type_graph.query() if self.type_graph else None
        edges = {}
        possible_dispatch = False
        while queue:
            target, distance = queue.popleft()
            if distance >= depth:
                continue
            incoming = (hierarchy.incoming(target) if hierarchy else
                        [(caller, line, None) for caller, line in self.incoming.get(target, ())])
            for caller, line, relationship in incoming:
                if caller in seeds and caller not in admitted_seeds:
                    # Never let an omitted seed re-enter through an incoming edge.
                    omitted = True
                    continue
                if caller in parents:
                    # A caller or test changed in the same revision can itself be a seed.
                    # Preserve its call to a different seed, without enqueuing a cycle.
                    if caller not in seeds or caller in reported_seeds or caller == target:
                        continue
                else:
                    if len(parents) >= MAX_IMPACT_VISITED:
                        visited_at_limit = True
                        queue.clear()
                        break
                    parents[caller] = target
                    edges[caller, target] = relationship
                    queue.append((caller, distance + 1))
                key, file, _, _ = self.methods[caller]
                path, blob, _ = self.files[file]
                target_list = tests if is_test(path) else callers
                if len(target_list) >= limit:
                    omitted = True
                    continue
                chain = [key]
                relationships = []
                current = target
                source = caller
                while current is not None:
                    chain.append(self.methods[current][0])
                    edge = relationship if source == caller else edges.get((source, current))
                    if edge is not None:
                        relationships.append(dict(edge, source=self.methods[source][0], target=self.methods[current][0]))
                        possible_dispatch |= edge['confidence'] == 'JVM_POSSIBLE_DISPATCH'
                    source = current
                    current = parents[current]
                if caller in seeds:
                    if key == chain[-1]:
                        continue
                    reported_seeds.add(caller)
                target_list.append({'path': path, 'blob_sha': blob, 'line': line, 'chain': chain,
                                    **({'relationships': relationships} if hierarchy else {})})
        hierarchy_info = hierarchy.coverage() if hierarchy else None
        return {'status': 'COMPILER_BACKED', 'confidence': 'JVM_POSSIBLE_DISPATCH' if possible_dispatch else 'JVM_INVOKE_INSTRUCTION', 'selected_methods': len(seeds),
                'methods': [self.describe(i) for i in sorted(admitted_seeds)[:limit]], 'callers': callers, 'tests': tests,
                'visited_methods': len(parents), 'omitted_seed_methods': len(seeds) - len(admitted_seeds),
                'truncated': visited_at_limit or omitted or len(seeds) > min(limit, MAX_IMPACT_SEEDS) or bool(hierarchy_info and hierarchy_info['truncated']),
                'max_depth': depth, 'source_coverage': self.coverage,
                'runtime_coverage': self.runtime({self.files[self.methods[i][1]][0] for i in admitted_seeds}, limit),
                'test_execution': 'NOT_RUN', 'qualification': HIERARCHY_QUALIFICATION if hierarchy else QUALIFICATION,
                **({'hierarchy_coverage': hierarchy_info, 'runtime_receiver': 'UNOBSERVED'} if hierarchy else {})}

    def hierarchy(self, paths, symbol, descriptor, depth, limit):
        if not self.type_graph:
            raise Unavailable('HIERARCHY_METADATA_UNAVAILABLE')
        types, methods, selected_methods = self.type_graph, self.methods, set()
        if descriptor:
            if descriptor in self.by_key:
                selected_methods = {self.by_key[descriptor]}
                selected = {types.owners[next(iter(selected_methods))]}
            else:
                selected = {owner for owner in types.visible if descriptor in {owner, owner.replace('/', '.').replace('$', '.')}}
                if len(selected) != 1:
                    raise Unavailable('JVM_TYPE_OR_METHOD_NOT_FOUND')
        elif symbol and symbol['kind'] not in {'file', 'class', 'interface', 'object', 'enum'}:
            selected_methods = self.seeds((), symbol)
            selected = {types.owners[method] for method in selected_methods}
        else:
            selected_paths = set(paths) | ({symbol['path']} if symbol else set())
            selected = {owner for owner in types.visible if not selected_paths or types.files[types.classes[owner][0]][0] in selected_paths}
            if symbol and symbol['kind'] != 'file':
                selected = {owner for owner in selected if owner.rsplit('/', 1)[-1].rsplit('$', 1)[-1] == symbol['name']}
                if len(selected) != 1:
                    raise Unavailable('COMPILER_TYPE_MAPPING_AMBIGUOUS')
        if not selected:
            raise Unavailable('NO_MATCHING_COMPILED_TYPES')
        query = types.query()
        admitted = set(sorted(selected)[:MAX_IMPACT_SEEDS])
        pending, visited = deque((owner, 0) for owner in sorted(admitted)), set(admitted)
        type_rows, method_rows, seen_edges, seen_methods = [], [], set(), set()
        omitted = len(selected) > len(admitted)
        def type_edge(child, parent):
            nonlocal omitted
            edge = (child, parent)
            if edge in seen_edges:
                return
            seen_edges.add(edge)
            if len(type_rows) >= limit:
                omitted = True
                return
            relation = 'IMPLEMENTS' if parent in types.classes[child][3] and not types.classes[child][1] & INTERFACE else 'EXTENDS'
            type_rows.append({'source': types.describe(child), 'target': types.describe(parent), 'relation': relation,
                              'confidence': 'JVM_CLASS_DECLARATION'})
        def method_edge(owner, method, parent, relation):
            nonlocal omitted
            key = (owner, method, parent, relation)
            if key in seen_methods:
                return
            seen_methods.add(key)
            if len(method_rows) >= limit:
                omitted = True
                return
            method_rows.append({'type': types.describe(owner), 'method': self.describe(method),
                                'declaration': self.describe(parent), 'relation': relation,
                                'confidence': 'JVM_OVERRIDE_DECLARATION' if relation == 'OVERRIDES' else 'JVM_INHERITED_DECLARATION'})
        try:
            while pending:
                owner, distance = pending.popleft()
                query.step()
                if distance >= depth:
                    continue
                _, _, parent, interfaces = types.classes[owner]
                neighbors = [(owner, name) for name in (parent, *interfaces) if name]
                neighbors.extend((child, owner) for child in types.children[owner])
                for child, parent in neighbors:
                    if not query.known(child) or not query.known(parent):
                        continue
                    type_edge(child, parent)
                    other = parent if child == owner else child
                    if other not in visited:
                        if len(visited) >= MAX_IMPACT_VISITED:
                            omitted = True
                            pending.clear()
                            break
                        visited.add(other)
                        pending.append((other, distance + 1))
            for owner in sorted(admitted):
                declarations = types.declarations[owner]
                for ancestor in query.ancestors(owner):
                    for signature, parent in types.declarations[ancestor].items():
                        query.step()
                        if signature.startswith('<') or types.access[parent] & PRIVATE:
                            continue
                        method = declarations.get(signature)
                        if method is not None:
                            if (not selected_methods or method in selected_methods) and query.overrides(method, parent):
                                method_edge(owner, method, parent, 'OVERRIDES')
                        elif not selected_methods:
                            if (not types.access[parent] & (PUBLIC | PROTECTED)
                                    and owner.rpartition('/')[0] != ancestor.rpartition('/')[0]):
                                continue
                            resolved = query.declaration(owner, signature, 184 if types.access[parent] & STATIC else 182)
                            if resolved == parent:
                                method_edge(owner, parent, parent, 'INHERITS')
        except SearchLimit:
            pass
        coverage = query.coverage()
        return {'status': 'COMPILER_BACKED', 'confidence': 'JVM_CLASS_HIERARCHY', 'selected_types': len(selected),
                'types': [types.describe(owner) for owner in sorted(visited)[:limit]], 'type_relations': type_rows,
                'method_relations': method_rows, 'visited_types': len(visited), 'max_depth': depth,
                'omitted_selected_types': len(selected) - len(admitted),
                'truncated': omitted or len(visited) > limit or coverage['truncated'], 'source_coverage': self.coverage,
                'hierarchy_coverage': coverage, 'runtime_receiver': 'UNOBSERVED', 'test_execution': 'NOT_RUN',
                'qualification': HIERARCHY_QUALIFICATION}


class CompilerEvidence:
    def __init__(self, backend):
        self.backend = backend
        self.cache = OrderedDict()
        self.lock = threading.Lock()

    def load(self, namespace, snapshot):
        repository, sha = snapshot['repository'], snapshot['sha']
        if not hasattr(self.backend, 'download_graph_artifact'):
            raise Unavailable('CONNECTED_ACTIONS_READ_REQUIRED')
        root = '/repos/' + repository
        name = 'jvm-call-index-' + sha
        listing = self.backend.api(root + '/actions/artifacts?name=' + name + '&per_page=10')
        for artifact in listing['artifacts']:
            if artifact.get('name') != name or artifact.get('expired') is not False:
                continue
            receipt = artifact.get('digest') or ''
            artifact_id = artifact.get('id')
            run_id = (artifact.get('workflow_run') or {}).get('id')
            if (not positive(artifact_id) or not positive(run_id) or not re.fullmatch(r'sha256:[0-9a-f]{64}', receipt)
                    or not positive(artifact.get('size_in_bytes')) or artifact['size_in_bytes'] > ARCHIVE_LIMIT):
                continue
            run = self.backend.api(root + '/actions/runs/' + str(run_id))
            if (run.get('id') != run_id or run.get('path') != '.github/workflows/pr-validation.yml'
                    or run.get('status') != 'completed' or run.get('conclusion') != 'success'
                    or not positive(run.get('run_attempt')) or run['repository']['full_name'].lower() != repository.lower()
                    or run['head_repository']['full_name'].lower() != repository.lower()):
                continue
            key = (namespace, sha, manifest_identity(snapshot), artifact_id, receipt, run_id, run['run_attempt'])
            provenance = {'source_sha': sha, 'artifact_id': artifact_id, 'run_id': run_id, 'run_attempt': run['run_attempt'],
                          'artifact_sha256': receipt[7:]}
            with self.lock:
                if key in self.cache:
                    self.cache.move_to_end(key)
                    index = self.cache[key]
                    return index, dict(provenance, **index.artifact_identity, index_schema=index.schema)
            raw = self.backend.download_graph_artifact(repository, artifact_id, ARCHIVE_LIMIT)
            data = unpack(raw, receipt[7:])
            analyzed = data['analyzed_sha']
            if (data['commit_sha'] != sha or str(run_id) != data['run_id'] or str(run['run_attempt']) != data['run_attempt']
                    or not SHA.fullmatch(analyzed) or not SHA.fullmatch(data['tree_sha'])):
                continue
            commit = self.backend.api(root + '/git/commits/' + analyzed)
            if commit['sha'] != analyzed or commit['tree']['sha'] != data['tree_sha']:
                continue
            # A PR workflow can compile a synthetic merge. Bind it to a PR head only
            # if both Git trees are identical and GitHub ties that commit to this run.
            parents = {row['sha'] for row in commit.get('parents', [])}
            if sha == analyzed:
                if run['head_sha'] != sha:
                    continue
            else:
                head = run['head_sha']
                pr_heads = {pr.get('head', {}).get('sha') for pr in run.get('pull_requests', [])}
                if sha not in parents or not (head == sha or (head == analyzed and sha in pr_heads)):
                    continue
                selected = self.backend.api(root + '/git/commits/' + sha)
                if selected.get('sha') != sha or selected['tree']['sha'] != data['tree_sha']:
                    continue
            index = Index(data, snapshot)
            with self.lock:
                self.cache[key] = index
                while len(self.cache) > 2:
                    self.cache.popitem(last=False)
            return index, dict(provenance, **index.artifact_identity, index_schema=index.schema)
        raise Unavailable('NO_QUALIFIED_WORKFLOW_ARTIFACT')

    def impact(self, namespace, snapshot, paths, symbol, depth, limit, previous=None, descriptor=None):
        try:
            index, receipt = self.load(namespace, snapshot)
            change_info = {}
            if previous:
                before, base_receipt = self.load(namespace, previous)
                hierarchy = index.type_graph is not None and before.type_graph is not None
                seeds = {i for key, i in index.by_key.items()
                         if key not in before.all_keys or key in before.by_key and
                         index.semantic_fingerprint(i, hierarchy=hierarchy) !=
                         before.semantic_fingerprint(before.by_key[key], hierarchy=hierarchy)}
                hierarchy_changed = {index.methods[i][0] for i in seeds
                    if hierarchy and index.methods[i][0] in before.by_key
                    and index.semantic_fingerprint(i, hierarchy=True)[1:] !=
                    before.semantic_fingerprint(before.by_key[index.methods[i][0]], hierarchy=True)[1:]}
                removed = sorted(before.by_key.keys() - index.all_keys)
                added = sum(1 for i in seeds if index.methods[i][0] not in before.all_keys)
                unavailable = ((index.by_key.keys() & before.all_keys) - before.by_key.keys() |
                               (before.by_key.keys() & index.all_keys) - index.by_key.keys())
                complete = (not unavailable and all(coverage['manifest_complete'] and coverage['all_artifact_methods_visible']
                            for coverage in (before.coverage, index.coverage)))
                change_info = {'base_sha': previous['sha'], 'base_artifact_id': base_receipt['artifact_id'],
                               'base_artifact_sha256': base_receipt['artifact_sha256'],
                               'base_analyzed_sha': base_receipt['analyzed_sha'], 'base_tree_sha': base_receipt['tree_sha'],
                               'base_run_id': base_receipt['run_id'], 'base_run_attempt': base_receipt['run_attempt'],
                               'added_method_count': added, 'modified_method_count': len(seeds) - added,
                               'removed_method_count': len(removed), 'uncompared_method_count': len(unavailable),
                               'comparison_coverage_complete': complete, 'base_source_coverage': before.coverage,
                               'source_coverage': index.coverage,
                               'hierarchy_comparison': 'AVAILABLE' if hierarchy else 'UNAVAILABLE',
                               'hierarchy_changed_method_count': len(hierarchy_changed)}
                if removed or hierarchy_changed:
                    prior = before.impact({before.by_key[key] for key in set(removed) | hierarchy_changed}, depth, min(limit, 4))
                    change_info.update(removed_methods=[row for row in prior['methods'] if row['symbol'] in removed],
                                       base_relationship_methods=[row for row in prior['methods'] if row['symbol'] in hierarchy_changed],
                                       base_callers=prior['callers'],
                                       base_tests=prior['tests'], base_truncated=prior['truncated'])
                if not seeds:
                    return dict(receipt, **change_info,
                                status='NO_CHANGED_HEAD_METHODS' if complete else 'NO_CHANGED_VISIBLE_HEAD_METHODS',
                                confidence='METHOD_AND_HIERARCHY_FINGERPRINT' if hierarchy else 'METHOD_BYTECODE_FINGERPRINT',
                                test_execution='NOT_RUN')
            elif descriptor:
                if descriptor not in index.by_key:
                    raise Unavailable('JVM_DESCRIPTOR_NOT_FOUND')
                seeds = {index.by_key[descriptor]}
            else:
                seeds = index.seeds(paths, symbol)
            return dict(index.impact(seeds, depth, min(limit, 6)), **receipt, **change_info)
        except InterruptedError:
            raise
        except Unavailable as error:
            reason = str(error)
        except (OSError, ValueError, TypeError, KeyError, IndexError,
                AttributeError, zipfile.BadZipFile, NotImplementedError, RecursionError):
            reason = 'COMPILER_EVIDENCE_UNAVAILABLE'
        return {'status': 'LEXICAL_FALLBACK', 'confidence': 'SOURCE_CANDIDATE', 'reason': reason,
                'source_sha': snapshot['sha'], 'test_execution': 'NOT_RUN'}

    def hierarchy(self, namespace, snapshot, paths, symbol, depth, limit, descriptor=None):
        receipt = {'source_sha': snapshot['sha']}
        try:
            index, receipt = self.load(namespace, snapshot)
            return dict(index.hierarchy(paths, symbol, descriptor, depth, min(limit, 30)), **receipt)
        except InterruptedError:
            raise
        except Unavailable as error:
            reason = str(error)
        except (OSError, ValueError, TypeError, KeyError, IndexError,
                AttributeError, zipfile.BadZipFile, NotImplementedError, RecursionError):
            reason = 'COMPILER_EVIDENCE_UNAVAILABLE'
        return dict(receipt, status='LEXICAL_FALLBACK', confidence='SOURCE_CANDIDATE', reason=reason,
                    test_execution='NOT_RUN', runtime_receiver='UNOBSERVED')

    def diagnose(self, namespace, snapshot, log, limit):
        receipt = {'source_sha': snapshot['sha']}
        try:
            index, receipt = self.load(namespace, snapshot)
            return dict(index.diagnose(log, min(limit, 30)), **receipt)
        except InterruptedError:
            raise
        except Unavailable as error:
            reason = str(error)
        except (OSError, ValueError, TypeError, KeyError, IndexError,
                AttributeError, zipfile.BadZipFile, NotImplementedError, RecursionError):
            reason = 'COMPILER_EVIDENCE_UNAVAILABLE'
        return dict(receipt, status='LEXICAL_FALLBACK', confidence='SOURCE_CANDIDATE', reason=reason,
                    input_observation='CALLER_SUPPLIED_UNVERIFIED', runtime_receiver='UNOBSERVED')
