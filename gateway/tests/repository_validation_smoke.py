"""Opt-in CI integration: real Docker and recommended source commands, not mocked tests."""
import argparse
import hashlib
import io
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile
from threading import Event
import xml.etree.ElementTree as ET
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from benchmarks.settings import load_settings, save_settings
from desktop import repository_validation as setup
from desktop.analysis_export import NS, export_result
from desktop.analysis_panel import analyze
from v14.operator_schedule import OperatorSchedule
from v14.scheduled_validation import KIND, run_tests
from desktop.configuration import environment, validate as validate_configuration
from desktop.validation_policy import SETTING
from v14.engineering_validation import validate


def verify_profile_checks(root, mirror, head):
    """Use the paired check dispatcher and real Docker with a local identity fixture."""
    from types import SimpleNamespace
    import sqlite3
    import threading
    import time
    from v14.profile_checks import ProfileChecks
    source_tree = subprocess.check_output(['git', '--git-dir=' + str(mirror), 'rev-parse', head + '^{tree}'], text=True).strip()
    def api(path, *, read_only, physical_observer=None):
        # The local identity fixture accepts the production observer contract but
        # must not fabricate physical GitHub request or timing receipts.
        assert read_only
        if '/git/ref/heads/' in path:
            return {'object': {'sha':head}}
        if '/git/commits/' in path:
            return {'tree':{'sha':source_tree}}
        if '/git/trees/' in path:
            return {'tree': [], 'truncated':False}  # the temporary fixture adds one new file
        raise AssertionError('Unexpected GitHub action')
    def tx(operation):
        db = sqlite3.connect(root/'profile-checks.sqlite', timeout=15, isolation_level=None)
        try:
            db.execute('BEGIN IMMEDIATE')
            result = operation(db)
            db.commit()
            return result
        finally:
            db.close()
    backend = SimpleNamespace(api=api, token=lambda **kwargs:'', stopping=threading.Event())
    store = SimpleNamespace(tx=tx, admission_settings=lambda db, owner:{'enabled':True})
    service = SimpleNamespace(store=store, bindings=SimpleNamespace(boot_id='host-smoke'), backend=backend)
    checks = ProfileChecks(service)
    args = dict(repository=setup.DEFAULT_REPOSITORY, branch='fixture', head_sha=head, profile_binding='f'*64)
    catalog = checks.execute('fixture-owner', dict(args, action='catalog'))
    def check(key, edits):
        run = dict(args, action='run', request_id=key, check_index=0, changes=edits)
        submitted = checks.execute('fixture-owner',run)
        assert submitted['request_id'] == checks.execute('fixture-owner',run)['request_id']
        deadline = time.monotonic()+120
        while time.monotonic() < deadline:
            result = ProfileChecks(service).execute('fixture-owner',dict(args,action='status',request_id=key))
            if result['state'] != 'RUNNING':
                return result
            time.sleep(.4)
        raise TimeoutError('Profile workspace check did not finish')
    def edit(content):
        return [dict(path='gateway/workspace_ci_probe.py', expected_blob_sha=None, content=content)]
    before = check('before',edit('def broken(:\n'))
    after = check('after',edit('def answer():\n    return 42\n'))
    assert before['state'] == 'FAILED' and before['exit_code'] != 0 and before['output_sha256']
    assert after['state'] == 'PASSED' and after['exit_code'] == 0 and after['output_sha256']
    assert before['patch_identity'] != after['patch_identity'] and before['head_sha'] == after['head_sha']
    assert before['physical_requests'] == after['physical_requests'] == []
    return dict(source_sha=head, check_index=0, before=before['output_sha256'], after=after['output_sha256'],
                image=catalog['image'], executor='real Docker', inference='not exercised')


