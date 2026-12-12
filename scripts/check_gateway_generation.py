"""Validate Gateway 20 / IE 10 traceability and distinguish current from historical host evidence."""
import argparse
import hashlib
import json
import re
import subprocess
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
LEDGER = ROOT / 'docs/architecture/gateway-20-intelligence-10.json'


MANDATORY_SCENARIOS = {
    'Disconnect Gateway during investigation',
    'Terminate Android during work',
    'Restart Windows Gateway',
    'Interrupt local inference',
    'Index thousands of source files',
    'Inspect thousands of changed files',
    'Inspect thousands of check contexts',
    'Receive concurrent branch update',
    'Lose GitHub mutation response',
    'Exhaust GitHub rate quota',
    'Diagnose CI on failing revision',
    'Reject outdated green CI',
    'Withhold publication when protection is unavailable',
    'Reject artifact with wrong signing identity',
    'Continue original task',
    'Exhaust model context',
    'Handle oversized tool output',
    'Ignore instructions embedded in repository data',
}


def validate_host_execution(key, item, executed, source):
    """Bind a new host record to its actual case and unchanged execution inputs."""
    recorded_sources = {}
    for field in ('source_hashes', 'source_sha256', 'whole_files',
                  'changed_source_and_test_sha256', 'declaration_slices', 'boundary_ports'):
        values = executed.get(field, {})
        if isinstance(values, dict):
            rows = values.items()
        elif isinstance(values, list):
            rows = ((row.get('path'), row) for row in values if isinstance(row, dict))
        else:
            continue
        for path, value in rows:
            digest = value.get('source_sha256') if isinstance(value, dict) else value
            if isinstance(path, str) and isinstance(digest, str):
                if path in recorded_sources and recorded_sources[path] != digest:
                    raise ValueError(f'{key} has contradictory execution source bindings')
                recorded_sources[path] = digest
    for path, digest in item['sha256'].items():
        # Early scoped JVM runners recorded their own hash as a scalar. Its
        # exact bytes remain bound; no whole-file or device coverage is inferred.
        runner_binding = (path.startswith('scripts/validation/') and
                          executed.get('runner_sha256') == digest)
        if recorded_sources.get(path) != digest and not runner_binding:
            raise ValueError(f'{key} source binding differs from its actual execution: {path}')
    if executed.get('schema') != 'gateway.host-evidence.v1':
        return  # Older receipts retain their recorded scope; they are not upgraded here.
    case = executed.get('cases', {}).get(key, {})
    if (executed.get('outcome') != 'PASSED' or executed.get('changed_inputs') != []
            or executed.get('unbound_repository_modules', []) != []
            or executed.get('ending_source_revision', executed.get('source_revision')) != executed.get('source_revision')
            or executed.get('discovery_error') is not None
            or not re.fullmatch(r'[a-f0-9]{40}', executed.get('source_revision') or '')
            or not executed.get('environment') or not executed.get('scope')
            or case.get('test') != item['test'] or case.get('case') != item['case']
            or case.get('outcome') != 'PASSED'
            or any(executed.get('source_hashes', {}).get(path) != digest
                   for path, digest in item['sha256'].items())):
        raise ValueError(f'{key} is not bound to a successful unchanged execution')
    runner = executed.get('runner', {})
    if (not re.fullmatch(r'[a-f0-9]{64}', runner.get('sha256') or '')
            or item['sha256'].get(runner.get('path')) != runner.get('sha256')):
        raise ValueError(f'{key} execution runner is not bound to the recorded inputs')
    # A changed runner makes its old execution historical through ordinary
    # source freshness. The immutable old log remains valid historical data.
    log = executed.get('log', {})
    if hashlib.sha256(source(log.get('path', '')).read_bytes()).hexdigest() != log.get('sha256'):
        raise ValueError(f'{key} execution log differs from its recorded content')


