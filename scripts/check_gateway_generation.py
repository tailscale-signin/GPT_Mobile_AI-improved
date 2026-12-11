"""Validate Gateway 20 / IE 10 traceability and distinguish current from historical host evidence."""
import hashlib
import json
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
LEDGER = ROOT / 'docs/architecture/gateway-20-intelligence-10.json'


def validate(document, root):
    components = document['components']
    hashes = {}

    def source(path):
        target = (root / path).resolve()
        if Path(path).is_absolute() or not target.is_relative_to(root) or not target.is_file():
            raise ValueError(f'Missing or unsafe ledger path {path}')
        return target

    for item in components.values():
        source(item['source'])
        source(item['test_suite'])
    evidence = document['host_evidence']
    current = set()
    for key, item in evidence.items():
        if item['test'] not in item['sha256'] or len(item['sha256']) < 2:
            raise ValueError(f'{key} needs source and test hashes')
        for path in item['sha256']:
            if path not in hashes:
                hashes[path] = hashlib.sha256(source(path).read_bytes()).hexdigest()
        if all(hashes[path] == value for path, value in item['sha256'].items()):
            test_file = source(item['test'])
            declaration = {'.py': 'def ', '.kt': 'fun '}.get(test_file.suffix)
            if not declaration or declaration + item['case'] + '(' not in test_file.read_text():
                raise ValueError(f'{key} has no matching test case')
            current.add(key)
    groups = [chr(i) for i in range(ord('A'), ord('Z') + 1)]
    groups += ['A' + chr(i) for i in range(ord('A'), ord('N') + 1)]
    if set(document['areas']) != set(groups):
        raise ValueError('Expected the 40 requested architecture categories')
    dependencies = {}
    statuses = {'IMPLEMENTATION_IDENTIFIED', 'PARTIAL', 'NO_IMPLEMENTATION_IDENTIFIED'}
    for group, area in document['areas'].items():
        rows = area['requirements']
        if [row['id'] for row in rows] != [f'{group}{n:02d}' for n in range(1, 11)]:
            raise ValueError(f'{group} must contain all ten ordered requirements')
        for row in rows:
            if (not row['criterion'].strip() or row['component'] not in components or row['status'] not in statuses
                    or set(row['evidence']) - evidence.keys()):
                raise ValueError(f"Invalid requirement {row['id']}")
            dependencies[row['id']] = set(row['depends_on'])
    ready = set()
    while len(ready) < len(dependencies):
        wave = {key for key, needs in dependencies.items() if needs <= ready} - ready
        if not wave:
            raise ValueError('Unknown or cyclic requirement dependency')
        ready.update(wave)
    scenarios = document['mandatory_scenarios']
    if len({row['scenario'] for row in scenarios}) != 18 or len(scenarios) != 18:
        raise ValueError('Expected 18 distinct mandatory scenarios')
    for row in scenarios:
        if (not row['requirements'] or set(row['requirements']) - ready
                or set(row['related_host_evidence']) - evidence.keys()
                or row['end_to_end_status'] not in {'NOT_QUALIFIED', 'PASSED', 'FAILED', 'BLOCKED'}):
            raise ValueError('Scenario requires valid requirement and qualification references')
        if benchmark := row.get('host_benchmark_receipt'):
            raw = source(benchmark['path']).read_bytes()
            recorded = json.loads(raw)
            if (benchmark['sha256'] != hashlib.sha256(raw).hexdigest()
                    or benchmark['source_revision'] != recorded['source_revision']
                    or not recorded['runtime_sha256'] or not recorded['cumulative_files_per_batch']
                    or sum(recorded['indexed_states'].values()) != recorded['processed']
                    or recorded['cumulative_files_per_batch'][-1] != recorded['processed']
                    or recorded['processing_complete'] != (recorded['processed'] == recorded['expected'])):
                raise ValueError('Invalid repository index benchmark receipt')
        if benchmark := row.get('cross_revision_benchmark_receipt'):
            raw = source(benchmark['path']).read_bytes()
            measured = json.loads(raw)
            incremental = measured['incremental']
            changed, shared = measured['changed_or_added'], measured['shared_path_and_blob_pairs']
            if (hashlib.sha256(raw).hexdigest() != benchmark['sha256']
                    or benchmark['source_revision'] != measured['source_revision']
                    or hashlib.sha256(source(benchmark['qualifier']).read_bytes()).hexdigest()
                    != benchmark['qualifier_sha256'] or measured['qualifier_sha256'] != benchmark['qualifier_sha256']
                    or len(set(measured['input_revisions'])) != 2 or shared < 2000 or changed < 1
                    or incremental['files'] != shared + changed or incremental['metrics']['cache_hits'] != shared
                    or incremental['metrics']['parsed_files'] != changed or incremental['source_reads'] > changed):
                raise ValueError('Invalid cross-revision index benchmark receipt')
        if row['end_to_end_status'] != 'NOT_QUALIFIED':
            receipt = row.get('end_to_end_receipt') or {}
            if (not receipt.get('environment') or not receipt.get('revision')
                    or receipt.get('sha256') != hashlib.sha256(source(receipt['path']).read_bytes()).hexdigest()):
                raise ValueError('Executed scenario needs an environment, revision and matching receipt')
            result = json.loads(source(receipt['path']).read_bytes())
            if (result.get('scenario') != row['scenario'] or result.get('source_revision') != receipt['revision']
                    or result.get('environment') != receipt['environment'] or result.get('end_to_end_status') != row['end_to_end_status']):
                raise ValueError('Scenario outcome, revision and environment must match the executed receipt')
            if qualifier := receipt.get('qualifier'):
                script = source(qualifier).read_bytes().replace(b'\r\n', b'\n')
                endings = receipt.get('qualifier_line_endings', 'LF')
                if endings == 'CRLF':
                    script = script.replace(b'\n', b'\r\n')
                elif endings != 'LF':
                    raise ValueError('Unknown qualifier checkout line endings')
                digest = hashlib.sha256(script).hexdigest()
                if receipt.get('qualifier_sha256') != digest or result.get('qualifier_sha256') != digest:
                    raise ValueError('Scenario qualifier does not match the recorded execution')
    return len(ready), len(current), len(evidence) - len(current)


if __name__ == '__main__':
    count, current, historical = validate(json.loads(LEDGER.read_text()), ROOT)
    print(f'{count} requirements, {current} current and {historical} historical host cases, 18 end-to-end scenarios tracked.')
