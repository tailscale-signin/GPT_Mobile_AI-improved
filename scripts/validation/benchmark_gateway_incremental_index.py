"""Measure fragment reuse across two pinned Git trees using the production index and journal."""
import argparse
import hashlib
import json
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import threading
import time
from types import SimpleNamespace

from benchmark_gateway_repository_index import EngineeringStore, GraphService, LocalBlobReader, ROOT
from qualify_gateway_index_recovery import manifest, resolve


def index(store, process, sha, expected):
    reader = LocalBlobReader(ROOT, sha, process)
    options = dict(repository='local/benchmark', branch='benchmark', commit_sha=sha, action='index')
    start = time.monotonic()
    counts = []
    while True:
        result = GraphService(store, reader, public=True).execute('benchmark', options)
        graph = result['graph']
        processed = graph['processed_files']
        if (counts and processed <= counts[-1]) or graph['commit_sha'] != sha:
            raise ValueError('Index revision or progress diverged')
        counts.append(processed)
        if not result['has_more']:
            break
        options['index_cursor'] = result['index_cursor']
    if (processed != expected or not graph['tree_complete'] or not graph['processing_complete']
            or graph['retryable_files'] or graph['file_statuses'].get('failed', 0)):
        raise ValueError('Did not complete the exact selected tree')
    return {'files': processed, 'source_reads': reader.reads, 'metrics': graph['index_metrics'],
            'file_states': graph['file_statuses'], 'batches': counts, 'seconds': round(time.monotonic() - start, 3)}


def benchmark(first, second):
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway'], cwd=ROOT, check=True)
    first, second = resolve(first), resolve(second)
    before, after = manifest(first), manifest(second)
    shared = sum(before.get(path) == blob for path, blob in after.items())
    if min(len(before), len(after), shared) < 2000 or shared == len(after):
        raise ValueError('Choose revisions with thousands of shared files and changed source')
    with tempfile.TemporaryDirectory() as temp, subprocess.Popen(
            ['git', '-C', str(ROOT), 'cat-file', '--batch'], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        try:
            database = Path(temp) / 'index.db'
            store = EngineeringStore(SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                     durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(database)))
            cold = index(store, process, first, len(before))
            incremental = index(store, process, second, len(after))
        finally:
            process.stdin.close()
    changed = len(after) - shared
    if (incremental['metrics']['cache_hits'] != shared or incremental['metrics']['parsed_files'] != changed
            or incremental['source_reads'] > changed):
        raise ValueError('Fragment reuse differed from the independent path and blob inventory')
    return dict(scope='Host, local Git blob transport and production encrypted index. Each batch reopens the graph service.',
                source_revision=resolve('HEAD'), input_revisions=[first, second],
                qualifier_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                shared_path_and_blob_pairs=shared, changed_or_added=changed,
                deleted_paths=len(before.keys() - after.keys()), cold=cold, incremental=incremental)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--first', required=True)
    parser.add_argument('--second', required=True)
    args = parser.parse_args()
    print(json.dumps(benchmark(args.first, args.second), indent=2))