def verify_terminal(mirror, head, policy):
    import hashlib
    import time
    from types import SimpleNamespace
    from v14.workspace_terminal import act
    checkout_tree = subprocess.check_output(['git', '--git-dir=' + str(mirror), 'rev-parse', head + '^{tree}'], text=True).strip()
    backend = SimpleNamespace(cancellation=lambda job: Event(), token=lambda: '', root=lambda job: '',
                              api=lambda *args, **kwargs: {'tree': {'sha': checkout_tree}})
    policy_sha = hashlib.sha256(json.dumps(policy, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    job = {'id': 'managed-smoke', 'principal': 'fixture', 'deadline': time.time() + 120,
           'request': {'repository': setup.DEFAULT_REPOSITORY}, 'data': {'head_sha': head, 'admission': {'policy_sha256': policy_sha}}}
    def call(kind, **args):
        return act(backend, job, dict(action=kind, session_id='smoke', **args))
    opened = call('terminal_open')
    try:
        program = """import os, shutil, subprocess
from pathlib import Path
assert os.geteuid() == 65534 and Path('AGENTS.md').is_file()
executable = Path('workspace-executable-test')
shutil.copy2('/bin/echo', executable)
subprocess.run([str(executable.resolve()), 'pinned workspace'], check=True)
"""
        cmd = ['python3', '-c', program]
        started = call('terminal_start', process_id='inspect', argv=cmd)
        replay = call('terminal_start', process_id='inspect', argv=cmd)
        assert replay['pid'] == started['pid']
        until = time.monotonic() + 15
        while time.monotonic() < until:
            result = call('terminal_poll', process_id='inspect')
            if result['exit_code'] is not None:
                if result['exit_code'] != 0 or 'pinned workspace' not in result['output']:
                    raise ValueError('Offline terminal failed its pinned source / unprivileged process check')
                return {'head_sha': head, 'image': opened['image'], 'exit_code': 0, 'same_pid_after_retry': True}
            time.sleep(.15)
        raise TimeoutError('Offline workspace smoke did not finish')
    finally:
        call('terminal_close')


def verify_operator_work(root, pinned_image, head):
    initial = load_settings(root)
    save_settings(root, dict(initial, sandbox_image=pinned_image), expected=initial)
    first = analyze(root, 'def handle(data):\n    return [[name, value * 2] for name, value in data]', '[["Review",3]]', Event())
    revised = analyze(root, 'def handle(data):\n    return [[name, value + 1] for name, value in data]', first, Event())
    if json.loads(revised) != [['Review', 7]]:
        raise ValueError('Revising the container result changed the wrong value')
    sheet = export_result(revised, '.ods')
    with zipfile.ZipFile(io.BytesIO(sheet)) as archive:
        rows = ET.fromstring(archive.read('content.xml')).findall('.//table:table-cell', NS)
        if len(rows) != 2 or rows[1].get('{%s}value' % NS['office']) != '7':
            raise ValueError('Spreadsheet export did not preserve the calculated number')
    clock = [100]
    store = OperatorSchedule(root / 'data', lambda: clock[0])
    key = store.add('Managed repository qualification', KIND, 1, 0, setup.DEFAULT_REPOSITORY)
    clock[0] = 160
    run_tests(store, Event())
    # Reopen the actual schedule store and exercise a second service tick.
    reopened = OperatorSchedule(root / 'data', lambda: clock[0])
    run_tests(reopened, Event())
    history = reopened.test_history(key)
    if len(history) != 1 or history[0][1]['status'] != 'PASSED' or history[0][1]['source_sha'] != head:
        raise ValueError('Scheduled validation did not save one passing exact-revision receipt')
    return {'status': 'PASSED', 'image': pinned_image, 'scheduled_validation': history[0][1],
            'analysis_revisions': 2, 'spreadsheet_sha256': hashlib.sha256(sheet).hexdigest()}


def verify_independent_coding_grader(pinned_image):
    """Exercise actual container observations, including correct-output mutation."""
    from benchmarks import coding, fixtures
    from v14.engineering_backend import blob_sha
    task = fixtures.find_task('pagination-1')
    settings = dict(sandbox_image=pinned_image, sandbox_seconds=30, repair_attempts=0)
    def proposed(candidate):
        return json.dumps(dict(changes=[dict(path=path, expected_blob_sha=blob_sha(source), content=candidate[path])
                                       for path, source in task['sources'].items()],
                               diagnosis=dict(task['sources']),
                               tests=[dict(input=vector, expected=fixtures.expected(task, vector)) for vector in task['vectors'][:6]],
                               evidence=dict(tests_executed=False, changed_files=list(task['sources']))))
    correct = coding.grade(task, proposed(task['referenceSources']), settings, Event())
    if correct.get('resolved') is not True or correct.get('qualified') is not True or correct.get('inputMutationVerification') != 'PASSED':
        raise ValueError('The independent Docker grader did not verify the trusted correct artifact')
    mutation = dict(task['referenceSources'])
    mutation['service.py'] = """from core import solve
def handle(request):
    if not isinstance(request, dict) or not isinstance(request.get('items'), list):
        return {'error': 'invalid_request'}
    result = {'result': solve(request['items'], request.get('config', {}))}
    request['items'].clear()
    return result
"""
    rejected = coding.grade(task, proposed(mutation), settings, Event())
    if (rejected.get('outputCorrect') is not True or rejected.get('qualified') is not True
            or rejected.get('resolved') is not False or rejected.get('inputMutationVerification') != 'FAILED'):
        raise ValueError('Correct-output mutation bypassed independent container input verification')
    return dict(status='PASSED', executor='real Docker', taskDigest=task['taskDigest'], graderDigest=task['graderDigest'],
                image=pinned_image, positiveArtifactVerified=True, correctOutputMutationRejected=True,
                primaryOutcomePolicy=correct['primaryOutcomePolicy'],
                positiveOutputDigest=correct['outputDigest'], negativeOutputDigest=rejected['outputDigest'])


def validation_failure_summary(result):
    """Emit bounded typed command evidence, never raw output or command arguments."""
    status = result.get('status')
    summary = {'status': status if status in ('FAILED', 'BLOCKED', 'CANCELLED', 'PASSED') else 'UNKNOWN',
               'failed_commands': []}
    commands = result.get('commands')
    if not isinstance(commands, list):
        return summary
    for index, command in enumerate(commands):
        if not isinstance(command, dict):
            continue
        code = command.get('exit_code')
        if type(code) is not int or code == 0:
            continue
        item = {'command_index': index, 'exit_code': code}
        declared = command.get('command_index')
        if type(declared) is int and 0 <= declared < 1024:
            item['command_index'] = declared
        for field in ('elapsed_ms', 'output_bytes'):
            value = command.get(field)
            if type(value) is int and 0 <= value <= 2**53 - 1:
                item[field] = value
        digest = command.get('output_sha256')
        if isinstance(digest, str) and re.fullmatch(r'[a-f0-9]{64}', digest):
            item['output_sha256'] = digest
        # The checked-out AST preflight reports repository-relative Python
        # files. Preserve only the bounded location and exception class.
        # Source snippets, free-form errors, credentials and host paths stay
        # in the existing retained report, not in the workflow console.
        tail = command.get('output_tail')
        if isinstance(tail, str):
            lines = tail[-16000:].splitlines()
            last = next((line for line in reversed(lines) if line.strip()), '')
            if re.match(r'^(?:SyntaxError|IndentationError|TabError):', last):
                for line in reversed(lines):
                    match = re.fullmatch(r'\s*File "((?:gateway|authentication|scripts)/[A-Za-z0-9_./-]{1,240}\.py)", line ([1-9][0-9]{0,8})', line)
                    if not match or any(part in ('', '.', '..', '.git') for part in match.group(1).split('/')):
                        continue
                    item['source_diagnostic'] = {'path': match.group(1), 'line': int(match.group(2)),
                                                 'error_type': last.split(':', 1)[0]}
                    break
        summary['failed_commands'].append(item)
        if len(summary['failed_commands']) >= 12:
            summary['summary_limit_reached'] = True
            break
    return summary


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--report', type=Path, required=True)
    args = parser.parse_args()
    checkout = Path(__file__).resolve().parents[2]
    head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=checkout, text=True).strip()
    receipt = {'source_sha': head, 'status': 'BLOCKED', 'scope': 'recommended source checks, not feature acceptance'}
    try:
        with tempfile.TemporaryDirectory(prefix='gateway-managed-smoke-') as directory:
            root = Path(directory)
            mirror = root / 'source.git'
            # A local mirror preserves the exact synthetic PR merge commit, not a moving remote branch.
            subprocess.run(['git', 'clone', '--quiet', '--mirror', '--no-hardlinks', str(checkout), str(mirror)], check=True)
            subprocess.run(['git', '--git-dir=' + str(mirror), 'remote', 'set-url', 'origin',
                            'https://github.com/' + setup.DEFAULT_REPOSITORY + '.git'], check=True)
            options = setup.defaults(root)
            options['mirror'] = str(mirror)
            docker = setup.executable('docker')
            setup.check_docker(docker)
            options['image'] = setup.pin_image(docker, options['image_source'], prepare=True)
            revision = setup.read_settings(root)[1]
            # Check uses the real mirror, Docker daemon and exact locally installed digest.
            readiness = setup.setup(root, options, revision, prepare=False)
            setup.save_snapshot(root, setup.DEFAULT_REPOSITORY, {
                'mirror': str(mirror), 'image': options['image'], 'commands': options['commands'],
                'timeout_seconds': options['timeout_seconds'], 'allowed_checks': options['allowed_checks'],
                'workspace_terminal': True, 'remote_profile_checks': True, 'acceptance_map': []}, revision)
            first = environment(root, validate_configuration({}))
            previous = os.environ.get(SETTING)
            os.environ[SETTING] = first[SETTING]
            try:
                result = validate({'request': {'repository': setup.DEFAULT_REPOSITORY}, 'data': {'head_sha': head}}, [])
                receipt.update(readiness=readiness, validation=result)
                if result['status'] == 'PASSED':
                    receipt['paired_workspace_check'] = verify_profile_checks(root, mirror, head)
                    receipt['offline_terminal'] = verify_terminal(mirror, head, setup.read_settings(root)[0][setup.DEFAULT_REPOSITORY])
                    receipt['operator_work'] = verify_operator_work(root, options['image'], head)
                    receipt['independent_coding_grader'] = verify_independent_coding_grader(options['image'])
            finally:
                if previous is None:
                    os.environ.pop(SETTING, None)
                else:
                    os.environ[SETTING] = previous
            receipt.update(status=result['status'], readiness=readiness, validation=result)
            if result['status'] != 'PASSED':
                summary = validation_failure_summary(result)
                receipt['failure_summary'] = summary
                print('Managed validation failure summary: ' + json.dumps(summary, sort_keys=True), flush=True)
                raise SystemExit('Managed source validation failed; inspect the retained command receipts.')
    except Exception as error:
        # Never serialize exception messages from host/network tooling.
        receipt['error_type'] = type(error).__name__
        raise
    finally:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
    print('Managed source validation passed for ' + head)


if __name__ == '__main__':
    main()
