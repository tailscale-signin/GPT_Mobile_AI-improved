"""Offline fixed-workload performance and correctness trials of Gateway production paths.

Run from gateway with python -m benchmarks.engineering_regression. No repository
credentials, arbitrary executable submissions, remote writes or live models.
"""
import hashlib
import json
from pathlib import Path
import platform
import sqlite3
from statistics import median
import tempfile
import threading
import time
from types import SimpleNamespace

from v14.code_graph.engine import Graph
from v14.code_graph.extract import extract
from v14.engineering import EngineeringStore
from v14.engineering_artifacts import EngineeringArtifacts
from v14.engineering_backend import blob_sha, prepare_changes
from v14.workspace_workers import wave


def require(result, message):
    if not result:
        raise ValueError(message)


def elapsed_us(started):
    return (time.perf_counter_ns() - started) // 1000


def investigation():
    """Verify every dependency in a 2,400-file workload, then compare matched lookups."""
    count = 1200
    files = {}
    for i in range(count):
        files[f'p{i}/worker.py'] = f'def send_{i}(): return {i}\n'
        files[f'p{i}/main.py'] = f'from .worker import send_{i}\ndef run_{i}(): return send_{i}()\n'
    manifest = {path: {'sha': blob_sha(text), 'size': len(text.encode())} for path, text in files.items()}
    identity = hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest()
    started = time.perf_counter_ns()
    fragments = {path: extract(path, text) for path, text in files.items()}
    extraction = elapsed_us(started)
    snapshot = dict(repository='fixture/graph', branch='fixture', sha=identity[:40], fragments=fragments, manifest=manifest)
    started = time.perf_counter_ns()
    graph = Graph(snapshot)
    build = elapsed_us(started)
    started = time.perf_counter_ns()
    for i in range(count):
        row = graph.neighbors(f'run_{i}', 'outgoing', 'calls')
        require(len(row['edges']) == 1, 'Missing or ambiguous dependency')
        edge = row['edges'][0]
        target = f'p{i}/worker.py'
        require(graph.nodes[edge['target']]['path'] == target
                and edge['provenance']['target_blob_sha'] == manifest[target]['sha']
                and edge['provenance']['source_blob_sha'] == manifest[f'p{i}/main.py']['sha'],
                'Cross-file relationship does not match the fixture')
    calls = elapsed_us(started)

    def scan(label):
        # Recompute the former exact lookup from the same observed nodes.
        return [n for n in graph.nodes.values() if label in (n['name'], n['qualified'], n['path'])
                and (label != n['path'] or n['kind'] == 'file')]

    labels = [f'run_{i}' for i in range(0, count, 10)] + ['absent', 'main.py', 'p5/main.py']
    timings = {'scan': [], 'index': []}
    for trial in range(3):
        results = {}
        for key in (('index', 'scan') if trial % 2 else ('scan', 'index')):
            resolve = graph.resolve if key == 'index' else scan
            started = time.perf_counter_ns()
            results[key] = [[node['id'] for node in resolve(label)] for label in labels]
            timings[key].append(elapsed_us(started))
        require(results['scan'] == results['index'], 'Index differs from exact lookup baseline')
    return dict(files=len(files), relationships_checked=count, fixture_sha256=identity, extraction_us=extraction,
                build_us=build, investigation_us=calls, paired_lookups=len(labels), trials_us=timings,
                speed_regression=median(timings['index']) >= median(timings['scan']))


def repairs():
    """Compare fixed candidate patches against an independent byte oracle, including rejected stale inputs."""
    correct = stale_rejected = 0
    started = time.perf_counter_ns()
    for case in range(64):
        newline = '\r\n' if case % 2 else '\n'
        original = f'# versão {case}{newline}def value():{newline}    return {case}{newline}'
        expected = f'# versão {case}{newline}def value():{newline}    return {case + 1}{newline}'
        path = f'p{case}/worker.py'
        blob = blob_sha(original)
        files = {path: {'content': original, 'sha': blob, 'visible_characters': len(original)}}
        tree = {path: {'sha': blob, 'mode': '100644'}}
        edit = {'path': path, 'expected_blob_sha': blob, 'edits': [{'old': f'return {case}', 'new': f'return {case + 1}'}]}
        result = prepare_changes({'changes': [edit]}, files, tree)
        correct += result == [dict(path=path, content=expected, expected_blob_sha=blob, mode='100644')]
        try:
            prepare_changes({'changes': [dict(edit, expected_blob_sha=blob_sha(expected))]}, files, tree)
        except ValueError as error:
            if 'exact existing blob' not in str(error):
                raise
            stale_rejected += 1
    require(correct == stale_rejected == 64, 'Generated patch or stale-source invariant failed')
    return dict(trials=64, exact_repairs=correct, stale_rejected=stale_rejected, duration_us=elapsed_us(started))


