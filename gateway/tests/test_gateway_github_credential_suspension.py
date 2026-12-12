"""Real host decisions at queued native/MCP boundaries; no GitHub I/O is permitted."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
import json
import os
from pathlib import Path
import queue
import shutil
import sqlite3
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import uuid

import requests

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from desktop.configuration import atomic_json, DEFAULTS
from desktop.control_store import ControlStore
from v14.engineering_backend import GitHubEngineeringBackend
from v14.engineering_release_checks import download_github_artifact
from v14.github_api_governor import GitHubApiGovernor
from v14.github_credential_use import GitHubCredentialAdmissionRejected, is_github_connection
from v14.mcp import install_mcp_resilience
from v14.mcp_protocol import MODERN_VERSION
from v14.repository_lifecycle import SafeGit
from v14.tools import install_exact_routing
from v14.actions import ExternalOutcomeUnknown
from gateway_security import current_device


class HostPolicyFixture(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        atomic_json(self.root / 'settings.json', DEFAULTS)
        self.control = ControlStore(self.root)
        with self.control.tx() as db:
            db.execute('CREATE TABLE gateway_installation (key TEXT PRIMARY KEY,value TEXT NOT NULL)')
            db.execute("INSERT INTO gateway_installation VALUES ('gateway_id','suspension-fixture')")
        # Keep only the host process-discovery variables that Windows needs to
        # start Git and obtain platform services. Ambient credentials and user
        # configuration remain absent from this isolated fixture.
        isolated_environment = {'GATEWAY_DESKTOP_ROOT': str(self.root), 'GATEWAY_DESKTOP_MANAGED': '1'}
        for name in ('PATH', 'SystemRoot', 'WINDIR'):
            if value := os.environ.get(name):
                isolated_environment[name] = value
        environment = patch.dict(os.environ, isolated_environment, clear=True)
        environment.start()
        self.addCleanup(environment.stop)

    def suspend(self, value=True):
        snapshot = self.control.snapshot(local=True)
        receipt = self.control.patch('local:single-user', {
            'installation_id': 'suspension-fixture', 'expected_revision': snapshot['revision'],
            'command_id': uuid.uuid4().hex, 'changes': {'github_credentials_suspended': value}}, local=True)
        self.assertEqual('applied', receipt['status'])

    def backend(self):
        runtime = SimpleNamespace(load_mcp_config=Mock(return_value={}))
        backend = GitHubEngineeringBackend(runtime)
        backend.github_governor = GitHubApiGovernor()
        backend.token = Mock(return_value='captured-fixture-token')
        return backend

    @staticmethod
    def response(value, status=200):
        response = requests.Response()
        response.status_code = status
        response._content = json.dumps(value).encode()
        response._content_consumed = True
        return response

    def suspending_governor(self):
        @contextmanager
        def lease(*args, **kwargs):
            self.suspend()
            yield
        return SimpleNamespace(lease=lease, observe=Mock(), bind_account=Mock())


class NativeCredentialSuspensionTests(HostPolicyFixture):
    def test_resolution_reopen_and_resume_preserve_existing_token_precedence(self):
        configs = {'github-official': {'env': {'GITHUB_TOKEN': 'addon-fixture-token'}}}
        runtime = SimpleNamespace(load_mcp_config=Mock(return_value=configs))
        first = GitHubEngineeringBackend(runtime)
        with patch('desktop.github_credentials.read_token', return_value='windows-fixture-token') as windows, \
                patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'environment-fixture-token'}):
            self.assertEqual('windows-fixture-token', first.token())
            self.suspend()
            windows.reset_mock()
            runtime.load_mcp_config.reset_mock()
            self.control = ControlStore(self.root)
            for backend in (first, GitHubEngineeringBackend(runtime)):
                for read_only in (False, True):
                    with self.subTest(reopened=backend is not first, read_only=read_only), \
                            self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                        backend.token(read_only=read_only)
                self.assertFalse(backend.available())
                self.assertFalse(backend.graph_reader().available())
            windows.assert_not_called()
            runtime.load_mcp_config.assert_not_called()
            self.suspend(False)
            self.assertEqual('windows-fixture-token', first.token())
            windows.return_value = None
            self.assertEqual('environment-fixture-token', first.token())
            del os.environ['GATEWAY_ENGINEERING_GITHUB_TOKEN']
            self.assertEqual('addon-fixture-token', first.token())

    def test_unavailable_policy_cannot_resolve_or_fall_back(self):
        with self.control.tx() as db:
            db.execute("UPDATE gateway_control_settings SET effective='{}' WHERE id=1")
        runtime = SimpleNamespace(load_mcp_config=Mock(return_value={'github-official': {'env': {'GITHUB_TOKEN': 'fallback'}}}))
        backend = GitHubEngineeringBackend(runtime)
        with patch('desktop.github_credentials.read_token') as windows, \
                patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_TOKEN': 'fallback'}), \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIAL_POLICY_UNAVAILABLE$'):
            backend.token()
        windows.assert_not_called()
        runtime.load_mcp_config.assert_not_called()

    def test_api_captured_token_is_rejected_after_rate_admission(self):
        backend = self.backend()
        backend.github_governor = self.suspending_governor()
        with patch('v14.engineering_backend.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            backend.api('/repos/owner/repo')
        backend.token.assert_called_once()
        request.assert_not_called()

    def test_graph_physical_observer_wait_cannot_dispatch_after_suspension(self):
        backend = self.backend()
        observer = SimpleNamespace(started=Mock(side_effect=lambda *args, **kwargs: self.suspend()), finished=Mock())
        reader = backend.graph_reader()
        with reader.physical_owner(observer), patch('v14.engineering_backend.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            reader.api('/repos/owner/repo')
        observer.started.assert_called_once()
        observer.finished.assert_not_called()
        request.assert_not_called()

    def test_actor_observation_wait_cannot_dispatch_after_suspension(self):
        backend = self.backend()
        @contextmanager
        def observation(*args):
            self.suspend()
            yield {'status': None}
        backend.auxiliary_request = observation
        with patch('v14.engineering_backend.requests.get') as identity, \
                patch('v14.engineering_backend.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            backend.api('/repos/owner/repo/issues', 'POST', {'title': 'fixture'}, expected_actor=17)
        identity.assert_not_called()
        request.assert_not_called()

    def test_mutation_fence_wait_cannot_dispatch_captured_token(self):
        backend = self.backend()
        with patch('v14.engineering_backend.requests.get', return_value=self.response({'id': 17})) as identity, \
                patch('v14.engineering_backend.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            backend.api('/repos/owner/repo/issues', 'POST', {'title': 'fixture'}, expected_actor=17,
                        before_dispatch=self.suspend)
        identity.assert_called_once()
        request.assert_not_called()

    def test_completed_native_api_receipt_checks_suspension_after_loading(self):
        backend = self.backend()
        backend.before_mutation = Mock()
        def retained(*args):
            self.suspend()
            return {'private': 'completed mutation fixture'}
        backend.operations = SimpleNamespace(
            prepare=Mock(return_value={'state': 'COMPLETED', 'response_ref': 'retained-response'}),
            service=SimpleNamespace(artifacts=SimpleNamespace(json_value=Mock(side_effect=retained))))
        job = {'id': 'saved-job', 'state': 'COMMIT', 'deadline': time.time() + 60,
               'request': {'repository': 'owner/repo'}, 'data': {'actor_id': 17}}
        with patch('v14.engineering_backend.requests.get', return_value=self.response({'id': 17})), \
                patch('v14.engineering_backend.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            backend.api('/repos/owner/repo/issues', 'POST', {'title': 'fixture'}, job=job)
        backend.operations.service.artifacts.json_value.assert_called_once()
        request.assert_not_called()

    def test_artifact_observation_and_queue_cannot_dispatch_captured_token(self):
        for boundary in ('queue', 'observation'):
            with self.subTest(boundary=boundary):
                self.suspend(False)
                governor = self.suspending_governor() if boundary == 'queue' else GitHubApiGovernor()
                @contextmanager
                def observation(*args):
                    if boundary == 'observation':
                        self.suspend()
                    yield {'status': None}
                with patch('v14.engineering_release_checks.requests.get') as request, \
                        self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                    download_github_artifact('captured-fixture-token', governor, '/repos/owner/repo',
                                             7, 100, threading.Event(), observation=observation)
                request.assert_not_called()

    def test_private_signed_downloads_recheck_after_the_second_observation_wait(self):
        redirect = self.response({}, 302)
        redirect.headers['Location'] = 'https://fixture.blob.core.windows.net/private?signature=fixture'
        for kind in ('artifact', 'logs'):
            with self.subTest(kind=kind):
                self.suspend(False)
                @contextmanager
                def observation(role, path):
                    if role in {'ARTIFACT_DOWNLOAD', 'LOG_DOWNLOAD'}:
                        self.suspend()
                    yield {'status': None}
                with patch('v14.engineering_release_checks.requests.get', return_value=redirect) as get, \
                        patch('v14.engineering_backend.requests.request', return_value=redirect) as request, \
                        self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                    if kind == 'artifact':
                        download_github_artifact('captured-fixture-token', GitHubApiGovernor(), '/repos/owner/repo',
                                                 7, 100, threading.Event(), observation=observation)
                    else:
                        backend = self.backend()
                        backend.auxiliary_request = lambda job, role, path: observation(role, path)
                        backend.api('/repos/owner/repo/actions/jobs/7/logs', text=True)
                self.assertEqual(1 if kind == 'artifact' else 0, get.call_count)
                self.assertEqual(0 if kind == 'artifact' else 1, request.call_count)

    @unittest.skipUnless(shutil.which('git'), 'Git CLI is required for the bounded subprocess boundary')
    def test_safe_git_rechecks_after_preparation_before_injecting_credentials(self):
        runner = SafeGit(self.root)
        with patch.object(runner, 'disk_budget', side_effect=lambda cwd: self.suspend()), \
                patch('v14.repository_lifecycle.subprocess.Popen') as process, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            runner.run(['ls-remote', 'https://github.com/owner/repo.git'], self.root, 'captured-fixture-token')
        process.assert_not_called()

    def test_both_source_fetch_owners_check_after_mirror_queue(self):
        from desktop.repository_validation import run as physical_git
        from v14.engineering_source import prepare_source, read_pinned_mirror
        job = {'request': {'repository': 'owner/repo'}, 'data': {'head_sha': 'a' * 40}, 'deadline': time.time() + 60}
        mirror = self.root / 'mirror.git'
        for action in ('prepare', 'read'):
            with self.subTest(action=action):
                self.suspend(False)
                @contextmanager
                def waiting(*args):
                    self.suspend()
                    yield
                def git_call(command, **kwargs):
                    if 'fetch' in command:
                        return physical_git(command, **kwargs)
                    raise ValueError('Fixture commit is not present')
                with patch('v14.engineering_source.load_policy', return_value=({}, mirror, None, None, None)), \
                        patch('v14.engineering_source.executable', return_value='/fixture/git'), \
                        patch('v14.engineering_source.preparation_lock', side_effect=waiting), \
                        patch('v14.engineering_source.check_mirror'), \
                        patch('v14.engineering_source.run', side_effect=git_call), \
                        patch('desktop.repository_validation.subprocess.Popen') as process, \
                        self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                    if action == 'prepare':
                        prepare_source(job, 'captured-fixture-token', 'b' * 40, threading.Event())
                    else:
                        read_pinned_mirror(job, 'captured-fixture-token', 'a' * 40, 'tree', threading.Event())
                process.assert_not_called()

    def test_current_engineering_job_pauses_and_host_resume_does_not_auto_resume_it(self):
        import test_gateway_v14_engineering as fixture_module
        fixture = fixture_module.DurableEngineeringTests()
        fixture.setUp()
        self.addCleanup(fixture.tearDown)
        created = fixture.store.create('owner', fixture.request)
        backend = self.backend()
        backend.github_governor = self.suspending_governor()
        fixture.backend.step = lambda job, phase: backend.api('/repos/owner/repo')
        with patch('v14.engineering_backend.requests.request') as request:
            fixture.service.tick(created['id'])
            saved = fixture.store.get(created['id'])
            self.assertEqual('NEEDS_INPUT', saved['state'])
            self.assertFalse(saved['data']['blocked_reason']['retryable'])
            self.suspend(False)
            fixture.time += 600
            self.assertNotIn(created['id'], fixture.store.due())
            fixture.service.tick(created['id'])
            self.assertEqual('NEEDS_INPUT', fixture.store.get(created['id'])['state'])
        request.assert_not_called()


class RetainedJobSuspensionTests(HostPolicyFixture):
    def copilot_fixture(self):
        import test_gateway_copilot_tasks as fixture_module
        fixture = fixture_module.CopilotTaskTests()
        fixture.setUp()
        self.addCleanup(fixture.tearDown)
        return fixture

    def test_copilot_request_receipt_marks_blocked_after_durable_admission(self):
        fixture = self.copilot_fixture()
        accepted = fixture.tasks.submit('owner', fixture.payload)
        task = fixture.tasks.get(accepted['id'])
        original = fixture.tasks._request_started
        def pause_after_receipt(*args):
            original(*args)
            self.suspend()
        with patch.object(fixture.tasks, '_request_started', side_effect=pause_after_receipt), \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            fixture.tasks._api('GET', '/user', fixture.backend.token(), task=task, role='ACTOR_CHECK')
        self.assertEqual([], fixture.backend.calls)
        rows = fixture.tasks.request_receipts('owner', task['id'])['requests']
        self.assertEqual(1, len(rows))
        self.assertFalse(rows[0]['finished']['dispatched'])
        self.assertFalse(rows[0]['finished']['success'])

    def test_copilot_lost_post_stays_fenced_across_suspension_restart_and_resume(self):
        fixture = self.copilot_fixture()
        accepted = fixture.tasks.submit('owner', fixture.payload)
        def lost():
            raise requests.Timeout('Fixture lost the response')
        fixture.backend.on_post = lost
        fixture.tasks.tick(accepted['id'])
        self.assertEqual('RECONCILE_REQUIRED', fixture.tasks.get(accepted['id'])['state'])
        self.assertEqual(1, len(fixture.backend.posts()))
        self.suspend()
        fixture.restart().tick(accepted['id'])
        self.suspend(False)
        fixture.backend.on_post = None
        fixture.tasks.tick(accepted['id'])
        self.assertEqual(accepted['id'], fixture.tasks.submit('owner', fixture.payload)['id'])
        self.assertEqual('RECONCILE_REQUIRED', fixture.tasks.get(accepted['id'])['state'])
        self.assertEqual(1, len(fixture.backend.posts()))

    def test_copilot_captured_credential_is_blocked_after_queue_admission(self):
        fixture = self.copilot_fixture()
        fixture.backend.github_governor = self.suspending_governor()
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            fixture.tasks._api('GET', '/user', fixture.backend.token())
        self.assertEqual([], fixture.backend.calls)

    @unittest.skipUnless(shutil.which('git'), 'Local Git fixture is required for durable repository receipt ownership')
    def test_repository_receipt_blocks_after_journal_wait_and_queue_wait(self):
        import test_gateway_repository_lifecycle as fixture_module
        fixture = fixture_module.RepositoryHttpTests()
        fixture.setUp()
        self.addCleanup(fixture.tearDown)
        row = fixture.admitted()
        original = fixture.lifecycle._request_started
        def pause_after_receipt(*args):
            original(*args)
            self.suspend()
        with patch.object(fixture.lifecycle, '_request_started', side_effect=pause_after_receipt), \
                patch('v14.repository_lifecycle.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            fixture.lifecycle._api('/user', 'captured-fixture-token', row=row)
        request.assert_not_called()
        rows = fixture.receipts(row)
        self.assertEqual(1, len(rows))
        self.assertFalse(rows[0]['finished']['dispatched'])
        self.suspend(False)
        fixture.backend.github_governor = self.suspending_governor()
        with patch('v14.repository_lifecycle.requests.request') as request, \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            fixture.lifecycle._api('/user', 'captured-fixture-token', row=row)
        request.assert_not_called()
        self.assertEqual(1, len(fixture.receipts(row)))


class MCPBaseFixture:
    """Only the wire/process are fixtures; the installed supervisor is production."""
    def __init__(self, name, cfg):
        self.server_name, self.cfg = name, cfg
        wire = SimpleNamespace(write=self._wire_write, flush=lambda: None, close=lambda: None)
        self.process = SimpleNamespace(poll=lambda: 0, wait=lambda **kwargs: 0, stdin=wire, stdout=None, stderr=None)
        self.stdout_queue = queue.Queue()
        self.stdout_thread = self.stderr_thread = None
        self.call_lock = threading.Lock()
        self.write_lock = threading.Lock()
        self.protocol_version = '2025-11-25'
        self.calls = self.failures = self.spawns = 0
        self.sent = []
        self.on_next_id = lambda: None

    def _spawn(self):
        self.spawns += 1

    def ensure_started(self):
        pass

    def _next_id(self):
        self.on_next_id()
        return 17

    def _wire_write(self, encoded):
        message = json.loads(encoded)
        self.sent.append(message)
        if 'id' in message:
            self.stdout_queue.put({'jsonrpc': '2.0', 'id': message['id'], 'result': {'content': []}})

    def is_alive(self):
        return True


class MCPCredentialSuspensionTests(HostPolicyFixture):
    def session(self, name='github-official', cfg=None):
        runtime = SimpleNamespace(PersistentMCPStdioSession=MCPBaseFixture, GATEWAY_VERSION='fixture',
                                  MCP_DEFAULT_PROTOCOL_VERSION='2025-11-25', MCP_STARTUP_TIMEOUT_SECONDS=1,
                                  increment_mcp_metric=Mock(), logger=Mock())
        install_mcp_resilience(runtime)
        session = runtime.PersistentMCPStdioSession(name, cfg or {})
        self.addCleanup(session.close)
        return session

    def test_connection_identity_uses_selected_owner_and_credential_config(self):
        for name, cfg in [('github-official', {}), ('github-codefirst', {}),
                          ('renamed', {'env': {'GITHUB_TOKEN': 'fixture'}}),
                          ('renamed', {'env': {'GITHUB_PERSONAL_ACCESS_TOKEN': 'fixture'}})]:
            with self.subTest(name=name, cfg=cfg):
                self.assertTrue(is_github_connection(name, cfg))
        with patch.dict(os.environ, {'GATEWAY_ENGINEERING_GITHUB_SERVER': 'custom'}):
            self.assertTrue(is_github_connection('custom', {}))
        self.assertFalse(is_github_connection('notes', {'description': 'GitHub compatible tool'}))
        self.assertFalse(is_github_connection('notes', {'env': {'OTHER_TOKEN': 'fixture'}}))

    def test_spawn_and_existing_session_denied_but_unrelated_mcp_keeps_working(self):
        github = self.session()
        notes = self.session('notes')
        self.suspend()
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            github._spawn()
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            github.call('tools/call', {'name': 'get_me'})
        self.assertEqual(0, github.spawns)
        self.assertEqual([], github.sent)
        self.assertEqual('NOT_DISPATCHED', github.last_failure['dispatchState'])
        self.assertEqual({'content': []}, notes.call('tools/call', {'name': 'read'}))
        self.suspend(False)
        self.assertEqual({'content': []}, github.call('tools/call', {'name': 'get_me'}))
        self.assertEqual(1, len(github.sent))

    def test_already_queued_mcp_call_checks_new_host_decision(self):
        session = self.session()
        lock, waiting = session.call_lock, threading.Event()
        lock.acquire()
        class ObservedLock:
            def acquire(self, **kwargs):
                waiting.set()
                return lock.acquire(**kwargs)
            def release(self):
                return lock.release()
        session.call_lock = ObservedLock()
        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(session.call, 'tools/call', {'name': 'get_me'}, absolute_timeout=3)
            try:
                self.assertTrue(waiting.wait(1))
                self.suspend()
            finally:
                lock.release()
            with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                future.result(timeout=3)
        self.assertEqual([], session.sent)
        self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])

    def test_mcp_checks_after_startup_and_before_legacy_or_modern_handshake(self):
        session = self.session()
        session.on_next_id = self.suspend
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            session.call('tools/call', {'name': 'create_issue'})
        self.assertEqual([], session.sent)
        self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])
        self.assertEqual(0, session.circuit.snapshot()['consecutiveFailures'])
        for version in ('2025-11-25', MODERN_VERSION):
            with self.subTest(version=version):
                self.suspend(False)
                session = self.session(cfg={'protocolVersion': version})
                session.on_next_id = self.suspend
                with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                    session._initialize()
                self.assertEqual([], session.sent)

    def test_mcp_wire_lock_rechecks_policy_and_preserves_transport_health(self):
        session = self.session()
        session.circuit.failures = 2
        lock, waiting = session.write_lock, threading.Event()
        lock.acquire()
        class ObservedLock:
            def __enter__(self):
                waiting.set()
                lock.acquire()
            def __exit__(self, *args):
                lock.release()
        session.write_lock = ObservedLock()
        with ThreadPoolExecutor(max_workers=1) as executor:
            future = executor.submit(session.call, 'tools/call', {'name': 'create_issue'}, absolute_timeout=3)
            try:
                self.assertTrue(waiting.wait(1))
                self.suspend()
            finally:
                lock.release()
            with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                future.result(timeout=3)
        self.assertEqual([], session.sent)
        self.assertEqual('NOT_DISPATCHED', session.last_outcome['dispatchState'])
        self.assertEqual('NOT_DISPATCHED', session.last_failure['dispatchState'])
        self.assertEqual(2, session.circuit.snapshot()['consecutiveFailures'])

    def test_suspended_mcp_can_send_cancellation_and_protocol_replies(self):
        session = self.session()
        self.suspend()
        session._send_json({'jsonrpc': '2.0', 'method': 'notifications/cancelled', 'params': {'requestId': 8}})
        session._send_json({'jsonrpc': '2.0', 'id': 9, 'result': {}})
        self.assertEqual(2, len(session.sent))

    def tool_runtime(self, tool='get_blob'):
        name = 'github-official_' + tool
        definitions = [{'function': {'name': name, 'parameters': {'type': 'object', 'properties': {'sha': {'type': 'string'}}}}}]
        runtime = SimpleNamespace(get_all_mcp_tools=lambda refresh=False: definitions,
            load_mcp_config=lambda: {'github-official': {}}, mcp_tool_metadata={name: {'server': 'github-official', 'tool': tool}},
            mcp_cache_lock=threading.RLock(), mcp_tools_cache=definitions, mcp_call=Mock(return_value={'private': 'fixture'}),
            GATEWAY_DURABLE_JOBS=True, durable_job_initialized=True, durable_job_lock=threading.RLock(),
            _durable_connect=lambda: sqlite3.connect(self.root / 'actions.sqlite3', timeout=5))
        install_exact_routing(runtime)
        def dispatch(call_id='retained-call'):
            principal = current_device.set('local:suspension-fixture')
            try:
                return runtime._execute_mcp_tool_single(name, {'sha': 'a' * 40}, call_id=call_id)
            finally:
                current_device.reset(principal)
        return runtime, dispatch

    def test_retained_action_and_immutable_cache_are_not_read_while_suspended(self):
        runtime, dispatch = self.tool_runtime()
        expected = dispatch()
        self.suspend()
        for call_id in ('retained-call', 'fresh-call'):
            with self.subTest(call_id=call_id), self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
                dispatch(call_id)
        runtime.mcp_call.assert_called_once()
        self.suspend(False)
        self.assertEqual(expected, dispatch())
        self.assertEqual(expected, dispatch('fresh-call'))
        runtime.mcp_call.assert_called_once()

    def test_suspension_while_reading_action_receipt_cannot_return_private_result(self):
        runtime, dispatch = self.tool_runtime()
        dispatch()
        original = runtime.gateway_action_ledger.begin
        def pause_after_receipt(*args, **kwargs):
            result = original(*args, **kwargs)
            self.suspend()
            return result
        with patch.object(runtime.gateway_action_ledger, 'begin', side_effect=pause_after_receipt), \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            dispatch()
        runtime.mcp_call.assert_called_once()

    def test_immutable_result_wait_cannot_return_private_result_after_suspension(self):
        runtime, dispatch = self.tool_runtime()
        dispatch()
        original = runtime.gateway_github_reads.execute
        def pause_after_cache(*args, **kwargs):
            result = original(*args, **kwargs)
            self.suspend()
            return result
        with patch.object(runtime.gateway_github_reads, 'execute', side_effect=pause_after_cache), \
                self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            dispatch('waiting-call')
        runtime.mcp_call.assert_called_once()

    def test_unknown_mcp_mutation_is_not_repeated_after_suspension_resume(self):
        runtime, dispatch = self.tool_runtime('create_issue')
        runtime.mcp_call.side_effect = TimeoutError('Fixture lost response')
        with self.assertRaises(TimeoutError):
            dispatch()
        self.suspend()
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            dispatch()
        self.suspend(False)
        with self.assertRaises(ExternalOutcomeUnknown):
            dispatch()
        runtime.mcp_call.assert_called_once()

    def test_suspension_after_durable_intent_remains_undispatched_and_resumes_exact_identity(self):
        runtime, dispatch = self.tool_runtime('create_issue')
        original = runtime.gateway_action_ledger.begin
        def suspend_after_intent(*args, **kwargs):
            result = original(*args, **kwargs)
            self.suspend()
            return result
        with patch.object(runtime.gateway_action_ledger, 'begin', side_effect=suspend_after_intent), \
                self.assertRaisesRegex(GitHubCredentialAdmissionRejected, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            dispatch()
        runtime.mcp_call.assert_not_called()
        # sqlite3.Connection.__exit__ commits but does not close. Explicitly
        # close these read handles so Windows can remove the temporary journal.
        with closing(sqlite3.connect(self.root / 'actions.sqlite3')) as db:
            identity, state, certainty, result = db.execute('SELECT action_id,state,certainty,result_json FROM gateway_actions').fetchone()
            self.assertEqual(('not_dispatched', 'known'), (state, certainty))
            self.assertEqual({'schema': 'gateway.action-admission.v1', 'code': 'GITHUB_CREDENTIALS_SUSPENDED', 'dispatched': False}, json.loads(result))
        with self.assertRaisesRegex(PermissionError, '^GITHUB_CREDENTIALS_SUSPENDED$'):
            dispatch()
        self.suspend(False)
        runtime.mcp_call.assert_not_called()
        # A new router instance reopens the same SQLite journal. Host resume
        # alone performs no I/O; this explicit call uses the original identity.
        reopened, retry = self.tool_runtime('create_issue')
        self.assertEqual({'private': 'fixture'}, retry())
        reopened.mcp_call.assert_called_once()
        with closing(sqlite3.connect(self.root / 'actions.sqlite3')) as db:
            self.assertEqual([(identity, 'completed', 'known')], db.execute('SELECT action_id,state,certainty FROM gateway_actions').fetchall())
            self.assertEqual([('not_dispatched',), ('completed',)], db.execute('SELECT state FROM gateway_action_attempts ORDER BY attempt').fetchall())

    def test_request_permission_error_is_not_local_non_dispatch_proof(self):
        for index, error in enumerate((PermissionError('GITHUB_CREDENTIALS_SUSPENDED'),
                                       GitHubCredentialAdmissionRejected('GITHUB_CREDENTIALS_SUSPENDED'))):
            with self.subTest(error=type(error).__name__):
                runtime, dispatch = self.tool_runtime('create_issue')
                runtime.mcp_call.side_effect = error
                identity = 'physical-' + str(index)
                with self.assertRaises(PermissionError):
                    dispatch(identity)
                self.suspend()
                self.suspend(False)
                with self.assertRaises(ExternalOutcomeUnknown):
                    dispatch(identity)
                runtime.mcp_call.assert_called_once()


if __name__ == '__main__':
    unittest.main()
