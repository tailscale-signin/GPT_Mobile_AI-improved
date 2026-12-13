"""Identify private call components disconnected from known JVM entry paths."""
from collections import deque

from .source_roles import is_test
from .jvm_hierarchy import ABSTRACT, PRIVATE, PROTECTED, PUBLIC
from .jvm_impact import Unavailable

MAX_METHODS = 5000
MAX_EDGES = 100000
SYNTHETIC, BRIDGE, NATIVE = 0x1000, 0x0040, 0x0100


def _entry(index, method):
    """Treat anything outside an ordinary private source method as a possible root."""
    h = index.type_graph
    flags = h.access[method]
    _, file, line, _ = index.methods[method]
    if (not flags & PRIVATE or flags & (PUBLIC | PROTECTED | ABSTRACT | SYNTHETIC | BRIDGE | NATIVE)
            or h.classes[h.owners[method]][1] & SYNTHETIC or not line or is_test(index.files[file][0])):
        return True
    name = h.signatures[method].partition('(')[0]
    return name.startswith('<') or name in {'readObject', 'writeObject', 'readResolve', 'writeReplace', 'readObjectNoData'}


def inspect(index, method):
    h = index.type_graph
    if (not index.coverage['manifest_complete'] or not index.coverage['all_artifact_methods_visible']
            or index.coverage['artifact_source_files'] != index.coverage['visible_source_files']
            or not h.coverage['all_artifact_classes_visible'] or h.coverage['excluded_classes']):
        raise Unavailable('INCOMPLETE_COMPILER_COVERAGE')
    if _entry(index, method):
        raise Unavailable('NOT_A_PRIVATE_SOURCE_METHOD')
    # Reverse search finds self-recursion and mutually recursive islands too.
    # A missing edge in either representation invalidates a negative finding.
    queue = deque([method])
    seen = {method}
    links = {}
    steps = 0
    result = dict(analysis='jvm.private_static_reachability', deletion_authorized=False,
                  evidence_scope='Indexed direct calls in this build only. Reflection, method handles, native code, '
                                 'inlining and other variants may introduce paths.')
    while queue:
        target = queue.popleft()
        if _entry(index, target):
            chain = []
            while target != method and len(chain) < 8:
                callee, line = links[target]
                chain.append(dict(index.describe(target), call_line=line))
                target = callee
            return dict(result, status='POSSIBLE_ENTRY_PATH', callers=chain, more_callers=target != method)
        incoming = index.incoming.get(target, ())
        invocations = h.by_signature.get(h.signatures[target], ())
        steps += len(incoming) + len(invocations)
        if steps > MAX_EDGES:
            raise Unavailable('REACHABILITY_SEARCH_LIMIT')
        exact = {(caller, line) for caller, owner, _, line in invocations if owner == h.owners[target]}
        if exact != set(incoming):
            raise Unavailable('INCONSISTENT_COMPILER_EDGES')
        for caller, line in incoming:
            if caller not in seen:
                if len(seen) >= MAX_METHODS:
                    raise Unavailable('REACHABILITY_SEARCH_LIMIT')
                links[caller] = target, line
                queue.append(caller)
                seen.add(caller)
    sample = [index.describe(i) for i in sorted(seen - {method})[:6]]
    return dict(result, status='NO_STATIC_ENTRY_CANDIDATE', private_methods_checked=len(seen),
                direct_call_sites=len(index.incoming.get(method, ())), private_callers=sample,
                omitted_callers=len(seen) - 1 - len(sample))
