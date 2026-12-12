"""Map exact JVM descriptors and observed CI stack frames through a verified compiler artifact."""
import re

from .jvm_impact import Unavailable
from .jvm_hierarchy import method_key
from v14.engineering_ci_failure import LogBudgetExceeded

# The CI reader already restricts, bounds and redacts the log. Match a complete
# frame in its excerpt, never a substring of a command, or a path to fetch.
FRAME = re.compile(r'^(?:\d{4}-\d\d-\d\dT[\d:.]{8,24}Z\s+)?\s*at\s+'
                   r'([\w.$<>-]{1,1024})\(([^():/\\\r\n]{1,255}):([1-9]\d{0,7})\)\s*$')
SYNTHETIC = 0x1000
BRIDGE = 0x0040


def validate(request):
    method_key(request.get('symbol'))
    if request['action'] == 'runtime_origin':
        for field in ('run_id', 'run_attempt', 'job_id'):
            value = request.get(field)
            if type(value) is not int or not 0 < value < 2**63:
                raise ValueError('Select a specific CI run, attempt and job')


def _log(reader, request):
    repo, head = request['repository'], request['commit_sha']
    run, attempt, job = (request[k] for k in ('run_id', 'run_attempt', 'job_id'))
    root = '/repos/' + repo + '/actions'
    run_path = f'{root}/runs/{run}/attempts/{attempt}'
    observed = reader.api(run_path)
    if (observed.get('id') != run or observed.get('run_attempt') != attempt
            or observed.get('head_sha') != head or observed.get('status') != 'completed'
            or any((observed.get(key) or {}).get('full_name', '').lower() != repo.lower()
                   for key in ('repository', 'head_repository'))):
        raise Unavailable('RUN_IDENTITY_MISMATCH')
    matches = [row for row in reader.paged(run_path + '/jobs', 'jobs') if row.get('id') == job]
    if (len(matches) != 1 or matches[0].get('run_id') != run or matches[0].get('run_attempt') != attempt
            or matches[0].get('head_sha') != head or matches[0].get('status') != 'completed'):
        raise Unavailable('JOB_IDENTITY_MISMATCH')
    raw = reader.api(f'{root}/jobs/{job}/logs', text=True)
    if not isinstance(raw, str) or len(raw) > 12000:
        raise Unavailable('NO_BOUNDED_LOG')
    return raw


def resolve(compiler, namespace, snapshot, request):
    try:
        index, build = compiler.load(namespace, snapshot)
        key = request['symbol']
        method = index.by_key.get(key)
        if method is None or not index.type_graph:
            raise Unavailable('NO_VISIBLE_COMPILED_DESCRIPTOR')
        hierarchy = index.type_graph
        owner, signature = method_key(key)
        source = index.describe(method)
        if not source['line']:
            raise Unavailable('NO_SOURCE_POSITION')
        access = hierarchy.access[method]
        markers = [tag for flag, tag in [(SYNTHETIC, 'SYNTHETIC_METHOD'), (BRIDGE, 'BRIDGE_METHOD')] if access & flag]
        if hierarchy.classes[owner][1] & SYNTHETIC:
            markers.append('SYNTHETIC_CLASS')
        result = dict(build=build, declaration=source, bytecode_sha256=index.methods[method][3],
                      generation_markers=markers, status='COMPILER_MAPPED', execution_verified=False)
        if request['action'] == 'static_reachability':
            from .jvm_reachability import inspect
            return dict(result, **inspect(index, method))
        if request['action'] == 'build_origin':
            return result
        # A JVM trace omits descriptors. Do not manufacture one when several
        # overloads, including compiler bridges, could account for a frame.
        name = signature.split('(', 1)[0]
        if sum(k.split('(', 1)[0] == name for k in hierarchy.declarations[owner]) != 1:
            raise Unavailable('AMBIGUOUS_OVERLOAD')
        qualified = owner.replace('/', '.') + '.' + name
        path, _, length = index.files[index.methods[method][1]]
        lines = set()
        for raw in _log(compiler.backend, request).splitlines():
            frame = FRAME.fullmatch(raw)
            if (frame and frame[1] == qualified and frame[2] == path.rsplit('/', 1)[-1]
                    and int(frame[3]) <= length):
                lines.add(int(frame[3]))
        if not lines:
            raise Unavailable('NO_MATCHING_FRAME_IN_EXCERPT')
        result.update(status='OBSERVED_CI_FRAME', observed_lines=sorted(lines)[:32], omitted_lines=max(0, len(lines)-32),
                      observation={k: request[k] for k in ('run_id', 'run_attempt', 'job_id', 'commit_sha')},
                      evidence_scope='Untrusted log frame matched to a unique compiled method and revision. No execution attestation.')
        return result
    except (Unavailable, LogBudgetExceeded) as error:
        return {'status': 'UNAVAILABLE', 'reason': str(error) if isinstance(error, Unavailable) else 'LOG_BUDGET',
                'execution_verified': False}
