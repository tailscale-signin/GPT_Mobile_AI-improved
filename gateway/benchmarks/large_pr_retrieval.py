"""Offline incident-shaped retrieval fixture using production workspace helpers.

This is not a replay of unavailable model/tool transcripts and is never admitted
to the production intelligence quality rubric. It measures exact ranges, calls,
payload bytes and immutable blob loads under a 64-operation fixture allowance.
"""
import base64
import hashlib
import json
from types import SimpleNamespace

from v14.engineering_backend import blob_sha
from v14.engineering_workspace import act, load_file
from v14.execution_binding import canonical
from v14.task_context import build_bundle
from v14.workspace_progress import strategy

ALLOWANCE = 64
PAGE_LINES = 160
LARGE_FILES = (
    ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunner.kt', 3788, 3200, 'resumeExactContinuation'),
    ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/repository/ChatRepositoryImpl.kt', 9471, 8900, 'retainExactEvidence'),
    ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/presentation/ui/voice/VoiceChatScreen.kt', 2315, 2000, 'renderVerifiedProgress'),
)


def fixture():
    sources, targets = {}, []
    for path, count, line, symbol in LARGE_FILES:
        lines = ['// fixture padding ' + str(index) + '\n' for index in range(1, count + 1)]
        lines[line - 1:line + 3] = ['fun ' + symbol + '() {\n', '    val observed = "exact revision"\n',
                                   '    check(observed.isNotEmpty())\n', '}\n']
        sources[path] = ''.join(lines)
        targets.append({'path': path, 'start_line': line, 'end_line': line + 3, 'symbol': symbol})
    test_path = 'app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/agent/AgentRunnerTest.kt'
    sources[test_path] = 'fun testResumeExactContinuation() { check(true) }\n'
    for number in range(1100 - len(sources)):
        sources['unrelated/module_' + str(number) + '.kt'] = '// unrelated fixture\n'
    tree = {path: {'mode': '100644', 'sha': blob_sha(text)} for path, text in sources.items()}
    identity = hashlib.sha256(canonical(tree).encode()).hexdigest()
    return sources, tree, identity, targets


def _workspace(sources, tree, identity):
    loads = []
    by_blob = {blob_sha(text): text for text in sources.values()}
    def api(endpoint, **_kwargs):
        sha = endpoint.rsplit('/', 1)[-1]
        raw = by_blob[sha].encode()
        loads.append({'blob_sha': sha, 'bytes': len(raw)})
        return {'encoding': 'base64', 'size': len(raw), 'content': base64.b64encode(raw).decode()}
    backend = SimpleNamespace(root=lambda _job: '', api=api, private_artifacts=None)
    job = {'id': 'fixture', 'principal': 'fixture', 'request': {'repository': 'fixture/large-pr'},
           'data': {'head_sha': identity, 'tree': tree, 'files': {}, 'plan': {}, 'workspace_receipts': []}}
    return backend, job, loads


def _covered(ranges, targets):
    return sum(any(row['path'] == target['path'] and row['start_line'] <= target['start_line']
                   and row['end_line'] >= target['end_line'] for row in ranges) for target in targets)