def recovery_and_workers():
    """Reopen a real claimed SQLite job and verify worker waves under its replacement lease."""
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / 'bench.db'
        clock = 1000.0
        runtime = SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                  durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(path))
        store = EngineeringStore(runtime, lambda: clock)
        request = dict(request_id='trial-01', chat_id=12, repository='fixture/benchmark', base='main',
                       branch='feature/recovery', objective='Review the two source files', model='fixture',
                       execution_binding_id='bind_' + 'a' * 32, profile_id='test-profile',
                       acceptance=[dict(id='review', paths=['one.py', 'two.py'], checks=['tests'])])
        binding = dict(requested_model_id='fixture', profile_uid='test-profile', binding_id=request['execution_binding_id'])
        store.bindings = SimpleNamespace(read=lambda principal, key: binding)
        original = store.create('fixture', request)
        interrupted, lease, _ = store.claim(original['id'])
        clock += 300
        started = time.perf_counter_ns()
        reopened = EngineeringStore(runtime, lambda: clock)
        reopened.recover()
        active, replacement, recovering = reopened.claim(original['id'])
        recovery = elapsed_us(started)
        require(recovering and active['id'] == original['id'] and replacement != lease
                and active['request'] == original['request'] and active['deadline'] == original['deadline'],
                'Original task or budget lost during recovery')
        require(not store.complete(interrupted, lease, 'READ', {}), 'Stale owner committed a result')
        active['data'].update(head_sha='b' * 40, plan={}, files={},
                              tree={p: {'sha': blob_sha(p), 'mode': '100644'} for p in ('one.py', 'two.py')})
        barrier = threading.Barrier(2, timeout=10)
        def answer(local, role, evidence):
            require(set(local['data']['tree']) == set(evidence['scope_paths']), 'Worker scope leaked')
            if evidence['worker_role'] != 'reviewer':
                barrier.wait()
            return {'findings': 'Observed scoped fixture input'}
        backend = SimpleNamespace(model=answer, private_artifacts=EngineeringArtifacts(reopened))
        workers = [dict(worker_id='plan', role='planner', paths=['one.py'], objective='Plan the review'),
                   dict(worker_id='read', role='retrieval', paths=['two.py'], objective='Inspect second source'),
                   dict(worker_id='review', role='reviewer', paths=['one.py', 'two.py'],
                        depends_on=['plan', 'read'], objective='Review scoped findings')]
        started = time.perf_counter_ns()
        first = wave(backend, active, {'workers': workers})
        second = wave(backend, active, {'workers': [{'worker_id': 'review'}]})
        duration = elapsed_us(started)
        require(first['parallel_read_workers'] == first['advanced_count'] == 2 and second['advanced_count'] == 1
                and not first['publication_authority'] and not second['publication_authority']
                and second['workers'][0]['state'] == 'COMPLETED', 'Concurrent dependency wave failed')
        saved = reopened.get(active['id'], 'fixture')['data']['workspace_workers']
        require(len(saved) == 3 and all(row['calls'] == 1 and row['state'] == 'COMPLETED'
                                      for row in saved.values()), 'Worker checkpoint mismatch')
        return dict(recovery_us=recovery, stale_commits=0, waves=2, concurrent_workers=2,
                    workers_completed=len(saved), coordination_us=duration)


def run():
    report = {'schema': 'gateway.engineering-regression.v1', 'host': platform.system(),
              'python': platform.python_version(), 'investigation': investigation(),
              'patches': repairs(), 'recovery_and_workers': recovery_and_workers(),
              'scope': 'Generated source, real local SQLite, controlled worker replies. No live model, provider or remote writes.',
              'release_authority': False}
    require(not report['investigation']['speed_regression'], 'Indexed lookup regressed against matched scan')
    return report


if __name__ == '__main__':
    print(json.dumps(run(), indent=2))
