"""Exercise the production Gateway graph against a locally available, pinned Git tree.

Run from a checkout with the Gateway dependencies installed. Each batch opens a
new graph service against the same encrypted database. Git reads stand in for
GitHub's transport, so provider latency and permissions are outside this run.
"""
import argparse
import collections
import hashlib
import json
import platform
import re
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'gateway'))
from v14.code_graph.service import GraphService
from v14.engineering import EngineeringStore


class LocalBlobReader:
    def __init__(self, checkout, revision, process):
        self.revision = revision
        self.process = process
        self.lock = threading.Lock()
        self.reads = 0
        listing = subprocess.check_output(['git', '-C', str(checkout), 'ls-tree', '-rlz', revision])
        self.tree = []
        for entry in listing.split(b'\0'):
            if entry:
                metadata, path = entry.split(b'\t', 1)
                mode, kind, sha, size = metadata.decode('ascii').split()
                self.tree.append({'mode': mode, 'type': kind, 'sha': sha, 'path': path.decode('utf-8'),
                                  'size': 0 if size == '-' else int(size)})

    def authorize(self, root, repository, branch, revision):
        if revision != self.revision:
            raise ValueError('The local fixture has a different source revision')
        return revision

    def api(self, path):
        if not path.endswith('/git/trees/' + self.revision + '?recursive=1'):
            raise ValueError('Unexpected benchmark resource')
        return {'truncated': False, 'tree': self.tree}

    def prepare_sources(self, repository, revision):
        return self.revision == revision

    def source(self, repository, revision, path, expected):
        if revision != self.revision or not re.fullmatch('[0-9a-f]{40}', expected):
            raise ValueError('Invalid benchmark source identity')
        with self.lock:
            self.process.stdin.write((expected + '\n').encode('ascii'))
            self.process.stdin.flush()
            sha, kind, length = self.process.stdout.readline().split()
            if sha.decode() != expected or kind != b'blob':
                raise ValueError('Git returned an unexpected object')
            data = self.process.stdout.read(int(length))
            if self.process.stdout.read(1) != b'\n':
                raise EOFError('Incomplete Git blob')
            self.reads += 1
            return data


def benchmark(checkout, revision):
    if revision != 'HEAD' and not re.fullmatch('[0-9a-f]{40}', revision):
        raise ValueError('Use HEAD or a full Git commit SHA')
    revision = subprocess.check_output(['git', '-C', str(checkout), 'rev-parse', '--verify', revision + '^{commit}'], text=True).strip()
    runtime_sources = [ROOT / 'gateway/v14/code_graph' / name for name in ('extract.py', 'engine.py', 'fragments.py', 'service.py', 'index_priority.py')]
    runtime_sources += [ROOT / 'gateway/v14/engineering_crypto.py', ROOT / 'gateway/v14/inference_resources.py', Path(__file__).resolve()]
    receipt = {'scope': 'Host graph service with local Git blob transport and encrypted SQLite storage',
               'source_revision': revision, 'host': platform.system(), 'python': platform.python_version(),
               'runtime_sha256': {str(path.relative_to(ROOT)): hashlib.sha256(path.read_bytes()).hexdigest() for path in runtime_sources}}
    options = dict(repository='local/benchmark', branch='benchmark', commit_sha=revision, action='index')
    start = time.monotonic()
    batches = []
    with tempfile.TemporaryDirectory() as temporary, subprocess.Popen(
            ['git', '-C', str(checkout), 'cat-file', '--batch'], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as process:
        try:
            reader = LocalBlobReader(checkout, revision, process)
            database = Path(temporary) / 'graph.db'
            store = EngineeringStore(SimpleNamespace(GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True,
                                     durable_job_lock=threading.RLock(), _durable_connect=lambda: sqlite3.connect(database)))
            while True:
                service = GraphService(store, reader, public=True)
                result = service.execute('benchmark', options)
                processed = result['processed_files']
                if batches and processed <= batches[-1]:
                    raise RuntimeError('Index stalled on a pinned local source snapshot')
                batches.append(processed)
                if not result['has_more']:
                    break
                options['index_cursor'] = result['index_cursor']
            elapsed = time.monotonic() - start
            graph = result['graph']
            namespace = service.authorize('benchmark', options)[0]
            restored = service.store.load(namespace, revision)
            warnings = collections.Counter((fragment.get('parser', 'unknown'), warning) for fragment in restored['fragments'].values()
                    if fragment['status'] != 'indexed' for warning in fragment['warnings'])
            return dict(receipt, elapsed_seconds=round(elapsed, 3), expected=result['expected_files'], processed=processed,
                        indexed_states=graph['file_statuses'], cumulative_files_per_batch=batches,
                        source_reads=reader.reads, database_bytes=database.stat().st_size,
                        processing_complete=graph['processing_complete'], coverage_complete=graph['coverage_complete'],
                        parser_warnings=[dict(parser=k[0], warning=k[1], occurrences=n) for k, n in sorted(warnings.items())])
        finally:
            process.stdin.close()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--checkout', type=Path, default=ROOT)
    parser.add_argument('--revision', default='HEAD')
    args = parser.parse_args()
    print(json.dumps(benchmark(args.checkout, args.revision), indent=2))
