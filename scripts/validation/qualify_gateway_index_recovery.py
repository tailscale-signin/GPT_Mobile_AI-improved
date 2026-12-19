"""Exercise a public pinned repository index through the Gateway HTTP service and its durable store."""
import argparse
from contextlib import nullcontext
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import uuid

from qualify_gateway_output_paging import gateway, ROOT, REPO

sys.path.insert(0, str(ROOT / 'gateway'))
from v14.code_graph.extract import permitted


def resolve(ref):
    return subprocess.check_output(['git', 'rev-parse', '--verify', '--end-of-options', ref + '^{commit}'],
                                   cwd=ROOT, text=True).strip()


def manifest(revision):
    rows = subprocess.check_output(['git', 'ls-tree', '-rz', revision], cwd=ROOT)
    result = {}
    for row in rows.split(b'\0'):
        if row:
            metadata, path = row.split(b'\t', 1)
            mode, kind, blob = metadata.split()
            path = path.decode()
            if mode in {b'100644', b'100755'} and kind == b'blob' and permitted(path):
                result[path] = blob.decode()
    return result


def post(client, url, options):
    response = client.post(url, json=options, timeout=(5, 180), stream=True)
    if response.status_code != 200:
        with response:
            raise RuntimeError(f'Gateway returned {response.status_code}: {response.text[:500]}')
    return response


def read(client, url, options):
    with post(client, url, options) as response:
        return response.json()


def finish(client, url, options, state, expected, prior_counts=()):
    counts = list(prior_counts)
    while True:
        graph = state['graph']
        done = graph['processed_files']
        if (graph['commit_sha'] != options['commit_sha'] or graph['repository'] != options['repository']
                or graph['branch'] != options['branch'] or graph['expected_files'] > expected
                or counts and done <= counts[-1]):
            raise ValueError('Revision, file inventory or cursor progress diverged')
        counts.append(done)
        print(f"{options['commit_sha'][:12]} processed {done}/{expected}", file=sys.stderr, flush=True)
        if not state['has_more']:
            break
        cursor = state['index_cursor']
        if not cursor:
            raise ValueError('Incomplete batch omitted its continuation')
        state = read(client, url, dict(options, action='index', index_cursor=cursor))
    if (not graph['tree_complete'] or not graph['processing_complete'] or done != expected
            or sum(graph['file_statuses'].values()) != expected or graph['retryable_files']
            or graph['file_statuses'].get('failed', 0)):
        raise ValueError('Pinned inventory did not finish successfully')
    return {'batches': counts, 'files': done, 'states': graph['file_statuses'],
            'coverage_complete': graph['coverage_complete'], 'metrics': graph['index_metrics']}


def record(directory, name, observation):
    with (directory / name).open('x', encoding='utf-8') as output:
        output.write(json.dumps(observation, indent=2) + '\n')


def qualify(first, second, branch, output, work=None):
    subprocess.run(['git', 'diff', '--quiet', 'HEAD', '--', 'gateway'], cwd=ROOT, check=True)
    original, updated = resolve(first), resolve(second)
    before, after = manifest(original), manifest(updated)
    shared = sum(before.get(path) == blob for path, blob in after.items())
    if min(len(before), len(after), shared) < 2000 or shared == len(after):
        raise ValueError('Select successive inventories with thousands of shared files and changed source')
    base = dict(repository=REPO, branch=branch, commit_sha=original, auto_refresh=False)
    identity = str(uuid.uuid4())
    evidence = {'source_revision': resolve('HEAD'), 'repository': REPO, 'branch': branch,
                'environment': 'Linux, real Gateway HTTP client, persistent SQLite, live anonymous GitHub',
                'qualifier_sha256': hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                'harness_sha256': hashlib.sha256((Path(__file__).parent / 'qualify_gateway_output_paging.py').read_bytes()).hexdigest(),
                'input_revisions': [original, updated]}
    output.mkdir(exist_ok=True, parents=True)
    if work is not None:
        # A reused store could turn the deliberate first dispatch into a cache hit.
        work.mkdir(mode=0o700, parents=True, exist_ok=False)
    with (nullcontext(work) if work is not None else tempfile.TemporaryDirectory()) as directory:
        workspace = Path(directory)
        with gateway(workspace) as (client, url):
            # Receipt headers confirm the server answered. The observer then disconnects
            # without reading the completed batch size, cursor or acknowledgment body.
            with post(client, url, dict(base, action='index', sync_index_request_id=identity)):
                pass
        with gateway(workspace) as (client, url):
            saved = read(client, url, dict(base, action='status', confirm_sync_index_request_id=identity))
            checkpoint = saved['graph']['processed_files']
            if (saved.get('confirmed_sync_request_id') != identity or not saved.get('index_cursor')
                    or not saved['has_more'] or not 0 < checkpoint < len(before)):
                raise ValueError('The original accepted batch could not be recovered')
            resumed = read(client, url, dict(base, action='index', index_cursor=saved['index_cursor']))
            advanced = resumed['graph']['processed_files']
            if resumed['graph']['commit_sha'] != original or not checkpoint < advanced <= len(before):
                raise ValueError('Recovered cursor did not advance the same revision')
            record(output, 'gateway-20-disconnect.json', dict(evidence, scenario='Disconnect Gateway during investigation',
                   end_to_end_status='PASSED', unread_batch_request_id=identity, original_batch_submissions=1,
                   confirmed_request_after_restart=saved['confirmed_sync_request_id'], recovered_files=checkpoint,
                   resumed_files=advanced, scope='The HTTP client discarded the accepted batch response. A second Gateway process confirmed the original request and advanced its saved cursor.'))
            cold = finish(client, url, base, resumed, len(before), [checkpoint])
            print('Cold index complete. Verifying cross-revision reuse.', file=sys.stderr, flush=True)
            updated_request = dict(base, commit_sha=updated)
            indexed = read(client, url, dict(updated_request, action='index'))
            incremental = finish(client, url, updated_request, indexed, len(after))
            if incremental['metrics']['cache_hits'] != shared or incremental['metrics']['parsed_files'] != len(after) - shared:
                raise ValueError('Reused fragments do not match the independent Git path/blob inventory')
    record(output, 'gateway-20-live-index.json', dict(evidence, scenario='Index thousands of source files',
           end_to_end_status='PASSED', git_manifest_files=[len(before), len(after)],
           cold_index=cold, incremental_index=incremental, shared_path_and_blob_pairs=shared))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--first', required=True)
    parser.add_argument('--second', required=True)
    parser.add_argument('--branch', required=True)
    parser.add_argument('--output', type=Path, required=True, help='Write each completed observation in this directory')
    parser.add_argument('--work', type=Path, help='Create a fresh work directory and retain the service log and index for diagnosis')
    args = parser.parse_args()
    qualify(args.first, args.second, args.branch, args.output, args.work)