def run():
    sources, tree, identity, targets = fixture()
    backend, job, loads = _workspace(sources, tree, identity)
    inventory, offset, inventory_calls = [], 0, 0
    while True:
        page = act(backend, job, {'action': 'paths', 'head_sha': identity, 'offset': offset})
        inventory_calls += 1
        inventory.extend(page['paths'])
        if page['next_offset'] is None:
            break
        offset = page['next_offset']
    ranges, next_lines, calls, payload_bytes = [], {row['path']: 1 for row in targets}, inventory_calls, 0
    first_target_call = None
    while calls < ALLOWANCE and any(line is not None for line in next_lines.values()):
        for path in next_lines:
            if calls >= ALLOWANCE:
                break
            start = next_lines[path]
            if start is None:
                continue
            receipt = act(backend, job, {'action': 'read', 'head_sha': identity, 'path': path,
                                       'start_line': start, 'line_count': PAGE_LINES})
            ranges.append(receipt)
            calls += 1
            payload_bytes += len(canonical(receipt).encode())
            next_lines[path] = receipt['next_line']
            if first_target_call is None and _covered(ranges, targets):
                first_target_call = calls
    prefix = {'logical_tool_calls': calls, 'source_calls': calls - inventory_calls,
              'target_ranges_observed': _covered(ranges, targets), 'calls_to_first_target_range': first_target_call,
              'source_payload_bytes': payload_bytes, 'blob_loads': len(loads),
              'blob_bytes_loaded': sum(row['bytes'] for row in loads),
              'unread_file_count': sum(line is not None for line in next_lines.values())}
    backend, job, loads = _workspace(sources, tree, identity)
    graph = {'nodes': [dict(path=row['path'], name=row['symbol'], line=row['start_line'], end_line=row['end_line'],
                            blob_sha=tree[row['path']]['sha'], commit_sha=identity) for row in targets]}
    def load(path):
        cached = path in job['data']['files']
        return dict(load_file(backend, job, path), cache_hit=cached)
    arguments = dict(repository='fixture/large-pr', source_sha=identity, source_identity_kind='FROZEN_FIXTURE_MANIFEST',
                     tree=tree, load_source=load, query='Trace exact continuation evidence and verified progress',
                     paths=[row['path'] for row in targets], graph=graph, max_bytes=16384)
    selected = build_bundle(**arguments)
    before_warm = len(loads)
    warm = build_bundle(**arguments)
    targeted = {'logical_tool_calls': inventory_calls + 1, 'source_calls': 1,
                'target_ranges_observed': _covered(selected['selected_ranges'], targets),
                'calls_to_first_target_range': inventory_calls + 1 if selected['selected_ranges'] else None,
                'source_payload_bytes': selected['bytes'], 'blob_loads': before_warm,
                'blob_bytes_loaded': sum(row['bytes'] for row in loads),
                'warm_additional_blob_loads': len(loads) - before_warm,
                'warm_cache': warm['cache'], 'preparation_ms': selected['preparation_ms'],
                'token_count': selected['token_count'], 'token_count_status': selected['token_count_status'],
                'token_estimate': selected['token_estimate'], 'token_estimate_method': selected['token_estimate_method'],
                'related_tests_observed': len(selected['test_candidates']), 'tests_executed': False,
                'coverage': selected['coverage'], 'completion_authority': selected['completion_authority']}
    first_path = targets[0]['path']
    repeated = act(backend, job, {'action': 'read', 'head_sha': identity, 'path': first_path, 'line_count': PAGE_LINES})
    job['data']['workspace_receipts'] = [repeated, repeated, repeated]
    adjustment = strategy(job['data'])
    return {'schema': 'gateway.large-pr-retrieval-fixture.v1', 'evidence_lane': 'SYNTHETIC_OFFLINE_FIXTURE',
            'fixture_digest': identity, 'fixture_origin': 'INCIDENT_SHAPE_NOT_TRANSCRIPT_REPLAY',
            'tool_allowance': ALLOWANCE, 'inventory_files': len(inventory), 'inventory_calls': inventory_calls,
            'target_range_count': len(targets), 'targets': targets,
            'policies': {'prefix_round_robin': prefix, 'pinned_symbol_context': targeted},
            'no_progress_adjustment': adjustment, 'network_calls': 0, 'model_calls': 0, 'paid_trials': 0,
            'quality_score': None, 'full_review_completed': False,
            'limitations': [
                'The fixture provides a complete synthetic tree and current symbol anchors; discovery of those anchors is not measured.',
                'Only three declared source targets are measured. Reading targets does not review all 1100 files.',
                'Prefix round-robin is a declared control policy, not the unavailable original 64-call transcript.',
                'Local preparation latency and estimated context tokens do not measure model quality, production latency or test health.']}


if __name__ == '__main__':
    print(json.dumps(run(), indent=2))