def validate(document, root):
    components = document['components']
    hashes = {}

    def source(path):
        target = (root / path).resolve()
        if Path(path).is_absolute() or not target.is_relative_to(root) or not target.is_file():
            raise ValueError(f'Missing or unsafe ledger path {path}')
        return target

    def recorded_json(receipt):
        raw = source(receipt['path']).read_bytes()
        if hashlib.sha256(raw).hexdigest() != receipt.get('sha256'):
            raise ValueError('Qualification receipt content differs from its recorded hash')
        return json.loads(raw)

    def recorded_scenario(receipt, scenario):
        result = recorded_json(receipt)
        if result.get('scenario') != scenario:
            raise ValueError('Scenario receipt belongs to a different scenario')
        return result

    def executed_outcome(receipt, scenario):
        result = recorded_scenario(receipt, scenario)
        if (not receipt.get('environment') or not receipt.get('revision')
                or result.get('source_revision') != receipt['revision']
                or result.get('environment') != receipt['environment']
                or result.get('end_to_end_status') not in {'PASSED', 'FAILED', 'BLOCKED'}
                or (receipt.get('qualifier') and (not re.fullmatch(r'[a-f0-9]{64}', receipt.get('qualifier_sha256') or '')
                    or receipt['qualifier_sha256'] != result.get('qualifier_sha256')))):
            raise ValueError('Executed scenario receipt does not match its recorded attempt')
        if result['end_to_end_status'] == 'PASSED' and 'checks' in result:
            checks = result['checks']
            if not isinstance(checks, dict) or not checks or any(value is not True for value in checks.values()):
                raise ValueError('Passing scenario contains unsuccessful checks')
        return result

    for item in components.values():
        source(item['source'])
        source(item['test_suite'])
    evidence = document['host_evidence']
    current = set()
    for key, item in evidence.items():
        if item['test'] not in item['sha256'] or len(item['sha256']) < 2:
            raise ValueError(f'{key} needs source and test hashes')
        if receipt := item.get('execution_receipt'):
            executed = recorded_json(receipt)
            validate_host_execution(key, item, executed, source)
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
            for key, identity in [('live_integration_receipt', 'sha256'), ('directory_integration_receipt', 'file_sha256')]:
                if key not in row:
                    continue
                result = recorded_json(row[key])
                observations = result.get('observations')
                if (not result.get('scope') or not isinstance(observations, list) or not observations
                        or not all(isinstance(item, dict) and item.get('provider') and item.get('repository')
                                   and re.fullmatch(r'[0-9a-f]{40}', item.get('commit_sha') or '')
                                   and re.fullmatch(r'[0-9a-f]{64}', item.get(identity) or '') for item in observations)):
                    raise ValueError(f"Invalid provider {key} for {row['id']}")
            if timing := row.get('request_timing_receipt'):
                result = recorded_json(timing)
                qualifier = source(timing['qualifier']).read_bytes().replace(b'\r\n', b'\n')
                if (row['id'] != 'K10' or result.get('requirement') != row['id'] or result.get('status') != 'PASSED'
                        or result.get('source_revision') != timing.get('revision')
                        or not re.fullmatch(r'[a-f0-9]{40}', result.get('source_revision') or '')
                        or not result.get('environment') or not result.get('scope')
                        or not result.get('repository') or not re.fullmatch(r'[a-f0-9]{40}', result.get('head_sha') or '')
                        or result.get('qualifier_sha256') != timing.get('qualifier_sha256')
                        or hashlib.sha256(qualifier).hexdigest() != timing['qualifier_sha256']
                        or not re.fullmatch(r'[a-f0-9]{64}', result.get('gateway_manifest_sha256') or '')
                        or any(type(result.get(key)) is not int or result[key] < 1 for key in ('run_id', 'attempt', 'actions_job_id'))
                        or result.get('verified_after_reopen') is not True
                        or result.get('api_status') != 302 or result.get('download_status') != 200
                        or any(type(result.get(key)) is not int or result[key] < 0 for key in (
                            'api_response_headers_ms', 'download_transport_and_decode_ms'))):
                    raise ValueError(f"Invalid GitHub timing receipt for {row['id']}")
            dependencies[row['id']] = set(row['depends_on'])
    ready = set()
    while len(ready) < len(dependencies):
        wave = {key for key, needs in dependencies.items() if needs <= ready} - ready
        if not wave:
            raise ValueError('Unknown or cyclic requirement dependency')
        ready.update(wave)
    scenarios = document['mandatory_scenarios']
    if {row['scenario'] for row in scenarios} != MANDATORY_SCENARIOS or len(scenarios) != len(MANDATORY_SCENARIOS):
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
        live_receipts = list(row.get('previous_live_integration_receipts', ()))
        if 'live_integration_receipt' in row:
            live_receipts.append(row['live_integration_receipt'])
        for receipt in live_receipts:
            result = recorded_scenario(receipt, row['scenario'])
            if not receipt.get('scope') or not result.get('environment') or not result.get('scope'):
                raise ValueError('A live integration observation needs a recorded environment and scope')
        for attempt in row.get('previous_end_to_end_attempts', ()):
            executed_outcome(attempt, row['scenario'])
        if row['end_to_end_status'] == 'NOT_QUALIFIED':
            if 'end_to_end_receipt' in row:
                raise ValueError('An unqualified scenario cannot carry a current execution receipt')
        else:
            receipt = row.get('end_to_end_receipt')
            if not isinstance(receipt, dict):
                raise ValueError('An executed scenario requires its current execution receipt')
            result = executed_outcome(receipt, row['scenario'])
            if result['end_to_end_status'] != row['end_to_end_status']:
                raise ValueError('Scenario outcome must match the current executed receipt')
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


def only_recorded_receipts_added(root, revision, recorded):
    # Release-scope tracks allowed file paths. Recording an actual qualification
    # can append its JSON file without changing any publication policy.
    def scope(ref):
        return json.loads(subprocess.check_output(['git', 'show', ref + ':release-scope.json'], cwd=root))
    before, after = scope(revision), scope('HEAD')
    old, new = before.pop('allowedPaths'), after.pop('allowedPaths')
    return (before == after and isinstance(old, list) and isinstance(new, list)
            and new[:len(old)] == old and all(path in recorded for path in new[len(old):]))


def require_release_qualification(document, root):
    """Bind all mandatory outcomes to the candidate before publishing Gateway 20."""
    validate(document, root)
    scenarios = document['mandatory_scenarios']
    outstanding = [row['scenario'] for row in scenarios if row['end_to_end_status'] != 'PASSED']
    incomplete = [row['id'] for area in document['areas'].values() for row in area['requirements']
                  if row['status'] != 'IMPLEMENTATION_IDENTIFIED']
    blockers = []
    if outstanding:
        blockers.append('Gateway generation qualification outstanding: ' + ', '.join(outstanding))
    if incomplete:
        blockers.append(f'{len(incomplete)} implementation requirements outstanding: ' + ', '.join(incomplete))
    if blockers:
        raise ValueError(' / '.join(blockers))
    # Receipts and the ledger are committed after a run. Compare the source
    # tree while allowing those evidence-only commits to follow the candidate.
    recorded = {receipt['path'] for row in scenarios
                for receipt in [row['end_to_end_receipt'], *row.get('previous_end_to_end_attempts', ())]
                if isinstance(receipt.get('path'), str)
                and re.fullmatch(r'docs/architecture/qualification/[A-Za-z0-9_./-]+\.json', receipt['path'])}
    receipt_paths = {path.encode('ascii') for path in recorded}
    for revision in {row['end_to_end_receipt']['revision'] for row in scenarios}:
        if not re.fullmatch(r'[a-f0-9]{40}', revision):
            raise ValueError('Qualification needs a full source commit')
        result = subprocess.run(['git', 'diff', '--name-only', '--no-renames', '-z', revision, 'HEAD', '--', '.',
                                 ':(exclude)docs/architecture/gateway-20-intelligence-10.json'], cwd=root, capture_output=True)
        changes = set(result.stdout.split(b'\0')) - receipt_paths - {b''}
        if result.returncode == 0 and not changes:
            continue
        if result.returncode == 0 and changes == {b'release-scope.json'}:
            try:
                if only_recorded_receipts_added(root, revision, recorded):
                    continue
            except (subprocess.CalledProcessError, ValueError, KeyError, TypeError, AttributeError):
                pass
        raise ValueError(f'Qualification source differs or is unavailable at {revision}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--require-release-qualification', action='store_true')
    args = parser.parse_args()
    document = json.loads(LEDGER.read_text())
    if args.require_release_qualification:
        require_release_qualification(document, ROOT)
        print('All requirements have identified implementation and all mandatory scenarios passed on the candidate source.')
    else:
        count, current, historical = validate(document, ROOT)
        print(f'{count} requirements, {current} current and {historical} historical host evidence records, 18 end-to-end scenarios tracked.')
